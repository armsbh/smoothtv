package tv.smoothtv.app.core;

import android.content.Context;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tv.smoothtv.app.adb.AdbClient;
import tv.smoothtv.app.adb.AdbKey;
import tv.smoothtv.app.adb.ShellResult;

/**
 * Runs the full SmoothTV workflow directly on the TV over loopback ADB (127.0.0.1:5555)
 * or against another TV on the local network. Mirrors the repo scripts' safety rules.
 */
public final class SmoothTvEngine {
    public interface Sink {
        void onLog(String line);
        void onStatus(String status);
        void onAuthRequired(String fingerprint);
    }

    public static final class PackageRow {
        public final String pkg;
        public final String category; // recommended | candidate | protected | never | user | system
        public final boolean disabled;
        public final boolean system;
        public final boolean protectedByPolicy;
        public boolean selectedForDisable;

        public PackageRow(
                String pkg,
                String category,
                boolean disabled,
                boolean system,
                boolean protectedByPolicy,
                boolean selectedForDisable) {
            this.pkg = pkg;
            this.category = category;
            this.disabled = disabled;
            this.system = system;
            this.protectedByPolicy = protectedByPolicy;
            this.selectedForDisable = selectedForDisable;
        }
    }

    public static final class VerifyResult {
        public final boolean passed;
        public final int disabledCount;
        public final int blockedOk;
        public final int blockedFail;
        public final boolean youtubeAllowed;
        public final boolean vpnUp;
        public final boolean launcherFront;
        public final List<String> lines;

        public VerifyResult(
                boolean passed,
                int disabledCount,
                int blockedOk,
                int blockedFail,
                boolean youtubeAllowed,
                boolean vpnUp,
                boolean launcherFront,
                List<String> lines) {
            this.passed = passed;
            this.disabledCount = disabledCount;
            this.blockedOk = blockedOk;
            this.blockedFail = blockedFail;
            this.youtubeAllowed = youtubeAllowed;
            this.vpnUp = vpnUp;
            this.launcherFront = launcherFront;
            this.lines = lines;
        }
    }

    private static final int DNSFILTER_VERSION_CODE = 1506103;
    private static final String DNSFILTER_URL =
            "https://f-droid.org/repo/dnsfilter.android_" + DNSFILTER_VERSION_CODE + ".apk";
    private static final String DNSFILTER_SHA256 =
            "3ddd0db322d1ca5fe950ea29dc1788af6e6581bb5f34694085fb4aa2e77b68ad";
    private static final String DNSFILTER_CONF_URL =
            "https://raw.githubusercontent.com/IngoZenz/personaldnsfilter/master/app/src/main/assets/dnsfilter.conf";
    private static final String HAGEZI_URL =
            "https://cdn.jsdelivr.net/gh/hagezi/dns-blocklists@latest/wildcard/native.amazon-onlydomains.txt";

    private static final int SMARTTUBE_VERSION_CODE = 2446;
    private static final String SMARTTUBE_URL =
            "https://github.com/yuliskov/SmartTube/releases/download/32.56s/SmartTube_stable_32.56_universal.apk";
    private static final String SMARTTUBE_SHA256 =
            "4a35b90940612e048e4e9cb9e10379f7db1e84f30375994129f10a571ee04ce5";

    private static final String AOSP_DREAM =
            "com.android.dreams.basic/com.android.dreams.basic.Colors";
    private static final String LAUNCHER_GUARD =
            PackageRules.LAUNCHER_PACKAGE + "/" + PackageRules.LAUNCHER_PACKAGE + ".Guard";
    private static final String OLD_PROJECTIVY_GUARD =
            "com.spocky.projengmenu/com.spocky.projengmenu.services.ProjectivyAccessibilityService";

    private static final Pattern VERSION_CODE_PAT = Pattern.compile("versionCode=([0-9]+)");
    private static final Pattern UID_PAT = Pattern.compile("(?:userId|appId)=([0-9]+)");
    private static final Pattern DEFAULT_GW_PAT = Pattern.compile("default\\s+via\\s+([0-9a-fA-F.:]+)");
    private static final Pattern TUN_UP_PAT = Pattern.compile("^[0-9]+:\\s+tun[0-9]+:.*UP", Pattern.MULTILINE);

    private final Context context;
    private final TvAssets assets;
    private final File snapshotFile;
    private final File cacheDir;
    private final List<CatalogEntry> catalog;

    public SmoothTvEngine(Context context) {
        this.context = context.getApplicationContext();
        this.assets = new TvAssets(this.context);
        this.snapshotFile = new File(this.context.getFilesDir(), "snapshot.v1");
        this.cacheDir = this.context.getCacheDir();
        this.catalog = assets.readCatalog();
    }

    public File getSnapshotFile() {
        return snapshotFile;
    }

    public boolean hasSnapshot() {
        return SnapshotStore.load(snapshotFile).captured;
    }

    public AdbClient connect(String host, int port, final Sink sink)
            throws IOException, GeneralSecurityException {
        sink.onStatus("Loading ADB key...");
        AdbKey key = AdbKey.loadOrCreate(new File(context.getFilesDir(), "adb"));
        sink.onStatus("Connecting to " + host + ":" + port + "...");
        sink.onLog("connecting to " + host + ":" + port + " (key " + key.fingerprint() + ")");
        AdbClient client = AdbClient.connect(
                host,
                port,
                key,
                8000,
                120000,
                new AdbClient.AuthCallback() {
                    @Override
                    public void onAuthorizationRequired(String fp) {
                        sink.onStatus("Approve 'Allow USB debugging?' on the TV");
                        sink.onLog("waiting for TV authorization dialog (fingerprint " + fp + ")");
                        sink.onAuthRequired(fp);
                    }
                });
        sink.onLog("connected (" + client.getBanner().replace("\0", "").trim() + ")");
        return client;
    }

