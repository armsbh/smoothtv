package tv.smoothtv.app.adb;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;

/**
 * Minimal synchronous ADB-over-TCP client supporting loopback (127.0.0.1:5555) and LAN targets.
 * Implements RSA handshake, shell commands with exit codes, and binary-safe sync file pushes.
 */
public final class AdbClient implements Closeable {
    public interface AuthCallback {
        void onAuthorizationRequired(String keyFingerprint);
    }

    private static final String EC_MARKER = "__STV_EC__=";
    private static final int DEFAULT_IO_TIMEOUT_MS = 30000;
    private static final int SYNC_CHUNK_MAX = 60 * 1024;
    private static final int DEFAULT_FILE_MODE = 0100644;

    private final Socket socket;
    private final InputStream in;
    private final OutputStream out;
    private final int peerMaxData;
    private final String banner;
    private int nextLocalId = 1;
    private boolean closed;

    private AdbClient(Socket socket, InputStream in, OutputStream out, int peerMaxData, String banner) {
        this.socket = socket;
        this.in = in;
        this.out = out;
        this.peerMaxData = Math.max(1024, Math.min(AdbPacket.MAX_DATA, peerMaxData));
        this.banner = banner == null ? "" : banner;
    }

    public static AdbClient connect(
            String host,
            int port,
            AdbKey key,
            int connectTimeoutMs,
            int authTimeoutMs,
            AuthCallback callback)
            throws IOException, GeneralSecurityException {
        Socket sock = new Socket();
        try {
            sock.setTcpNoDelay(true);
            sock.connect(new InetSocketAddress(host, port), connectTimeoutMs);
            sock.setSoTimeout(DEFAULT_IO_TIMEOUT_MS);
            InputStream in = new BufferedInputStream(sock.getInputStream());
            OutputStream out = new BufferedOutputStream(sock.getOutputStream());

            AdbPacket.write(out, AdbPacket.CMD_CNXN, AdbPacket.VERSION, AdbPacket.MAX_DATA,
                    AdbPacket.cstring("host::"));

            boolean triedSignature = false;
            boolean sentPublicKey = false;
            while (true) {
                AdbPacket pkt = AdbPacket.read(in);
                if (pkt.command == AdbPacket.CMD_CNXN) {
                    sock.setSoTimeout(DEFAULT_IO_TIMEOUT_MS);
                    return new AdbClient(sock, in, out, pkt.arg1, pkt.dataAsString());
                }
                if (pkt.command != AdbPacket.CMD_AUTH || pkt.arg0 != AdbPacket.AUTH_TOKEN) {
                    throw new IOException("Unexpected ADB handshake packet: "
                            + AdbPacket.cmdName(pkt.command));
                }
                if (!triedSignature) {
                    triedSignature = true;
                    byte[] sig = key.signToken(pkt.data);
                    AdbPacket.write(out, AdbPacket.CMD_AUTH, AdbPacket.AUTH_SIGNATURE, 0, sig);
                } else if (!sentPublicKey) {
                    sentPublicKey = true;
                    if (callback != null) {
                        callback.onAuthorizationRequired(key.fingerprint());
                    }
                    sock.setSoTimeout(authTimeoutMs);
                    byte[] pub = key.encodeAndroidPublicKey("smoothtv@tv");
                    AdbPacket.write(out, AdbPacket.CMD_AUTH, AdbPacket.AUTH_RSAPUBLICKEY, 0, pub);
                } else {
                    throw new IOException("ADB authorization rejected");
                }
            }
        } catch (IOException | GeneralSecurityException e) {
            try {
                sock.close();
            } catch (IOException ignored) {
                // Keep original error.
            }
            throw e;
        }
    }

    public String getBanner() {
        return banner;
    }

    public synchronized boolean isOpen() {
        return !closed && !socket.isClosed();
    }

    public synchronized ShellResult shell(String command) throws IOException {
        return shell(command, DEFAULT_IO_TIMEOUT_MS);
    }

    public synchronized ShellResult shell(String command, int timeoutMs) throws IOException {
        ensureOpen();
        int oldTimeout = socket.getSoTimeout();
        socket.setSoTimeout(timeoutMs);
        int localId = nextLocalId++;
        int remoteId = 0;
        ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
        try {
            String wrapped = command + "\n__stv_ec=$?; printf '\\n" + EC_MARKER + "%d\\n' $__stv_ec\n";
            AdbPacket.write(out, AdbPacket.CMD_OPEN, localId, 0, AdbPacket.cstring("shell:" + wrapped));

            while (true) {
                AdbPacket pkt = AdbPacket.read(in);
                if (pkt.command == AdbPacket.CMD_OKAY && pkt.arg1 == localId) {
                    if (remoteId == 0) {
                        remoteId = pkt.arg0;
                    }
                } else if (pkt.command == AdbPacket.CMD_WRTE && pkt.arg1 == localId) {
                    if (remoteId == 0) {
                        remoteId = pkt.arg0;
                    }
                    outBuf.write(pkt.data);
                    AdbPacket.write(out, AdbPacket.CMD_OKAY, localId, remoteId, null);
                } else if (pkt.command == AdbPacket.CMD_CLSE && pkt.arg1 == localId) {
                    if (remoteId == 0) {
                        remoteId = pkt.arg0;
                    }
                    try {
                        AdbPacket.write(out, AdbPacket.CMD_CLSE, localId, remoteId, null);
                    } catch (IOException ignored) {
                        // Peer already tore down the stream.
                    }
                    break;
                }
            }
        } finally {
            socket.setSoTimeout(oldTimeout);
        }
        return parseShellOutput(new String(outBuf.toByteArray(), StandardCharsets.UTF_8));
    }

