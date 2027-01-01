package tv.smoothtv.app.tests;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import tv.smoothtv.app.core.CatalogEntry;
import tv.smoothtv.app.core.CleanupOptions;
import tv.smoothtv.app.core.DeviceInfo;
import tv.smoothtv.app.core.PackageRules;

/** Host-side tests for safety guardrails, blocklist composition, discovery, and privacy scrubbing. */
public final class PackageRulesTest {
    public static void main(String[] args) {
        testNeverDisableSafetyFloor();
        testLauncherOffSkipsDeveloperDataService();
        testComposeBlocklistPrimeAndAlexa();
        testValidateFeed();
        testDiscoverCandidates();
        testCatalogMatching();
        testPrivacyScrubbingAndYaml();
        System.out.println("PackageRulesTest passed");
    }

    private static void testNeverDisableSafetyFloor() {
        Set<String> base = setOf(
                "com.amazon.ads.pkg",
                "com.amazon.vizzini",
                "com.amazon.tv.launcher",
                "tv.smoothtv.app",
                "tv.dumbtv.home",
                "dnsfilter.android",
                "com.google.android.apps.tv.launcherx");
        Set<String> alexa = setOf("com.amazon.aca");
        CleanupOptions opts = new CleanupOptions();
        opts.alexa = false;
        opts.keepPackages.add("com.amazon.aca");
        opts.customDisablePackages.add("com.vendor.telemetry");
        opts.customDisablePackages.add("com.amazon.tv.settings.v2");

        List<String> out = PackageRules.buildCleanupList(
                "fireos", base, alexa, Collections.<String>emptySet(), opts);
        check(out.contains("com.amazon.ads.pkg"), "ad pkg included");
        check(out.contains("com.vendor.telemetry"), "custom pkg included");
        check(!out.contains("com.amazon.aca"), "keep list honored");
        check(!out.contains("com.amazon.vizzini"), "vizzini never disabled");
        check(!out.contains("com.amazon.tv.launcher"), "launcher never disabled");
        check(!out.contains("com.amazon.tv.settings.v2"), "settings never disabled");
        check(!out.contains("tv.smoothtv.app"), "self never disabled");
        check(!out.contains("tv.dumbtv.home"), "dumbtv home never disabled");
        check(!out.contains("dnsfilter.android"), "dnsfilter never disabled");
        check(!out.contains("com.google.android.apps.tv.launcherx"), "launcherx never disabled");
    }

    private static void testLauncherOffSkipsDeveloperDataService() {
        Set<String> base = setOf(PackageRules.DEVELOPER_DATASERVICE, "com.amazon.metrics");
        CleanupOptions opts = new CleanupOptions();
        opts.installLauncher = false;
        List<String> off = PackageRules.buildCleanupList(
                "fireos", base, Collections.<String>emptySet(), Collections.<String>emptySet(), opts);
        check(!off.contains(PackageRules.DEVELOPER_DATASERVICE), "skipped when launcher=false");
        opts.installLauncher = true;
        List<String> on = PackageRules.buildCleanupList(
                "fireos", base, Collections.<String>emptySet(), Collections.<String>emptySet(), opts);
        check(on.contains(PackageRules.DEVELOPER_DATASERVICE), "included when launcher=true");
    }

    private static void testComposeBlocklistPrimeAndAlexa() {
        String hagezi = "# comment\ntracker.amazon.com\naiv-cdn.net\naiv-delivery.net\ntracker.amazon.com\n";
        Set<String> extra = setOf("softwareupdates.amazon.com", "device-messaging-na.amazon.com");
        Set<String> alexa = setOf("api.amazonalexa.com");

        List<String> keepBoth = PackageRules.composeBlocklist(hagezi, extra, alexa, true, true);
        check(keepBoth.contains("tracker.amazon.com"), "tracker present");
        check(keepBoth.contains("softwareupdates.amazon.com"), "ota present");
        check(!keepBoth.contains("aiv-cdn.net"), "aiv-cdn excluded when prime=true");
        check(!keepBoth.contains("aiv-delivery.net"), "aiv-delivery excluded when prime=true");
        check(!keepBoth.contains("device-messaging-na.amazon.com"), "adm excluded when prime=true");
        check(!keepBoth.contains("api.amazonalexa.com"), "alexa excluded when alexa=true");
        check(keepBoth.size() == 2, "deduplicated count == 2");

        List<String> blockBoth = PackageRules.composeBlocklist(hagezi, extra, alexa, false, false);
        check(blockBoth.contains("aiv-cdn.net"), "aiv-cdn blocked when prime=false");
        check(blockBoth.contains("device-messaging-na.amazon.com"), "adm blocked when prime=false");
        check(blockBoth.contains("api.amazonalexa.com"), "alexa blocked when alexa=false");
    }