    public DeviceInfo probe(AdbClient adb, String host, int port, Sink sink) throws IOException {
        sink.onStatus("Inspecting TV hardware & packages...");
        DeviceInfo info = new DeviceInfo();
        info.host = host;
        info.port = port;
        info.banner = adb.getBanner().replace("\0", "").trim();
        info.manufacturer = prop(adb, "ro.product.manufacturer");
        info.model = prop(adb, "ro.product.model");
        info.device = prop(adb, "ro.product.device");
        info.buildId = prop(adb, "ro.build.display.id");
        if (info.buildId.isEmpty()) {
            info.buildId = prop(adb, "ro.build.id");
        }
        info.androidRelease = prop(adb, "ro.build.version.release");
        info.sdk = parseIntSafe(prop(adb, "ro.build.version.sdk"), 0);

        if (info.manufacturer.toLowerCase(Locale.US).startsWith("amazon")) {
            info.platform = info.sdk >= 25 ? "fireos" : "fireos5";
        } else {
            info.platform = "androidtv";
        }

        info.gateway = detectGateway(adb);
        info.extraDnsRoutes = detectExtraDns(adb, info.gateway);
        info.privateDnsMode = getSetting(adb, "global", "private_dns_mode");

        Set<String> all = listPackages(adb, "");
        Set<String> dis = listPackages(adb, "-d");
        info.totalPackages = all.size();
        info.disabledCount = dis.size();

        info.dnsFilterInstalled = all.contains(PackageRules.DNSFILTER_PACKAGE);
        if (info.dnsFilterInstalled) {
            info.dnsFilterVersionCode = installedVersionCode(adb, PackageRules.DNSFILTER_PACKAGE);
        }
        info.launcherInstalled = all.contains(PackageRules.LAUNCHER_PACKAGE);
        info.smartTubeInstalled = all.contains(PackageRules.SMARTTUBE_PACKAGE);
        info.alwaysOnVpn = getSetting(adb, "secure", "always_on_vpn_app");
        info.vpnActive = TUN_UP_PAT.matcher(adb.shell("ip addr show").output).find();
        info.frontActivity = frontActivity(adb);
        info.launcherActive = info.frontActivity.startsWith(PackageRules.LAUNCHER_PACKAGE + "/");

        CatalogEntry match = PackageRules.matchCatalog(
                catalog, info.platform, info.model, info.device, info.buildId);
        if (match != null) {
            info.matchedCatalogId = match.id;
            info.matchedCatalogTitle = match.title;
            info.matchedCatalogStatus = match.status;
            info.developerMenu = match.developerMode;
            info.ipLocation = match.ipLocation;
        }
        sink.onLog("detected: " + info.manufacturer + " " + info.model + " · " + info.platformLabel());
        sink.onLog("packages: " + info.totalPackages + " total, " + info.disabledCount + " disabled");
        if (!info.matchedCatalogId.isEmpty()) {
            sink.onLog("catalog match: " + info.matchedCatalogId + " (" + info.matchedCatalogStatus + ")");
        } else {
            sink.onLog("catalog match: none (use Package Builder to inspect this TV)");
        }
        return info;
    }

    public List<PackageRow> buildPackageInventory(AdbClient adb, DeviceInfo info) throws IOException {
        Set<String> all = listPackages(adb, "");
        Set<String> disabled = listPackages(adb, "-d");
        Set<String> third = listPackages(adb, "-3");
        Set<String> never = loadNeverDisable(info);
        Set<String> base = loadBasePackages(info);
        Set<String> alexa = "fireos".equals(info.platform) ? assets.readList("data/fireos/alexa.txt")
                : Collections.<String>emptySet();
        Set<String> prot = loadProtected(info);
        Set<String> candidates = PackageRules.discoverCandidates(all, never);

        List<PackageRow> rows = new ArrayList<PackageRow>();
        for (String pkg : all) {
            boolean isNever = PackageRules.isNeverDisable(pkg, never);
            boolean isDis = disabled.contains(pkg);
            boolean isThird = third.contains(pkg);
            String cat;
            boolean sel = false;
            if (isNever) {
                cat = "never";
            } else if (base.contains(pkg) || alexa.contains(pkg)) {
                cat = "recommended";
                sel = base.contains(pkg) && !isDis;
            } else if (prot.contains(pkg)) {
                cat = "protected";
            } else if (candidates.contains(pkg)) {
                cat = "candidate";
            } else if (isThird) {
                cat = "user";
            } else {
                cat = "system";
            }
            rows.add(new PackageRow(pkg, cat, isDis, !isThird, isNever, sel));
        }
        Collections.sort(rows, new Comparator<PackageRow>() {
            @Override
            public int compare(PackageRow a, PackageRow b) {
                int oa = catRank(a.category);
                int ob = catRank(b.category);
                if (oa != ob) return oa - ob;
                return a.pkg.compareTo(b.pkg);
            }
        });
        return rows;
    }

    private static int catRank(String cat) {
        if ("recommended".equals(cat)) return 0;
        if ("candidate".equals(cat)) return 1;
        if ("protected".equals(cat)) return 2;
        if ("user".equals(cat)) return 3;
        if ("system".equals(cat)) return 4;
        return 5;
    }

