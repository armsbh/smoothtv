package tv.smoothtv.app.adb;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/** Wire-level encoder and decoder for the Android Debug Bridge TCP protocol. */
public final class AdbPacket {
    public static final int CMD_CNXN = 0x4e584e43;
    public static final int CMD_AUTH = 0x48545541;
    public static final int CMD_OPEN = 0x4e45504f;
    public static final int CMD_OKAY = 0x59414b4f;
    public static final int CMD_CLSE = 0x45534c43;
    public static final int CMD_WRTE = 0x45545257;

    public static final int VERSION = 0x01000000;
    public static final int MAX_DATA = 64 * 1024;
    private static final int MAX_ACCEPT_DATA = 1024 * 1024;

    public static final int AUTH_TOKEN = 1;
    public static final int AUTH_SIGNATURE = 2;
    public static final int AUTH_RSAPUBLICKEY = 3;

    public final int command;
    public final int arg0;
    public final int arg1;
    public final int checksum;
    public final byte[] data;

    public AdbPacket(int command, int arg0, int arg1, int checksum, byte[] data) {
        this.command = command;
        this.arg0 = arg0;
        this.arg1 = arg1;
        this.checksum = checksum;
        this.data = data == null ? new byte[0] : data;
    }

    public static int computeChecksum(byte[] data, int offset, int length) {
        int sum = 0;
        int end = offset + length;
        for (int i = offset; i < end; i++) {
            sum += data[i] & 0xFF;
        }
        return sum;
    }

    public static byte[] cstring(String s) {
        return (s + "\0").getBytes(StandardCharsets.UTF_8);
    }

    public static void write(OutputStream out, int command, int arg0, int arg1, byte[] data)
            throws IOException {
        write(out, command, arg0, arg1, data, 0, data == null ? 0 : data.length);
    }

    public static void write(
            OutputStream out, int command, int arg0, int arg1, byte[] data, int offset, int length)
            throws IOException {
        int sum = length > 0 ? computeChecksum(data, offset, length) : 0;
        byte[] header = new byte[24];
        putLeInt(header, 0, command);
        putLeInt(header, 4, arg0);
        putLeInt(header, 8, arg1);
        putLeInt(header, 12, length);
        putLeInt(header, 16, sum);
        putLeInt(header, 20, command ^ 0xFFFFFFFF);
        out.write(header);
        if (length > 0) {
            out.write(data, offset, length);
        }
        out.flush();
    }

    public static AdbPacket read(InputStream in) throws IOException {
        byte[] header = new byte[24];
        readFully(in, header, 0, 24);
        int command = getLeInt(header, 0);
        int arg0 = getLeInt(header, 4);
        int arg1 = getLeInt(header, 8);
        int length = getLeInt(header, 12);
        int checksum = getLeInt(header, 16);
        int magic = getLeInt(header, 20);
        if (magic != (command ^ 0xFFFFFFFF)) {
            throw new IOException("ADB packet magic mismatch");
        }
        if (length < 0 || length > MAX_ACCEPT_DATA) {
            throw new IOException("ADB packet length out of range: " + length);
        }
        byte[] data = new byte[length];
        if (length > 0) {
            readFully(in, data, 0, length);
            // Protocol 0x01000001 omits checksums and writes 0.
            if (checksum != 0 && computeChecksum(data, 0, length) != checksum) {
                throw new IOException("ADB packet checksum mismatch");
            }
        }
        return new AdbPacket(command, arg0, arg1, checksum, data);
    }

    public static void readFully(InputStream in, byte[] buf, int offset, int length)
            throws IOException {
        int done = 0;
        while (done < length) {
            int n = in.read(buf, offset + done, length - done);
            if (n < 0) {
                throw new EOFException("ADB stream closed unexpectedly");
            }
            done += n;
        }
    }

    public static void putLeInt(byte[] buf, int offset, int value) {
        buf[offset] = (byte) (value & 0xFF);
        buf[offset + 1] = (byte) ((value >>> 8) & 0xFF);
        buf[offset + 2] = (byte) ((value >>> 16) & 0xFF);
        buf[offset + 3] = (byte) ((value >>> 24) & 0xFF);
    }

    public static int getLeInt(byte[] buf, int offset) {
        return (buf[offset] & 0xFF)
                | ((buf[offset + 1] & 0xFF) << 8)
                | ((buf[offset + 2] & 0xFF) << 16)
                | ((buf[offset + 3] & 0xFF) << 24);
    }

    public String dataAsString() {
        return new String(data, StandardCharsets.UTF_8);
    }

    public static String cmdName(int cmd) {
        switch (cmd) {
            case CMD_CNXN:
                return "CNXN";
            case CMD_AUTH:
                return "AUTH";
            case CMD_OPEN:
                return "OPEN";
            case CMD_OKAY:
                return "OKAY";
            case CMD_CLSE:
                return "CLSE";
            case CMD_WRTE:
                return "WRTE";
            default:
                return String.format("0x%08x", cmd);
        }
    }
}