    public static ShellResult parseShellOutput(String raw) {
        String clean = raw.replace("\r\n", "\n").replace("\r", "");
        int idx = clean.lastIndexOf(EC_MARKER);
        if (idx < 0) {
            return new ShellResult(-1, clean);
        }
        int end = clean.indexOf('\n', idx + EC_MARKER.length());
        String codeStr = (end >= 0 ? clean.substring(idx + EC_MARKER.length(), end)
                : clean.substring(idx + EC_MARKER.length())).trim();
        int exitCode = -1;
        try {
            exitCode = Integer.parseInt(codeStr);
        } catch (NumberFormatException ignored) {
            // Keep -1 if marker was corrupted.
        }
        int bodyEnd = idx > 0 && clean.charAt(idx - 1) == '\n' ? idx - 1 : idx;
        return new ShellResult(exitCode, clean.substring(0, bodyEnd));
    }

    public synchronized void pushBytes(String remotePath, byte[] data) throws IOException {
        pushBytes(remotePath, data, DEFAULT_FILE_MODE);
    }

    public synchronized void pushBytes(String remotePath, byte[] data, int mode) throws IOException {
        ensureOpen();
        int localId = nextLocalId++;
        SyncStream sync = openSync(localId);
        try {
            sendSyncHeader(sync, remotePath, mode);
            int offset = 0;
            int chunkMax = Math.max(512, Math.min(SYNC_CHUNK_MAX, peerMaxData - 8));
            while (offset < data.length) {
                int len = Math.min(chunkMax, data.length - offset);
                sendSyncDataChunk(sync, data, offset, len);
                offset += len;
            }
            finishSyncSend(sync);
        } finally {
            closeSync(sync);
        }
    }

    public synchronized void pushFile(File localFile, String remotePath) throws IOException {
        pushFile(localFile, remotePath, DEFAULT_FILE_MODE);
    }

    public synchronized void pushFile(File localFile, String remotePath, int mode) throws IOException {
        ensureOpen();
        int localId = nextLocalId++;
        SyncStream sync = openSync(localId);
        try (FileInputStream fis = new FileInputStream(localFile)) {
            sendSyncHeader(sync, remotePath, mode);
            int chunkMax = Math.max(512, Math.min(SYNC_CHUNK_MAX, peerMaxData - 8));
            byte[] buf = new byte[chunkMax];
            int n;
            while ((n = fis.read(buf)) >= 0) {
                if (n > 0) {
                    sendSyncDataChunk(sync, buf, 0, n);
                }
            }
            finishSyncSend(sync);
        } finally {
            closeSync(sync);
        }
    }

    public synchronized ShellResult installApk(File localApk) throws IOException {
        String tmp = "/data/local/tmp/smoothtv-install.apk";
        try {
            pushFile(localApk, tmp, DEFAULT_FILE_MODE);
            return shell("pm install -r " + tmp, 120000);
        } finally {
            try {
                shell("rm -f " + tmp, 10000);
            } catch (IOException ignored) {
                // Best-effort cleanup.
            }
        }
    }

    private SyncStream openSync(int localId) throws IOException {
        AdbPacket.write(out, AdbPacket.CMD_OPEN, localId, 0, AdbPacket.cstring("sync:"));
        while (true) {
            AdbPacket pkt = AdbPacket.read(in);
            if (pkt.command == AdbPacket.CMD_OKAY && pkt.arg1 == localId) {
                return new SyncStream(localId, pkt.arg0);
            }
            if (pkt.command == AdbPacket.CMD_CLSE && pkt.arg1 == localId) {
                throw new IOException("ADB sync stream refused");
            }
        }
    }

    private void sendSyncHeader(SyncStream sync, String remotePath, int mode) throws IOException {
        byte[] spec = (remotePath + "," + mode).getBytes(StandardCharsets.UTF_8);
        byte[] frame = new byte[8 + spec.length];
        System.arraycopy("SEND".getBytes(StandardCharsets.US_ASCII), 0, frame, 0, 4);
        AdbPacket.putLeInt(frame, 4, spec.length);
        System.arraycopy(spec, 0, frame, 8, spec.length);
        writeStreamBytes(sync, frame, 0, frame.length);
    }