    public int[] runFullCleanup(
            AdbClient adb, DeviceInfo info, CleanupOptions options, Sink sink)
            throws IOException {
        if (!info.isSupported()) {
            throw new IOException("Unsupported platform: " + info.platformLabel());
        }

        SnapshotStore snap = SnapshotStore.load(snapshotFile);
        if (!snap.captured) {
            captureSnapshot(adb, info, snap, sink);
        }

        sink.onStatus("Disabling ads, telemetry & applying settings...");
        int[] counts = runDebloatAndSettings(adb, info, options, snap, sink);

        if ("fireos".equals(info.platform)) {
            sink.onStatus("Locking down protected packages...");
            runLockdown(adb, info, options, snap, sink);
        }

        if (options.installDnsFilter) {
            sink.onStatus("Setting up on-device DNS filter...");
            runDnsFilter(adb, info, options, sink);
        }

        if (options.installLauncher) {
            sink.onStatus("Installing dumbtv home from embedded APK...");
            runLauncher(adb, info, snap, sink);
        }

        if (options.installSmartTube) {
            sink.onStatus("Installing SmartTube (ad-free YouTube)...");
            runSmartTube(adb, options, snap, sink);
        }

        snap.save(snapshotFile);
        sink.onLog("done: disabled " + counts[0] + ", protected " + counts[1] + ", suspect " + counts[2]);
        return counts;
    }

    public void applyCustomPackages(
            AdbClient adb,
            DeviceInfo info,
            Set<String> toDisable,
            Set<String> toEnable,
            Sink sink)
            throws IOException {
        Set<String> never = loadNeverDisable(info);
        SnapshotStore snap = SnapshotStore.load(snapshotFile);
        if (!snap.captured) {
            captureSnapshot(adb, info, snap, sink);
        }
        for (String pkg : toDisable) {
            if (PackageRules.isNeverDisable(pkg, never)) {
                sink.onLog("SKIP (never-disable): " + pkg);
                continue;
            }
            ShellResult r = adb.shell("pm disable-user --user 0 " + shQuote(pkg));
            String line = r.firstLine();
            if (line.contains("disabled-user")) {
                snap.disabledPackages.add(pkg);
                sink.onLog("disabled: " + pkg);
            } else {
                sink.onLog(pkg + ": " + line);
            }
        }
        for (String pkg : toEnable) {
            ShellResult r = adb.shell("pm enable --user 0 " + shQuote(pkg));
            snap.disabledPackages.remove(pkg);
            sink.onLog("enabled: " + pkg + " (" + r.firstLine() + ")");
        }
        snap.save(snapshotFile);
    }

    public void captureSnapshot(AdbClient adb, DeviceInfo info, SnapshotStore snap, Sink sink)
            throws IOException {
        sink.onLog("capturing restore snapshot...");
        snap.captured = true;
        snap.previousAlwaysOnVpn = getSetting(adb, "secure", "always_on_vpn_app");
        snap.previousScreensaver = getSetting(adb, "secure", "screensaver_components");
        snap.previousAccessibilityServices = getSetting(adb, "secure", "enabled_accessibility_services");
        snap.previousAccessibilityEnabled = getSetting(adb, "secure", "accessibility_enabled");
        snap.previousRestrictBackground =
                adb.shell("cmd netpolicy get restrict-background").firstLine();
        if (info.sdk >= 31) {
            snap.previousMinFuturity =
                    adb.shell("device_config get alarm_manager min_futurity").firstLine();
        } else {
            snap.previousMinFuturity = getSetting(adb, "global", "alarm_manager_constants");
        }
        for (PackageRules.SettingEntry e : loadSettings(info, true)) {
            snap.settingsBefore.put(e.namespace + ":" + e.key, getSetting(adb, e.namespace, e.key));
        }
        snap.save(snapshotFile);
        sink.onLog("snapshot saved (" + snap.settingsBefore.size() + " settings)");
    }

