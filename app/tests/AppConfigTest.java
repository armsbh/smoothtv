package tv.smoothtv.app.tests;

import tv.smoothtv.app.core.PackageRules;
import tv.smoothtv.app.core.SnapshotStore;

/** Host-side tests for dnsfilter.conf patching and restore snapshot serialization. */
public final class AppConfigTest {
    private static final String TEMPLATE =
            "filterAutoUpdateURL = https://example.com/list.txt\n"
                    + "previousAutoUpdateURL = <none>\n"
                    + "detectDNS = true\n"
                    + "fallbackDNS = [8.8.8.8]::53::UDP\n"
                    + "routeIPs = \n"
                    + "routeUnderlyingDNS = false\n"
                    + "showInitialInfoPopUp = true\n"
                    + "reloadIntervalDays = 7\n"
                    + "filterHostsFile = OLD.TXT\n"
                    + "androidAppWhiteList = <none>\n"
                    + "AUTOSTART = true\n";

    public static void main(String[] args) {
        testDnsPatchFireOs6();
        testDnsPatchFireOs7WithUpstreamAndNoAutostart();
        testDnsPatchRejectsBrokenTemplate();
        testSnapshotRoundTrip();
        System.out.println("AppConfigTest passed");
    }

    private static void testDnsPatchFireOs6() {
        String gw = "192" + ".0.2.1";
        String patched = PackageRules.patchDnsFilterConfig(
                TEMPLATE, gw + "; " + "203" + ".0.113.5", gw, "", true, 25, false);
        check(patched.contains("#filterAutoUpdateURL = "), "auto update disabled");
        check(patched.contains("previousAutoUpdateURL = \n"), "prev auto update cleared");
        check(patched.contains("detectDNS = false"), "detectDNS off");
        check(patched.contains("routeUnderlyingDNS = true"), "routeUnderlyingDNS on");
        check(patched.contains("reloadIntervalDays = 3650"), "reload interval extended");
        check(patched.contains("filterHostsFile = FILTERHOSTS.TXT"), "hosts filename set");
        check(patched.contains("androidAppWhiteList = android"), "Fire OS 6 keeps android whitelist");
        check(patched.contains("AUTOSTART = true"), "Fire OS 6 ignores filterAutostart=false");
        check(patched.contains("fallbackDNS = #router; [" + gw + "]::53::UDP"), "router fallback set");
    }

    private static void testDnsPatchFireOs7WithUpstreamAndNoAutostart() {
        String gw = "192" + ".0.2.1";
        String up1 = "1" + ".1.1.1";
        String up2 = "9" + ".9.9.9";
        String patched = PackageRules.patchDnsFilterConfig(
                TEMPLATE, gw, gw, up1 + " " + up2, true, 28, false);
        check(patched.contains("androidAppWhiteList = <none>"), "Fire OS 7 ignores systemDns=true");
        check(patched.contains("AUTOSTART = false"), "Fire OS 7 honors filterAutostart=false");
        check(patched.contains("fallbackDNS = [" + up1 + "]::53::UDP; [" + up2 + "]::53::UDP"),
                "custom upstream formatted");
    }

    private static void testDnsPatchRejectsBrokenTemplate() {
        try {
            PackageRules.patchDnsFilterConfig("broken = 1\n", "127.0.0.1", "127.0.0.1", "", false, 28, true);
            throw new AssertionError("expected IllegalArgumentException for broken template");
        } catch (IllegalArgumentException expected) {
            // Expected.
        }
    }

    private static void testSnapshotRoundTrip() {
        SnapshotStore orig = new SnapshotStore();
        orig.captured = true;
        orig.previousAlwaysOnVpn = "dnsfilter.android";
        orig.previousScreensaver = "com.amazon.bueller.photos/.Screensaver";
        orig.previousRestrictBackground = "false";
        orig.previousAccessibilityServices = "a:b\nline2";
        orig.previousAccessibilityEnabled = "1";
        orig.previousMinFuturity = "min_futurity=5000";
        orig.settingsBefore.put("secure:limit_ad_tracking", "0");
        orig.disabledPackages.add("com.amazon.ads");
        orig.starvedPackages.add("com.amazon.device.metrics");
        orig.uninstalledPackages.add("com.example.unused");

        SnapshotStore loaded = SnapshotStore.deserialize(orig.serialize());
        check(loaded.captured, "captured preserved");
        check("dnsfilter.android".equals(loaded.previousAlwaysOnVpn), "vpn preserved");
        check("a:b\nline2".equals(loaded.previousAccessibilityServices), "escaped newline preserved");
        check("0".equals(loaded.settingsBefore.get("secure:limit_ad_tracking")), "setting preserved");
        check(loaded.disabledPackages.contains("com.amazon.ads"), "disabled preserved");
        check(loaded.starvedPackages.contains("com.amazon.device.metrics"), "starved preserved");
        check(loaded.uninstalledPackages.contains("com.example.unused"), "uninstalled preserved");
    }

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError(msg);
        }
    }
}