    private void sendSyncDataChunk(SyncStream sync, byte[] data, int offset, int length)
            throws IOException {
        byte[] frame = new byte[8 + length];
        System.arraycopy("DATA".getBytes(StandardCharsets.US_ASCII), 0, frame, 0, 4);
        AdbPacket.putLeInt(frame, 4, length);
        System.arraycopy(data, offset, frame, 8, length);
        writeStreamBytes(sync, frame, 0, frame.length);
    }

    private void finishSyncSend(SyncStream sync) throws IOException {
        byte[] done = new byte[8];
        System.arraycopy("DONE".getBytes(StandardCharsets.US_ASCII), 0, done, 0, 4);
        AdbPacket.putLeInt(done, 4, (int) (System.currentTimeMillis() / 1000L));
        writeStreamBytes(sync, done, 0, 8);

        byte[] resp = readSyncBytes(sync, 8);
        String tag = new String(resp, 0, 4, StandardCharsets.US_ASCII);
        int arg = AdbPacket.getLeInt(resp, 4);
        if ("FAIL".equals(tag)) {
            byte[] msg = readSyncBytes(sync, Math.min(arg, 4096));
            throw new IOException("ADB push failed: " + new String(msg, StandardCharsets.UTF_8));
        }
        if (!"OKAY".equals(tag)) {
            throw new IOException("Unexpected ADB sync response: " + tag);
        }

        byte[] quit = new byte[8];
        System.arraycopy("QUIT".getBytes(StandardCharsets.US_ASCII), 0, quit, 0, 4);
        try {
            AdbPacket.write(out, AdbPacket.CMD_WRTE, sync.localId, sync.remoteId, quit, 0, 8);
        } catch (IOException ignored) {
            // adbd may tear down the stream immediately after DONE/OKAY.
        }
    }

    private void writeStreamBytes(SyncStream sync, byte[] data, int offset, int length)
            throws IOException {
        int pos = 0;
        while (pos < length) {
            int n = Math.min(peerMaxData, length - pos);
            AdbPacket.write(out, AdbPacket.CMD_WRTE, sync.localId, sync.remoteId, data, offset + pos, n);
            pos += n;
            waitStreamOkay(sync);
        }
    }

    private void waitStreamOkay(SyncStream sync) throws IOException {
        while (true) {
            AdbPacket pkt = AdbPacket.read(in);
            if (pkt.arg1 != sync.localId) {
                continue;
            }
            if (pkt.command == AdbPacket.CMD_OKAY) {
                return;
            }
            if (pkt.command == AdbPacket.CMD_WRTE) {
                sync.incoming.write(pkt.data);
                AdbPacket.write(out, AdbPacket.CMD_OKAY, sync.localId, sync.remoteId, null);
            } else if (pkt.command == AdbPacket.CMD_CLSE) {
                sync.peerClosed = true;
                throw new IOException("ADB sync stream closed during transfer");
            }
        }
    }

    private byte[] readSyncBytes(SyncStream sync, int count) throws IOException {
        while (sync.incoming.size() - sync.readPos < count) {
            if (sync.peerClosed) {
                throw new IOException("ADB sync stream ended before response");
            }
            AdbPacket pkt = AdbPacket.read(in);
            if (pkt.arg1 != sync.localId) {
                continue;
            }
            if (pkt.command == AdbPacket.CMD_WRTE) {
                sync.incoming.write(pkt.data);
                AdbPacket.write(out, AdbPacket.CMD_OKAY, sync.localId, sync.remoteId, null);
            } else if (pkt.command == AdbPacket.CMD_CLSE) {
                sync.peerClosed = true;
                break;
            }
        }
        byte[] all = sync.incoming.toByteArray();
        if (all.length - sync.readPos < count) {
            throw new IOException("Incomplete ADB sync response");
        }
        byte[] slice = new byte[count];
        System.arraycopy(all, sync.readPos, slice, 0, count);
        sync.readPos += count;
        return slice;
    }

    private void closeSync(SyncStream sync) {
        try {
            if (!sync.peerClosed) {
                AdbPacket.write(out, AdbPacket.CMD_CLSE, sync.localId, sync.remoteId, null);
            }
        } catch (IOException ignored) {
            // Stream teardown is best-effort.
        }
    }

    private void ensureOpen() throws IOException {
        if (closed || socket.isClosed()) {
            throw new IOException("ADB connection is closed");
        }
    }

    @Override
    public synchronized void close() {
        closed = true;
        try {
            socket.close();
        } catch (IOException ignored) {
            // Nothing to do.
        }
    }

    private static final class SyncStream {
        final int localId;
        final int remoteId;
        final ByteArrayOutputStream incoming = new ByteArrayOutputStream();
        int readPos;
        boolean peerClosed;

        SyncStream(int localId, int remoteId) {
            this.localId = localId;
            this.remoteId = remoteId;
        }
    }
}