    private int[] runDebloatAndSettings(
            AdbClient adb, DeviceInfo info, CleanupOptions options, SnapshotStore snap, Sink sink)
            throws IOException {
        Set<String> all = listPackages(adb, "");
        Set<String> never = loadNeverDisable(info);
        Set<String> base = loadBasePackages(info);
        Set<String> alexa = "fireos".equals(info.platform) ? assets.readList("data/fireos/alexa.txt")
                : Collections.<String>emptySet();
        List<String> targets = PackageRules.buildCleanupList(
                info.platform, base, alexa, never, options);

        int disabled = 0;
        int prot = 0;
        int suspect = 0;
        for (String pkg : targets) {
            if (!all.contains(pkg)) {
                continue;
            }
            ShellResult r = adb.shell("pm disable-user --user 0 " + shQuote(pkg));
            String out = r.firstLine();
            if (out.contains("disabled-user")) {
                disabled++;
                snap.disabledPackages.add(pkg);
                sink.onLog("  disabled   " + pkg);
            } else if (out.contains("protected")) {
                prot++;
                sink.onLog("  PROTECTED  " + pkg);
            } else if (out.contains("Shell cannot change component state")) {
                String dump = adb.shell("dumpsys package " + shQuote(pkg)).output;
                if (dump.contains("enabled=2 ")) {
                    sink.onLog("  sys-off    " + pkg);
                } else {
                    suspect++;
                    sink.onLog("  SUSPECT    " + pkg + ": " + out);
                }
            } else {
                suspect++;
                sink.onLog("  SUSPECT    " + pkg + ": " + out);
            }
        }

        // Remove only explicitly requested user packages (never-disable enforced).
        Set<String> third = listPackages(adb, "-3");
        for (String pkg : options.removePackages) {
            if (PackageRules.isNeverDisable(pkg, never) || !all.contains(pkg)) {
                continue;
            }
            if (third.contains(pkg)) {
                ShellResult r = adb.shell("pm uninstall --user 0 " + shQuote(pkg));
                if (r.firstLine().startsWith("Success")) {
                    snap.uninstalledPackages.add(pkg);
                    sink.onLog("  removed    " + pkg);
                }
            } else {
                ShellResult r = adb.shell("pm disable-user --user 0 " + shQuote(pkg));
                if (r.firstLine().contains("disabled-user")) {
                    disabled++;
                    snap.disabledPackages.add(pkg);
                    sink.onLog("  disabled   " + pkg);
                }
            }
        }

        // Starve processes that kept running after disable-user.
        String live = adb.shell("ps -A -o NAME 2>/dev/null || ps").output;
        for (String pkg : targets) {
            if (!live.contains(pkg) || PackageRules.isNeverDisable(pkg, never)) {
                continue;
            }
            starvePackage(adb, info.sdk, pkg, snap);
            sink.onLog("  starved    " + pkg);
        }

        // Screensaver fallback if the active dream package is disabled.
        String dream = getSetting(adb, "secure", "screensaver_components");
        if (dream != null && !dream.isEmpty() && !"null".equals(dream)) {
            int slash = dream.indexOf('/');
            String dreamPkg = slash > 0 ? dream.substring(0, slash) : dream;
            Set<String> disNow = listPackages(adb, "-d");
            if (disNow.contains(dreamPkg) && all.contains("com.android.dreams.basic")) {
                adb.shell("settings put secure screensaver_components " + shQuote(AOSP_DREAM));
                sink.onLog("  screensaver switched to Android Basic Colors");
            }
        }

        // Privacy settings (animator_duration_scale stays 1.0 per Fire OS 8 quirk).
        for (PackageRules.SettingEntry e : loadSettings(info, !options.alexa)) {
            putSetting(adb, e.namespace, e.key, e.value);
            sink.onLog("  setting    " + e.key + " = " + e.value);
        }

        return new int[] {disabled, prot, suspect};
    }

    private void runLockdown(
            AdbClient adb, DeviceInfo info, CleanupOptions options, SnapshotStore snap, Sink sink)
            throws IOException {
        adb.shell("cmd netpolicy set restrict-background true");
        Set<String> all = listPackages(adb, "");
        for (String pkg : loadProtected(info)) {
            if (options.keepPackages.contains(pkg) || !all.contains(pkg)) {
                continue;
            }
            int uid = uidOf(adb, pkg);
            if (uid < 10000) {
                sink.onLog("  skip shared uid " + uid + ": " + pkg);
                continue;
            }
            starvePackage(adb, info.sdk, pkg, snap);
            sink.onLog("  locked down " + pkg + " (uid " + uid + ")");
        }
        adb.shell("appops write-settings");
    }

