package tv.smoothtv.app.core;

import android.content.Context;
import android.content.res.AssetManager;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Reads bundled data lists, device catalog, launcher manifest, and embedded launcher APK. */
public final class TvAssets {
    private final AssetManager assets;

    public TvAssets(Context context) {
        this.assets = context.getAssets();
    }

    public String readText(String assetPath) throws IOException {
        try (InputStream in = assets.open(assetPath);
                ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    public String readOptionalText(String assetPath) {
        try {
            return readText(assetPath);
        } catch (IOException e) {
            return "";
        }
    }

    public Set<String> readList(String assetPath) {
        return PackageRules.parseList(readOptionalText(assetPath));
    }

    public List<PackageRules.SettingEntry> readSettings(String assetPath) {
        return PackageRules.parseSettings(readOptionalText(assetPath));
    }

    public List<CatalogEntry> readCatalog() {
        return PackageRules.parseCatalogTsv(readOptionalText("catalog/devices.tsv"));
    }

    public Map<String, String> readLauncherVersionEnv() {
        return PackageRules.parseEnv(readOptionalText("launcher/version.env"));
    }

    public String readBundledLauncherSha256() {
        return readOptionalText("bundled/dumbtv-home.sha256").trim();
    }

    public boolean hasBundledLauncher() {
        try (InputStream in = assets.open("bundled/dumbtv-home.apk")) {
            return in != null;
        } catch (IOException e) {
            return false;
        }
    }

    public File extractBundledLauncher(File destFile) throws IOException {
        File parent = destFile.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("Cannot create cache directory: " + parent);
        }
        File tmp = new File(destFile.getAbsolutePath() + ".tmp");
        try (InputStream in = assets.open("bundled/dumbtv-home.apk");
                FileOutputStream out = new FileOutputStream(tmp)) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
        } catch (IOException e) {
            tmp.delete();
            throw e;
        }
        String expected = readBundledLauncherSha256();
        if (!expected.isEmpty()) {
            String got = Downloader.sha256Hex(tmp);
            if (!got.equalsIgnoreCase(expected)) {
                tmp.delete();
                throw new IOException("Embedded dumbtv-home.apk checksum mismatch");
            }
        }
        if (destFile.exists()) {
            destFile.delete();
        }
        if (!tmp.renameTo(destFile)) {
            tmp.delete();
            throw new IOException("Cannot move extracted launcher APK");
        }
        return destFile;
    }
}
