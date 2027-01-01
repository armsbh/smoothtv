package tv.smoothtv.app.tests;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.interfaces.RSAPublicKey;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.crypto.Cipher;
import tv.smoothtv.app.adb.AdbClient;
import tv.smoothtv.app.adb.AdbKey;
import tv.smoothtv.app.adb.AdbPacket;
import tv.smoothtv.app.adb.ShellResult;

/** Host-side protocol test exercising RSA math, handshake, shell exit codes, and sync push. */
public final class AdbProtocolTest {
    private static final byte[] SHA1_DIGEST_INFO = {
        0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e,
        0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14
    };

    public static void main(String[] args) throws Exception {
        testBase64Vectors();
        testAndroidPublicKeyMath();
        testHandshakeShellAndSync();
        System.out.println("AdbProtocolTest passed");
    }

    private static void testBase64Vectors() {
        checkEq("", AdbKey.base64Encode("".getBytes(StandardCharsets.US_ASCII)), "b64 empty");
        checkEq("Zg==", AdbKey.base64Encode("f".getBytes(StandardCharsets.US_ASCII)), "b64 f");
        checkEq("Zm8=", AdbKey.base64Encode("fo".getBytes(StandardCharsets.US_ASCII)), "b64 fo");
        checkEq("Zm9v", AdbKey.base64Encode("foo".getBytes(StandardCharsets.US_ASCII)), "b64 foo");
        checkEq("Zm9vYg==", AdbKey.base64Encode("foob".getBytes(StandardCharsets.US_ASCII)), "b64 foob");
        checkEq("Zm9vYmE=", AdbKey.base64Encode("fooba".getBytes(StandardCharsets.US_ASCII)), "b64 fooba");
        checkEq("Zm9vYmFy", AdbKey.base64Encode("foobar".getBytes(StandardCharsets.US_ASCII)), "b64 foobar");
    }

    private static void testAndroidPublicKeyMath() throws Exception {
        AdbKey key = AdbKey.generate();
        RSAPublicKey pub = key.getPublicKey();
        byte[] struct = AdbKey.encodeAndroidPublicKeyStruct(pub);
        check(struct.length == 524, "struct length must be 524");
        check(AdbPacket.getLeInt(struct, 0) == 64, "modulus words must be 64");
        int n0inv = AdbPacket.getLeInt(struct, 4);
        BigInteger n = readLeBigInt(struct, 8, 256);
        BigInteger rr = readLeBigInt(struct, 264, 256);
        int exp = AdbPacket.getLeInt(struct, 520);

        check(n.equals(pub.getModulus()), "modulus round-trip");
        check(exp == pub.getPublicExponent().intValue(), "exponent round-trip");
        BigInteger r32 = BigInteger.ONE.shiftLeft(32);
        BigInteger n0invBig = BigInteger.valueOf(n0inv & 0xFFFFFFFFL);
        check(n0invBig.multiply(n.mod(r32)).mod(r32).equals(r32.subtract(BigInteger.ONE)),
                "n0inv * n mod 2^32 == -1");
        check(rr.equals(BigInteger.ONE.shiftLeft(4096).mod(n)), "rr == R^2 mod n");
    }