    private void runDnsFilter(
            AdbClient adb, DeviceInfo info, CleanupOptions options, Sink sink)
            throws IOException {
        if (info.gateway.isEmpty()) {
            sink.onLog("warning: could not detect default gateway; skipping DNS filter");
            return;
        }
        String extraRaw = assets.readOptionalText("data/blocklists/extra-hosts.txt");
        String alexaRaw = assets.readOptionalText("data/blocklists/alexa-hosts.txt");
        Set<String> extra = PackageRules.parseList(extraRaw);
        Set<String> alexa = PackageRules.parseList(alexaRaw);

        sink.onLog("fetching HaGeZi Amazon tracker list...");
        String hagezi = "";
        try {
            String fetched = Downloader.fetchText(HAGEZI_URL);
            String err = PackageRules.validateFeed(fetched, PackageRules.MIN_FEED_ENTRIES);
            if (err != null) {
                sink.onLog("warning: " + err + " — using bundled extra-hosts only");
            } else {
                hagezi = fetched;
                sink.onLog("tracker feed validated");
            }
        } catch (IOException e) {
            sink.onLog("warning: tracker download failed (" + e.getMessage() + ") — using bundled lists");
        }
        List<String> blocklist = PackageRules.composeBlocklist(
                hagezi, extra, alexa, options.prime, options.alexa);
        StringBuilder listBuf = new StringBuilder();
        for (String h : blocklist) {
            listBuf.append(h).append('\n');
        }
        byte[] listBytes = listBuf.toString().getBytes(StandardCharsets.UTF_8);
        sink.onLog("blocklist ready: " + blocklist.size() + " entries");

        int installed = installedVersionCode(adb, PackageRules.DNSFILTER_PACKAGE);
        if (installed == DNSFILTER_VERSION_CODE) {
            sink.onLog("personalDNSfilter " + DNSFILTER_VERSION_CODE + " already installed");
        } else {
            File apk = new File(cacheDir, "personalDNSfilter.apk");
            sink.onLog("downloading personalDNSfilter " + DNSFILTER_VERSION_CODE + "...");
            Downloader.downloadVerified(DNSFILTER_URL, apk, DNSFILTER_SHA256, null);
            sink.onLog("checksum ok; installing personalDNSfilter...");
            ShellResult ir = adb.installApk(apk);
            apk.delete();
            if (!ir.output.contains("Success")
                    && installedVersionCode(adb, PackageRules.DNSFILTER_PACKAGE) != DNSFILTER_VERSION_CODE) {
                throw new IOException("personalDNSfilter install failed: " + ir.firstLine());
            }
        }

        adb.shell("pm enable --user 0 " + PackageRules.DNSFILTER_PACKAGE);
        adb.shell("appops set " + PackageRules.DNSFILTER_PACKAGE + " ACTIVATE_VPN allow");
        adb.shell("dumpsys deviceidle whitelist +" + PackageRules.DNSFILTER_PACKAGE);
        adb.shell("appops write-settings");

        // Fire OS 8 / Android 11+ blocks adb writes to Android/data/<pkg>.
        String dir = "/sdcard/Android/data/" + PackageRules.DNSFILTER_PACKAGE + "/files/PersonalDNSFilter";
        adb.shell("am start -n " + PackageRules.DNSFILTER_PACKAGE + "/.DNSProxyActivity");
        boolean dirReady = false;
        for (int i = 0; i < 4; i++) {
            sleepQuiet(2000);
            if (adb.shell("test -d " + dir + " && echo YES").output.contains("YES")) {
                dirReady = true;
                break;
            }
        }

        if (!dirReady && info.isAndroid11Plus()) {
            String media = "/sdcard/Android/media/" + PackageRules.DNSFILTER_PACKAGE;
            adb.shell("mkdir -p " + media);
            adb.shell("pm grant " + PackageRules.DNSFILTER_PACKAGE + " android.permission.READ_EXTERNAL_STORAGE");
            adb.shell("pm grant " + PackageRules.DNSFILTER_PACKAGE + " android.permission.WRITE_EXTERNAL_STORAGE");
            adb.pushBytes(media + "/dumbtv-blocklist.txt", listBytes);
            putSetting(adb, "secure", "always_on_vpn_app", PackageRules.DNSFILTER_PACKAGE);
            sink.onLog("Fire OS 8/Android 11+: staged blocklist to " + media + "/dumbtv-blocklist.txt");
            sink.onLog("One manual step in personalDNSfilter -> Advanced settings -> Configure filter update:");
            sink.onLog("  add file:///storage/emulated/0/Android/media/dnsfilter.android/dumbtv-blocklist.txt");
            sink.onLog("  untick other lists, restart filter, and reboot the TV.");
            return;
        }

        if (!dirReady) {
            throw new IOException("personalDNSfilter did not create " + dir);
        }

        String confTemplate = Downloader.fetchText(DNSFILTER_CONF_URL);
        String patched = PackageRules.patchDnsFilterConfig(
                confTemplate,
                info.allDnsRoutes(),
                info.gateway,
                options.dnsUpstream,
                options.systemDns,
                info.sdk,
                options.filterAutostart);

        // Safe here during initial push before reboot/restart (mirrors scripts/dnsfilter.sh).
        adb.shell("am force-stop " + PackageRules.DNSFILTER_PACKAGE);
        sleepQuiet(1500);
        adb.pushBytes(dir + "/dnsfilter.conf", patched.getBytes(StandardCharsets.UTF_8));
        adb.shell("rm -rf " + dir + "/FILTERHOSTS.TXT.idx; touch " + dir + "/IDX_OUTDATED");
        adb.pushBytes(dir + "/FILTERHOSTS.TXT", listBytes);
        String dldCnt = blocklist.size() + "\n" + (System.currentTimeMillis() / 1000L) + "000\n";
        adb.pushBytes(dir + "/FILTERHOSTS.TXT.DLD_CNT", dldCnt.getBytes(StandardCharsets.UTF_8));
        putSetting(adb, "secure", "always_on_vpn_app", PackageRules.DNSFILTER_PACKAGE);
        adb.shell("am start -n " + PackageRules.DNSFILTER_PACKAGE + "/.DNSProxyActivity");
        sleepQuiet(3000);
        sink.onLog("personalDNSfilter configured with " + blocklist.size() + " entries (reboot recommended)");
    }

    public void runLauncher(AdbClient adb, DeviceInfo info, SnapshotStore snap, Sink sink)
            throws IOException {
        if (!assets.hasBundledLauncher()) {
            throw new IOException("Embedded dumbtv-home.apk is missing from this build");
        }
        File apk = assets.extractBundledLauncher(new File(cacheDir, "dumbtv-home.apk"));
        sink.onLog("installing embedded dumbtv-home.apk (" + (apk.length() / 1024) + " KB)...");
        ShellResult ir = adb.installApk(apk);
        String out = ir.output;
        if (out.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE")) {
            throw new IOException("Installed dumbtv home uses a different signing key. "
                    + "Back up home.conf and uninstall tv.dumbtv.home first.");
        }
        if (!out.contains("Success")) {
            throw new IOException("dumbtv home install failed: " + ir.firstLine());
        }
        sink.onLog("installed " + PackageRules.LAUNCHER_PACKAGE);

        adb.shell("dumpsys deviceidle whitelist +" + PackageRules.LAUNCHER_PACKAGE);
        adb.shell("appops set " + PackageRules.LAUNCHER_PACKAGE + " AUTO_START allow");
        adb.shell("appops write-settings");

        if (info.isFireOs6()) {
            setGuard(adb, "");
            adb.shell("appops set " + PackageRules.LAUNCHER_PACKAGE + " GET_USAGE_STATS allow");
            setFuturity(adb, info.sdk, true, snap);
            adb.shell("am start -n " + PackageRules.LAUNCHER_PACKAGE + "/.Home");
            sink.onLog("HOME configured via Keeper (Fire OS 6, no accessibility needed)");
            return;
        }

        adb.shell("cmd package set-home-activity " + PackageRules.LAUNCHER_PACKAGE + "/.Home");
        setFuturity(adb, info.sdk, true, snap);
        boolean bound = false;
        for (int attempt = 1; attempt <= 3; attempt++) {
            if (attempt > 1) {
                sink.onLog("re-binding HOME guard (attempt " + attempt + ")...");
            }
            setGuard(adb, LAUNCHER_GUARD);
            for (int i = 0; i < 10; i++) {
                sleepQuiet(1000);
                String dump = adb.shell("dumpsys accessibility").output;
                if (dump.contains("dumbtv home") || dump.contains(LAUNCHER_GUARD)
                        || dump.contains(PackageRules.LAUNCHER_PACKAGE + "/.Guard")) {
                    bound = true;
                    break;
                }
            }
            if (bound) break;
        }
        if (!bound) {
            sink.onLog("warning: HOME guard did not report bound yet; check Parental Controls");
        } else {
            sink.onLog("HOME guard bound (" + LAUNCHER_GUARD + ")");
        }
        adb.shell("input keyevent KEYCODE_WAKEUP");
        adb.shell("am start -n " + PackageRules.LAUNCHER_PACKAGE + "/.Home");
    }

