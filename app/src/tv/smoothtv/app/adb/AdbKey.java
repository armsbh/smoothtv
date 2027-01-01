package tv.smoothtv.app.adb;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import javax.crypto.Cipher;

/** Manages SmoothTV's RSA-2048 ADB identity key without external crypto libraries. */
public final class AdbKey {
    /** DER DigestInfo prefix for SHA-1; ADB signs the raw 20-byte token without re-hashing. */
    private static final byte[] SHA1_DIGEST_INFO = {
        0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e,
        0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14
    };

    private static final int RSA_BITS = 2048;
    private static final int MODULUS_BYTES = RSA_BITS / 8;
    private static final int MODULUS_WORDS = RSA_BITS / 32;
    private static final char[] B64 =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray();

    private final KeyPair keyPair;

    public AdbKey(KeyPair keyPair) {
        this.keyPair = keyPair;
    }

    public static AdbKey generate() throws GeneralSecurityException {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(RSA_BITS);
        return new AdbKey(gen.generateKeyPair());
    }

    public static AdbKey loadOrCreate(File dir) throws IOException, GeneralSecurityException {
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("Cannot create key directory: " + dir);
        }
        File privFile = new File(dir, "adbkey.pk8");
        File pubFile = new File(dir, "adbkey.x509");
        if (privFile.isFile() && pubFile.isFile()) {
            try {
                KeyFactory kf = KeyFactory.getInstance("RSA");
                PrivateKey priv = kf.generatePrivate(new PKCS8EncodedKeySpec(readFile(privFile)));
                PublicKey pub = kf.generatePublic(new X509EncodedKeySpec(readFile(pubFile)));
                return new AdbKey(new KeyPair(pub, priv));
            } catch (GeneralSecurityException | IOException ignored) {
                // Regenerate cleanly if a partial or corrupted key file exists.
            }
        }
        AdbKey key = generate();
        writeFile(privFile, key.keyPair.getPrivate().getEncoded());
        writeFile(pubFile, key.keyPair.getPublic().getEncoded());
        return key;
    }

    public RSAPublicKey getPublicKey() {
        return (RSAPublicKey) keyPair.getPublic();
    }

    public byte[] signToken(byte[] token) throws GeneralSecurityException {
        byte[] payload = new byte[SHA1_DIGEST_INFO.length + token.length];
        System.arraycopy(SHA1_DIGEST_INFO, 0, payload, 0, SHA1_DIGEST_INFO.length);
        System.arraycopy(token, 0, payload, SHA1_DIGEST_INFO.length, token.length);
        Cipher cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding");
        cipher.init(Cipher.ENCRYPT_MODE, keyPair.getPrivate());
        return cipher.doFinal(payload);
    }

    /** Encodes the key in AOSP's 524-byte android_pubkey binary format + " comment\0". */
    public byte[] encodeAndroidPublicKey(String comment) {
        byte[] raw = encodeAndroidPublicKeyStruct(getPublicKey());
        String line = base64Encode(raw) + " " + comment + "\0";
        return line.getBytes(StandardCharsets.US_ASCII);
    }

    public static byte[] encodeAndroidPublicKeyStruct(RSAPublicKey pub) {
        BigInteger n = pub.getModulus();
        BigInteger r32 = BigInteger.ONE.shiftLeft(32);
        BigInteger n0inv = r32.subtract(n.mod(r32).modInverse(r32));
        BigInteger rr = BigInteger.ONE.shiftLeft(RSA_BITS * 2).mod(n);

        byte[] out = new byte[4 + 4 + MODULUS_BYTES + MODULUS_BYTES + 4];
        AdbPacket.putLeInt(out, 0, MODULUS_WORDS);
        AdbPacket.putLeInt(out, 4, n0inv.intValue());
        writeLeBigInt(out, 8, n, MODULUS_BYTES);
        writeLeBigInt(out, 8 + MODULUS_BYTES, rr, MODULUS_BYTES);
        AdbPacket.putLeInt(out, 8 + MODULUS_BYTES * 2, pub.getPublicExponent().intValue());
        return out;
    }

    public String fingerprint() {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(encodeAndroidPublicKeyStruct(getPublicKey()));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 8; i++) {
                if (i > 0) sb.append(':');
                sb.append(String.format("%02X", digest[i] & 0xFF));
            }
            return sb.toString();
        } catch (GeneralSecurityException e) {
            return "unknown";
        }
    }

    private static void writeLeBigInt(byte[] dest, int offset, BigInteger value, int length) {
        byte[] be = value.toByteArray();
        for (int i = 0; i < length; i++) {
            int beIdx = be.length - 1 - i;
            dest[offset + i] = beIdx >= 0 ? be[beIdx] : 0;
        }
    }

    /** RFC 4648 Base64 encoder (java.util.Base64 is unavailable on API 25 / Fire OS 6). */
    public static String base64Encode(byte[] data) {
        int len = data.length;
        StringBuilder sb = new StringBuilder(((len + 2) / 3) * 4);
        int i = 0;
        while (i < len) {
            int b0 = data[i++] & 0xFF;
            int b1 = i < len ? data[i++] & 0xFF : -1;
            int b2 = i < len ? data[i++] & 0xFF : -1;
            sb.append(B64[b0 >>> 2]);
            sb.append(B64[((b0 & 0x03) << 4) | (b1 >= 0 ? (b1 >>> 4) : 0)]);
            sb.append(b1 >= 0 ? B64[((b1 & 0x0F) << 2) | (b2 >= 0 ? (b2 >>> 6) : 0)] : '=');
            sb.append(b2 >= 0 ? B64[b2 & 0x3F] : '=');
        }
        return sb.toString();
    }

    private static byte[] readFile(File file) throws IOException {
        try (FileInputStream in = new FileInputStream(file);
                ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    private static void writeFile(File file, byte[] bytes) throws IOException {
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(bytes);
        }
    }
}