    private static void testHandshakeShellAndSync() throws Exception {
        final AdbKey key = AdbKey.generate();
        final byte[] token = new byte[20];
        for (int i = 0; i < token.length; i++) {
            token[i] = (byte) (i + 1);
        }
        final byte[] expectedUpload = new byte[130 * 1024 + 37];
        for (int i = 0; i < expectedUpload.length; i++) {
            expectedUpload[i] = (byte) ((i * 31) & 0xFF);
        }

        final AtomicReference<byte[]> receivedPub = new AtomicReference<byte[]>();
        final AtomicReference<byte[]> receivedUpload = new AtomicReference<byte[]>();
        final AtomicReference<String> receivedPath = new AtomicReference<String>();
        final AtomicReference<Throwable> serverErr = new AtomicReference<Throwable>();
        final AtomicBoolean authPrompted = new AtomicBoolean(false);

        try (final ServerSocket server = new ServerSocket(0)) {
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    try (Socket s = server.accept()) {
                        InputStream in = s.getInputStream();
                        OutputStream out = s.getOutputStream();

                        AdbPacket cnxn = AdbPacket.read(in);
                        check(cnxn.command == AdbPacket.CMD_CNXN, "expected CNXN");
                        AdbPacket.write(out, AdbPacket.CMD_AUTH, AdbPacket.AUTH_TOKEN, 0, token);

                        AdbPacket sigPkt = AdbPacket.read(in);
                        check(sigPkt.command == AdbPacket.CMD_AUTH
                                && sigPkt.arg0 == AdbPacket.AUTH_SIGNATURE, "expected AUTH_SIGNATURE");
                        Cipher dec = Cipher.getInstance("RSA/ECB/PKCS1Padding");
                        dec.init(Cipher.DECRYPT_MODE, key.getPublicKey());
                        byte[] plain = dec.doFinal(sigPkt.data);
                        byte[] want = new byte[SHA1_DIGEST_INFO.length + token.length];
                        System.arraycopy(SHA1_DIGEST_INFO, 0, want, 0, SHA1_DIGEST_INFO.length);
                        System.arraycopy(token, 0, want, SHA1_DIGEST_INFO.length, token.length);
                        check(Arrays.equals(want, plain), "RSA signature matches DigestInfo(SHA-1)+token");

                        // Force AUTH_RSAPUBLICKEY path as on first connect.
                        AdbPacket.write(out, AdbPacket.CMD_AUTH, AdbPacket.AUTH_TOKEN, 0, token);
                        AdbPacket pubPkt = AdbPacket.read(in);
                        check(pubPkt.command == AdbPacket.CMD_AUTH
                                && pubPkt.arg0 == AdbPacket.AUTH_RSAPUBLICKEY, "expected AUTH_RSAPUBLICKEY");
                        receivedPub.set(pubPkt.data);
                        AdbPacket.write(out, AdbPacket.CMD_CNXN, AdbPacket.VERSION, 32768,
                                AdbPacket.cstring("device::ro.product.model=AFTFAKE"));

                        // 1) Shell echo hello -> exit 0
                        handleShell(in, out, 101, "hello from tv\n__STV_EC__=0\n");
                        // 2) Shell failing -> exit 7
                        handleShell(in, out, 102, "boom\n__STV_EC__=7\n");
                        // 3) Sync multi-chunk upload
                        handleSync(in, out, 103, receivedPath, receivedUpload);
                    } catch (Throwable e) {
                        serverErr.set(e);
                    }
                }
            });
            t.start();

            try (AdbClient client = AdbClient.connect(
                    "127.0.0.1",
                    server.getLocalPort(),
                    key,
                    5000,
                    5000,
                    new AdbClient.AuthCallback() {
                        @Override
                        public void onAuthorizationRequired(String fp) {
                            authPrompted.set(fp != null && !fp.isEmpty());
                        }
                    })) {
                check(authPrompted.get(), "AuthCallback must fire");
                check(client.getBanner().contains("AFTFAKE"), "banner preserved");

                ShellResult r1 = client.shell("echo hello");
                check(r1.ok(), "r1 exit code 0");
                checkEq("hello from tv", r1.trimmed(), "r1 output");

                ShellResult r2 = client.shell("false");
                check(r2.exitCode == 7, "r2 exit code 7");
                checkEq("boom", r2.trimmed(), "r2 output");

                client.pushBytes("/data/local/tmp/test.bin", expectedUpload);
            }
            t.join(5000);
            if (serverErr.get() != null) {
                throw new AssertionError("Server failed", serverErr.get());
            }
            check(receivedPub.get() != null
                    && new String(receivedPub.get(), StandardCharsets.US_ASCII).contains("smoothtv@tv"),
                    "public key comment present");
            check(receivedPath.get() != null
                    && receivedPath.get().startsWith("/data/local/tmp/test.bin,"),
                    "sync SEND path");
            check(Arrays.equals(expectedUpload, receivedUpload.get()),
                    "sync uploaded bytes match exactly");
        }
    }

    private static void handleShell(InputStream in, OutputStream out, int remoteId, String response)
            throws IOException {
        AdbPacket open = AdbPacket.read(in);
        check(open.command == AdbPacket.CMD_OPEN, "expected OPEN shell");
        int localId = open.arg0;
        AdbPacket.write(out, AdbPacket.CMD_OKAY, remoteId, localId, null);
        AdbPacket.write(out, AdbPacket.CMD_WRTE, remoteId, localId,
                response.getBytes(StandardCharsets.UTF_8));
        AdbPacket okay = AdbPacket.read(in);
        check(okay.command == AdbPacket.CMD_OKAY, "expected OKAY for shell WRTE");
        AdbPacket.write(out, AdbPacket.CMD_CLSE, remoteId, localId, null);
        AdbPacket clse = AdbPacket.read(in);
        check(clse.command == AdbPacket.CMD_CLSE, "expected CLSE reply");
    }

    private static void handleSync(
            InputStream in,
            OutputStream out,
            int remoteId,
            AtomicReference<String> pathOut,
            AtomicReference<byte[]> dataOut)
            throws IOException {
        AdbPacket open = AdbPacket.read(in);
        check(open.command == AdbPacket.CMD_OPEN && open.dataAsString().startsWith("sync:"),
                "expected OPEN sync:");
        int localId = open.arg0;
        AdbPacket.write(out, AdbPacket.CMD_OKAY, remoteId, localId, null);

        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        ByteArrayOutputStream file = new ByteArrayOutputStream();
        int readPos = 0;
        boolean done = false;
        while (!done) {
            AdbPacket pkt = AdbPacket.read(in);
            if (pkt.command == AdbPacket.CMD_CLSE) {
                break;
            }
            check(pkt.command == AdbPacket.CMD_WRTE, "expected sync WRTE");
            raw.write(pkt.data);
            AdbPacket.write(out, AdbPacket.CMD_OKAY, remoteId, localId, null);

            byte[] buf = raw.toByteArray();
            while (buf.length - readPos >= 8) {
                String tag = new String(buf, readPos, 4, StandardCharsets.US_ASCII);
                int len = AdbPacket.getLeInt(buf, readPos + 4);
                if ("DONE".equals(tag)) {
                    readPos += 8;
                    byte[] ok = new byte[8];
                    System.arraycopy("OKAY".getBytes(StandardCharsets.US_ASCII), 0, ok, 0, 4);
                    AdbPacket.write(out, AdbPacket.CMD_WRTE, remoteId, localId, ok);
                    done = true;
                    break;
                }
                if (buf.length - readPos < 8 + len) {
                    break;
                }
                if ("SEND".equals(tag)) {
                    pathOut.set(new String(buf, readPos + 8, len, StandardCharsets.UTF_8));
                } else if ("DATA".equals(tag)) {
                    file.write(buf, readPos + 8, len);
                }
                readPos += 8 + len;
            }
        }
        dataOut.set(file.toByteArray());
    }

    private static BigInteger readLeBigInt(byte[] src, int offset, int len) {
        byte[] be = new byte[len + 1];
        for (int i = 0; i < len; i++) {
            be[len - i] = src[offset + i];
        }
        return new BigInteger(be);
    }

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError(msg);
        }
    }

    private static void checkEq(String want, String got, String msg) {
        if (!want.equals(got)) {
            throw new AssertionError(msg + ": expected '" + want + "' got '" + got + "'");
        }
    }
}