    private void runSmartTube(
            AdbClient adb, CleanupOptions options, SnapshotStore snap, Sink sink)
            throws IOException {
        int code = installedVersionCode(adb, PackageRules.SMARTTUBE_PACKAGE);
        if (code >= SMARTTUBE_VERSION_CODE) {
            sink.onLog("SmartTube already installed (versionCode " + code + ")");
        } else {
            File apk = new File(cacheDir, "smarttube.apk");
            sink.onLog("downloading SmartTube 32.56s...");
            Downloader.downloadVerified(SMARTTUBE_URL, apk, SMARTTUBE_SHA256, null);
            sink.onLog("checksum ok; installing SmartTube...");
            ShellResult ir = adb.installApk(apk);
            apk.delete();
            if (!ir.output.contains("Success")
                    && installedVersionCode(adb, PackageRules.SMARTTUBE_PACKAGE) < SMARTTUBE_VERSION_CODE) {
                throw new IOException("SmartTube install failed: " + ir.firstLine());
            }
            sink.onLog("SmartTube installed");
        }
        if (options.disableStockYouTube) {
            ShellResult r = adb.shell("pm disable-user --user 0 " + PackageRules.FIRETV_YOUTUBE_PACKAGE);
            if (r.firstLine().contains("disabled-user")) {
                snap.disabledPackages.add(PackageRules.FIRETV_YOUTUBE_PACKAGE);
                sink.onLog("disabled stock YouTube (reversible)");
            }
        }
    }

    public VerifyResult verify(AdbClient adb, DeviceInfo info, CleanupOptions options, Sink sink)
            throws IOException {
        sink.onStatus("Verifying TV state...");
        List<String> lines = new ArrayList<String>();
        int disabled = listPackages(adb, "-d").size();
        boolean vpnUp = TUN_UP_PAT.matcher(adb.shell("ip addr show").output).find();
        String front = frontActivity(adb);
        boolean launcherFront = front.startsWith(PackageRules.LAUNCHER_PACKAGE + "/");
        int blockedOk = 0;
        int blockedFail = 0;
        boolean youtubeOk = true;

        if (options.installDnsFilter) {
            List<String> expected = PackageRules.expectedBlockedHosts(
                    assets.readList("data/blocklists/verify-blocked.txt"),
                    options.prime,
                    options.alexa);
            for (String h : expected) {
                String ping = adb.shell("ping -c1 -W2 " + shQuote(h)).firstLine();
                if (ping.contains("0.0.0.0") || ping.contains("127.0.0.1")) {
                    blockedOk++;
                    lines.add("ok       " + h + "  blocked");
                } else {
                    blockedFail++;
                    lines.add("FAIL     " + h + "  not blocked");
                }
            }
            String yt = adb.shell("ping -c1 -W2 www.youtube.com").firstLine();
            if (yt.contains("0.0.0.0") || yt.contains("127.0.0.1")) {
                youtubeOk = false;
                lines.add("FAIL     www.youtube.com  wrongly blocked");
            } else {
                lines.add("ok       www.youtube.com  resolves");
            }
            lines.add((vpnUp ? "ok       " : "warn     ") + "vpn tunnel " + (vpnUp ? "up" : "down"));
        }

        lines.add("info     packages disabled: " + disabled);
        lines.add("info     front activity: " + (front.isEmpty() ? "(unknown)" : front));
        for (String l : lines) {
            sink.onLog(l);
        }
        boolean passed = blockedFail == 0 && youtubeOk && (!options.installDnsFilter || vpnUp);
        return new VerifyResult(passed, disabled, blockedOk, blockedFail, youtubeOk, vpnUp, launcherFront, lines);
    }

