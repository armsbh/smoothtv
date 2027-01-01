package tv.smoothtv.app.core;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Persists pre-change settings and package actions in a simple line-based format so Undo/Restore
 * works cleanly without external JSON dependencies or Android framework stubs.
 */
public final class SnapshotStore {
    public final Map<String, String> settingsBefore = new LinkedHashMap<String, String>();
    public final Set<String> disabledPackages = new LinkedHashSet<String>();
    public final Set<String> starvedPackages = new LinkedHashSet<String>();
    public final Set<String> uninstalledPackages = new LinkedHashSet<String>();
    public String previousAlwaysOnVpn = "";
    public String previousScreensaver = "";
    public String previousRestrictBackground = "";
    public String previousAccessibilityServices = "";
    public String previousAccessibilityEnabled = "";
    public String previousMinFuturity = "";
    public boolean captured;

    public String serialize() {
        StringBuilder sb = new StringBuilder();
        sb.append("# smoothtv snapshot v1\n");
        sb.append("captured=").append(captured ? "1" : "0").append('\n');
        put(sb, "always_on_vpn", previousAlwaysOnVpn);
        put(sb, "screensaver", previousScreensaver);
        put(sb, "restrict_background", previousRestrictBackground);
        put(sb, "a11y_services", previousAccessibilityServices);
        put(sb, "a11y_enabled", previousAccessibilityEnabled);
        put(sb, "min_futurity", previousMinFuturity);
        for (Map.Entry<String, String> e : settingsBefore.entrySet()) {
            put(sb, "setting:" + e.getKey(), e.getValue());
        }
        for (String pkg : disabledPackages) {
            sb.append("disabled=").append(escape(pkg)).append('\n');
        }
        for (String pkg : starvedPackages) {
            sb.append("starved=").append(escape(pkg)).append('\n');
        }
        for (String pkg : uninstalledPackages) {
            sb.append("uninstalled=").append(escape(pkg)).append('\n');
        }
        return sb.toString();
    }

    public static SnapshotStore deserialize(String text) {
        SnapshotStore s = new SnapshotStore();
        if (text == null) {
            return s;
        }
        for (String raw : text.replace("\r", "").split("\n")) {
            if (raw.isEmpty() || raw.startsWith("#")) {
                continue;
            }
            int eq = raw.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String k = raw.substring(0, eq);
            String v = unescape(raw.substring(eq + 1));
            if ("captured".equals(k)) {
                s.captured = "1".equals(v);
            } else if ("always_on_vpn".equals(k)) {
                s.previousAlwaysOnVpn = v;
            } else if ("screensaver".equals(k)) {
                s.previousScreensaver = v;
            } else if ("restrict_background".equals(k)) {
                s.previousRestrictBackground = v;
            } else if ("a11y_services".equals(k)) {
                s.previousAccessibilityServices = v;
            } else if ("a11y_enabled".equals(k)) {
                s.previousAccessibilityEnabled = v;
            } else if ("min_futurity".equals(k)) {
                s.previousMinFuturity = v;
            } else if (k.startsWith("setting:")) {
                s.settingsBefore.put(k.substring("setting:".length()), v);
            } else if ("disabled".equals(k) && !v.isEmpty()) {
                s.disabledPackages.add(v);
            } else if ("starved".equals(k) && !v.isEmpty()) {
                s.starvedPackages.add(v);
            } else if ("uninstalled".equals(k) && !v.isEmpty()) {
                s.uninstalledPackages.add(v);
            }
        }
        return s;
    }

    public void save(File file) throws IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("Cannot create snapshot directory: " + parent);
        }
        File tmp = new File(file.getAbsolutePath() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(serialize().getBytes(StandardCharsets.UTF_8));
        }
        if (file.exists() && !file.delete()) {
            // Fall through; renameTo may still overwrite on POSIX.
        }
        if (!tmp.renameTo(file)) {
            try (FileOutputStream out = new FileOutputStream(file)) {
                out.write(serialize().getBytes(StandardCharsets.UTF_8));
            }
            tmp.delete();
        }
    }

    public static SnapshotStore load(File file) {
        if (!file.isFile()) {
            return new SnapshotStore();
        }
        try (FileInputStream in = new FileInputStream(file);
                ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
            return deserialize(new String(out.toByteArray(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            return new SnapshotStore();
        }
    }

    private static void put(StringBuilder sb, String key, String value) {
        sb.append(key).append('=').append(escape(value == null ? "" : value)).append('\n');
    }

    private static String escape(String v) {
        return v.replace("\\", "\\\\").replace("\n", "\\n").replace("\r", "\\r");
    }

    private static String unescape(String v) {
        StringBuilder sb = new StringBuilder(v.length());
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            if (c == '\\' && i + 1 < v.length()) {
                char next = v.charAt(++i);
                if (next == 'n') sb.append('\n');
                else if (next == 'r') sb.append('\r');
                else sb.append(next);
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