    private static void testValidateFeed() {
        StringBuilder good = new StringBuilder("# header\n");
        for (int i = 0; i < 55; i++) {
            good.append("t").append(i).append(".amazon.com\n");
        }
        check(PackageRules.validateFeed(good.toString(), 50) == null, "valid feed accepted");
        check(PackageRules.validateFeed("<html>captive portal</html>", 1) != null, "html rejected");
        check(PackageRules.validateFeed("a.amazon.com\nb.amazon.com\n", 50) != null, "short feed rejected");
    }

    private static void testDiscoverCandidates() {
        Set<String> all = setOf(
                "com.vendor.analytics.service",
                "com.vendor.adservice",
                "com.amazon.tv.launcher",
                "com.android.systemui",
                "com.example.videoplayer");
        Set<String> cands = PackageRules.discoverCandidates(all, setOf("com.vendor.adservice"));
        check(cands.contains("com.vendor.analytics.service"), "analytics flagged");
        check(!cands.contains("com.vendor.adservice"), "never-disable respected");
        check(!cands.contains("com.amazon.tv.launcher"), "essential launcher skipped");
        check(!cands.contains("com.android.systemui"), "essential systemui skipped");
        check(!cands.contains("com.example.videoplayer"), "normal app skipped");
    }

    private static void testCatalogMatching() {
        List<CatalogEntry> entries = Arrays.asList(
                new CatalogEntry("fireos-amazon-aftkrt", "fireos", "Stick 4K Max", "tested",
                        "AFTKRT (codename karat)", "RS8185.3891N", "dev", "net"),
                new CatalogEntry("fireos-amazon-aftkrt-rs8160", "fireos", "Stick 4K Max RS8160", "partial",
                        "AFTKRT (codename karat)", "RS8160.1234N", "dev", "net"));
        CatalogEntry hit = PackageRules.matchCatalog(entries, "fireos", "AFTKRT", "karat", "RS8160.1234N");
        check(hit != null && "fireos-amazon-aftkrt-rs8160".equals(hit.id), "exact build match preferred");
        CatalogEntry fallback = PackageRules.matchCatalog(entries, "fireos", "UNKNOWN", "karat", "");
        check(fallback != null && "fireos-amazon-aftkrt".equals(fallback.id), "codename fallback works");
    }

    private static void testPrivacyScrubbingAndYaml() {
        String fakePriv = "192" + ".168.1.42";
        String fakeMac = "aa" + ":bb:cc:dd:ee:ff";
        String scrubbed = PackageRules.scrubIdentifiers(
                "ip=" + fakePriv + " mac=" + fakeMac + " local=127.0.0.1 zero=0.0.0.0");
        check(!scrubbed.contains(fakePriv), "private ip scrubbed");
        check(!scrubbed.contains(fakeMac), "mac scrubbed");
        check(scrubbed.contains("127.0.0.1") && scrubbed.contains("0.0.0.0"), "loopback/zero preserved");

        DeviceInfo info = new DeviceInfo();
        info.manufacturer = "Amazon";
        info.model = "AFTKRT";
        info.device = "karat";
        info.platform = "fireos";
        info.sdk = 30;
        info.buildId = "RS8185 " + fakePriv;
        String yaml = PackageRules.buildDeviceReportYaml(info, 40, 2, 0);
        check(!yaml.contains(fakePriv), "yaml scrubbed");
        check(yaml.contains("platform: fireos"), "yaml has platform");
    }

    private static Set<String> setOf(String... items) {
        return new LinkedHashSet<String>(Arrays.asList(items));
    }

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError(msg);
        }
    }
}