    public void restore(AdbClient adb, DeviceInfo info, Sink sink) throws IOException {
        sink.onStatus("Restoring TV from snapshot...");
        SnapshotStore snap = SnapshotStore.load(snapshotFile);

        Set<String> toEnable = new LinkedHashSet<String>(snap.disabledPackages);
        toEnable.addAll(loadBasePackages(info));
        if ("fireos".equals(info.platform)) {
            toEnable.addAll(assets.readList("data/fireos/alexa.txt"));
        }
        toEnable.add(PackageRules.DNSFILTER_PACKAGE);
        toEnable.add(PackageRules.FIRETV_YOUTUBE_PACKAGE);

        Set<String> disabledNow = listPackages(adb, "-d");
        for (String pkg : toEnable) {
            if (disabledNow.contains(pkg)) {
                adb.shell("pm enable --user 0 " + shQuote(pkg));
                sink.onLog("  re-enabled " + pkg);
            }
        }

        // Undo background restrictions.
        Set<String> starved = new LinkedHashSet<String>(snap.starvedPackages);
        starved.addAll(loadProtected(info));
        for (String pkg : starved) {
            int uid = uidOf(adb, pkg);
            String op = info.sdk < 28 ? "RUN_IN_BACKGROUND" : "RUN_ANY_IN_BACKGROUND";
            adb.shell("appops set " + shQuote(pkg) + " " + op + " allow");
            if (uid >= 10000) {
                adb.shell("cmd netpolicy remove restrict-background-blacklist " + uid);
            }
        }
        if ("false".equalsIgnoreCase(snap.previousRestrictBackground) || !snap.captured) {
            adb.shell("cmd netpolicy set restrict-background false");
        }

        // Restore settings.
        if (snap.captured && !snap.settingsBefore.isEmpty()) {
            for (Map.Entry<String, String> e : snap.settingsBefore.entrySet()) {
                int colon = e.getKey().indexOf(':');
                if (colon <= 0) continue;
                String ns = e.getKey().substring(0, colon);
                String key = e.getKey().substring(colon + 1);
                String val = e.getValue();
                if (val == null || val.isEmpty() || "null".equals(val)) {
                    adb.shell("settings delete " + ns + " " + shQuote(key));
                } else {
                    putSetting(adb, ns, key, val);
                }
            }
        } else {
            for (PackageRules.SettingEntry e : loadSettingsRestore(info)) {
                putSetting(adb, e.namespace, e.key, e.value);
            }
        }

        if (snap.captured && !snap.previousScreensaver.isEmpty() && !"null".equals(snap.previousScreensaver)) {
            putSetting(adb, "secure", "screensaver_components", snap.previousScreensaver);
        }
        if (snap.previousAlwaysOnVpn.isEmpty() || "null".equals(snap.previousAlwaysOnVpn)) {
            adb.shell("settings delete secure always_on_vpn_app");
        } else {
            putSetting(adb, "secure", "always_on_vpn_app", snap.previousAlwaysOnVpn);
        }

        // Hand HOME back to stock launcher.
        adb.shell("am force-stop " + PackageRules.LAUNCHER_PACKAGE);
        adb.shell("appops set " + PackageRules.LAUNCHER_PACKAGE + " GET_USAGE_STATS default");
        adb.shell("appops set " + PackageRules.LAUNCHER_PACKAGE + " AUTO_START default");
        setFuturity(adb, info.sdk, false, snap);
        setGuard(adb, "");
        adb.shell("dumpsys deviceidle whitelist -" + PackageRules.LAUNCHER_PACKAGE);
        adb.shell("appops write-settings");
        adb.shell("am start -a android.intent.action.MAIN -c android.intent.category.HOME");
        sink.onLog("restore complete (HOME returned to system launcher)");
    }

    private void starvePackage(AdbClient adb, int sdk, String pkg, SnapshotStore snap)
            throws IOException {
        String op = sdk < 28 ? "RUN_IN_BACKGROUND" : "RUN_ANY_IN_BACKGROUND";
        adb.shell("appops set " + shQuote(pkg) + " " + op + " ignore");
        adb.shell("am force-stop " + shQuote(pkg));
        int uid = uidOf(adb, pkg);
        if (uid >= 10000) {
            adb.shell("cmd netpolicy add restrict-background-blacklist " + uid);
        }
        snap.starvedPackages.add(pkg);
    }

    private void setGuard(AdbClient adb, String serviceComponent) throws IOException {
        String orig = getSetting(adb, "secure", "enabled_accessibility_services");
        if ("null".equals(orig)) orig = "";
        List<String> kept = new ArrayList<String>();
        for (String item : orig.split(":")) {
            String trimmed = item.trim();
            if (trimmed.isEmpty()
                    || LAUNCHER_GUARD.equals(trimmed)
                    || (PackageRules.LAUNCHER_PACKAGE + "/.Guard").equals(trimmed)
                    || OLD_PROJECTIVY_GUARD.equals(trimmed)) {
                continue;
            }
            kept.add(trimmed);
        }
        if (serviceComponent != null && !serviceComponent.isEmpty()) {
            kept.add(serviceComponent);
        }
        StringBuilder joined = new StringBuilder();
        for (String s : kept) {
            if (joined.length() > 0) joined.append(':');
            joined.append(s);
        }
        putSetting(adb, "secure", "accessibility_enabled", "0");
        putSetting(adb, "secure", "enabled_accessibility_services", "");
        sleepQuiet(900);
        if (joined.length() > 0) {
            putSetting(adb, "secure", "enabled_accessibility_services", joined.toString());
            putSetting(adb, "secure", "accessibility_enabled", "1");
        } else {
            putSetting(adb, "secure", "accessibility_enabled", "0");
        }
    }

    private void setFuturity(AdbClient adb, int sdk, boolean on, SnapshotStore snap)
            throws IOException {
        if (sdk >= 31) {
            if (on) {
                adb.shell("device_config put alarm_manager min_futurity 0");
            } else if (!snap.previousMinFuturity.isEmpty() && !"null".equals(snap.previousMinFuturity)) {
                adb.shell("device_config put alarm_manager min_futurity " + shQuote(snap.previousMinFuturity));
            } else {
                adb.shell("device_config delete alarm_manager min_futurity");
            }
            return;
        }
        String cur = getSetting(adb, "global", "alarm_manager_constants");
        if ("null".equals(cur)) cur = "";
        List<String> parts = new ArrayList<String>();
        for (String token : cur.split(",")) {
            String t = token.trim();
            if (!t.isEmpty() && !t.startsWith("min_futurity=")) {
                parts.add(t);
            }
        }
        if (on) {
            parts.add("min_futurity=0");
        } else if (snap.previousMinFuturity != null && snap.previousMinFuturity.contains("min_futurity=")) {
            for (String token : snap.previousMinFuturity.split(",")) {
                if (token.trim().startsWith("min_futurity=")) {
                    parts.add(token.trim());
                }
            }
        }
        StringBuilder out = new StringBuilder();
        for (String p : parts) {
            if (out.length() > 0) out.append(',');
            out.append(p);
        }
        if (out.length() > 0) {
            putSetting(adb, "global", "alarm_manager_constants", out.toString());
        } else {
            adb.shell("settings delete global alarm_manager_constants");
        }
    }

