package tv.smoothtv.app.core;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

/** HTTPS fetcher with redirect handling, streaming file output, and SHA-256 verification. */
public final class Downloader {
    public interface Progress {
        void onBytes(long received, long total);
    }

    private static final int CONNECT_TIMEOUT_MS = 15000;
    private static final int READ_TIMEOUT_MS = 30000;
    private static final int MAX_REDIRECTS = 5;

    private Downloader() {}

    public static String fetchText(String urlString) throws IOException {
        HttpURLConnection conn = openWithRedirects(urlString);
        try (InputStream in = conn.getInputStream();
                ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            conn.disconnect();
        }
    }

    public static void downloadVerified(
            String urlString, File dest, String expectedSha256, Progress progress)
            throws IOException {
        File parent = dest.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("Cannot create download directory: " + parent);
        }
        File tmp = new File(dest.getAbsolutePath() + ".part");
        HttpURLConnection conn = openWithRedirects(urlString);
        MessageDigest md = sha256();
        try (InputStream in = conn.getInputStream();
                FileOutputStream out = new FileOutputStream(tmp)) {
            long total = conn.getContentLengthLong();
            long received = 0;
            byte[] buf = new byte[16384];
            int n;
            long lastReport = 0;
            while ((n = in.read(buf)) >= 0) {
                out.write(buf, 0, n);
                md.update(buf, 0, n);
                received += n;
                if (progress != null && (received - lastReport >= 128 * 1024 || n == 0)) {
                    lastReport = received;
                    progress.onBytes(received, total);
                }
            }
            if (progress != null) {
                progress.onBytes(received, total);
            }
        } catch (IOException e) {
            tmp.delete();
            throw e;
        } finally {
            conn.disconnect();
        }
        String got = toHex(md.digest());
        if (expectedSha256 != null
                && !expectedSha256.isEmpty()
                && !got.equalsIgnoreCase(expectedSha256.trim())) {
            tmp.delete();
            throw new IOException("SHA-256 mismatch for " + urlString
                    + " (expected " + expectedSha256 + ", got " + got + ")");
        }
        if (dest.exists()) {
            dest.delete();
        }
        if (!tmp.renameTo(dest)) {
            tmp.delete();
            throw new IOException("Failed to move downloaded file to " + dest);
        }
    }

    public static String sha256Hex(File file) throws IOException {
        MessageDigest md = sha256();
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) >= 0) {
                md.update(buf, 0, n);
            }
        }
        return toHex(md.digest());
    }

    private static HttpURLConnection openWithRedirects(String startUrl) throws IOException {
        String current = startUrl;
        for (int i = 0; i < MAX_REDIRECTS; i++) {
            URL url = new URL(current);
            if (!"https".equalsIgnoreCase(url.getProtocol())) {
                throw new IOException("Refusing non-HTTPS download URL: " + current);
            }
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", "SmoothTV-OnTV/1.0");
            int code = conn.getResponseCode();
            if (code == HttpURLConnection.HTTP_MOVED_PERM
                    || code == HttpURLConnection.HTTP_MOVED_TEMP
                    || code == 303
                    || code == 307
                    || code == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null || loc.isEmpty()) {
                    throw new IOException("Redirect without Location header from " + current);
                }
                current = new URL(url, loc).toString();
                continue;
            }
            if (code < 200 || code >= 300) {
                conn.disconnect();
                throw new IOException("HTTP " + code + " fetching " + current);
            }
            return conn;
        }
        throw new IOException("Too many redirects fetching " + startUrl);
    }

    private static MessageDigest sha256() throws IOException {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("SHA-256 unavailable", e);
        }
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format(Locale.US, "%02x", b & 0xFF));
        }
        return sb.toString();
    }
}