    private Set<String> loadNeverDisable(DeviceInfo info) {
        if ("fireos".equals(info.platform)) {
            return assets.readList(info.sdk < 28
                    ? "data/fireos6/never-disable.txt" : "data/fireos/never-disable.txt");
        }
        return assets.readList("data/androidtv/never-disable.txt");
    }

    private Set<String> loadBasePackages(DeviceInfo info) {
        if ("fireos".equals(info.platform)) {
            return assets.readList(info.sdk < 28
                    ? "data/fireos6/packages.txt" : "data/fireos/packages.txt");
        }
        return assets.readList("data/androidtv/packages.txt");
    }

    private Set<String> loadProtected(DeviceInfo info) {
        if ("fireos".equals(info.platform)) {
            return assets.readList(info.sdk < 28
                    ? "data/fireos6/protected.txt" : "data/fireos/protected.txt");
        }
        return assets.readList("data/androidtv/protected.txt");
    }

    private List<PackageRules.SettingEntry> loadSettings(DeviceInfo info, boolean includeAlexaOff) {
        if ("fireos".equals(info.platform)) {
            List<PackageRules.SettingEntry> out = new ArrayList<PackageRules.SettingEntry>(
                    assets.readSettings("data/fireos/settings.txt"));
            if (includeAlexaOff) {
                out.addAll(assets.readSettings("data/fireos/settings.alexa.txt"));
            }
            return out;
        }
        return assets.readSettings("data/androidtv/settings.txt");
    }

    private List<PackageRules.SettingEntry> loadSettingsRestore(DeviceInfo info) {
        return assets.readSettings("fireos".equals(info.platform)
                ? "data/fireos/settings.restore.txt" : "data/androidtv/settings.restore.txt");
    }

    private static String prop(AdbClient adb, String key) throws IOException {
        return adb.shell("getprop " + key).firstLine();
    }

    private static String getSetting(AdbClient adb, String ns, String key) throws IOException {
        String val = adb.shell("settings get " + ns + " " + shQuote(key)).firstLine();
        return "null".equals(val) ? "" : val;
    }

    private static void putSetting(AdbClient adb, String ns, String key, String value)
            throws IOException {
        String safeVal = value == null ? "" : value;
        adb.shell("settings put " + ns + " " + shQuote(key) + " "
                + (safeVal.isEmpty() ? "\"\"" : shQuote(safeVal)));
        String got = getSetting(adb, ns, key);
        if (!safeVal.equals(got) && "secure".equals(ns)) {
            // Fire OS 6 silently drops some writes via `settings put secure`.
            adb.shell("content insert --uri content://settings/secure --bind "
                    + shQuote("name:s:" + key) + " --bind " + shQuote("value:s:" + safeVal));
        }
    }

    private static Set<String> listPackages(AdbClient adb, String flag) throws IOException {
        Set<String> out = new LinkedHashSet<String>();
        ShellResult r = adb.shell("pm list packages" + (flag.isEmpty() ? "" : " " + flag));
        for (String line : r.output.replace("\r", "").split("\n")) {
            String t = line.trim();
            if (t.startsWith("package:")) {
                out.add(t.substring("package:".length()).trim());
            }
        }
        return out;
    }

    private static int installedVersionCode(AdbClient adb, String pkg) throws IOException {
        ShellResult r = adb.shell("dumpsys package " + shQuote(pkg));
        Matcher m = VERSION_CODE_PAT.matcher(r.output);
        if (m.find()) {
            return parseIntSafe(m.group(1), 0);
        }
        return 0;
    }

    private static int uidOf(AdbClient adb, String pkg) throws IOException {
        ShellResult r = adb.shell("dumpsys package " + shQuote(pkg));
        Matcher m = UID_PAT.matcher(r.output);
        if (m.find()) {
            return parseIntSafe(m.group(1), -1);
        }
        return -1;
    }

    private static String detectGateway(AdbClient adb) throws IOException {
        String out = adb.shell("ip route").output;
        Matcher m = DEFAULT_GW_PAT.matcher(out);
        return m.find() ? m.group(1) : "";
    }

    private static List<String> detectExtraDns(AdbClient adb, String gateway) throws IOException {
        List<String> extra = new ArrayList<String>();
        for (int i = 1; i <= 4; i++) {
            String ip = prop(adb, "net.dns" + i);
            if (ip.isEmpty() || ip.equals(gateway) || ip.startsWith("127.") || "::1".equals(ip)) {
                continue;
            }
            if ((ip.contains(".") || ip.contains(":")) && !extra.contains(ip)) {
                extra.add(ip);
            }
        }
        return extra;
    }

    private static String frontActivity(AdbClient adb) throws IOException {
        String out = adb.shell("dumpsys window 2>/dev/null | grep -m1 mCurrentFocus").firstLine();
        int u0 = out.indexOf(" u0 ");
        if (u0 >= 0) {
            out = out.substring(u0 + 4);
        }
        if (out.endsWith("}")) {
            out = out.substring(0, out.length() - 1);
        }
        return out.trim();
    }

    private static int parseIntSafe(String s, int fallback) {
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static String shQuote(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }

    private static void sleepQuiet(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }
}
