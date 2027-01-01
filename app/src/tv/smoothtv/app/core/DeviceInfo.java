package tv.smoothtv.app.core;

import java.util.ArrayList;
import java.util.List;

/** Probed identity and live state of a target TV. */
public final class DeviceInfo {
    public String host = "127.0.0.1";
    public int port = 5555;
    public String manufacturer = "";
    public String model = "";
    public String device = "";
    public String buildId = "";
    public String androidRelease = "";
    public int sdk;
    public String platform = "unknown";
    public String gateway = "";
    public List<String> extraDnsRoutes = new ArrayList<String>();
    public String banner = "";
    public String privateDnsMode = "";

    public String matchedCatalogId = "";
    public String matchedCatalogTitle = "";
    public String matchedCatalogStatus = "";
    public String developerMenu = "";
    public String ipLocation = "";

    public int totalPackages;
    public int disabledCount;
    public boolean dnsFilterInstalled;
    public int dnsFilterVersionCode;
    public boolean vpnActive;
    public String alwaysOnVpn = "";
    public boolean launcherInstalled;
    public boolean launcherActive;
    public boolean smartTubeInstalled;
    public String frontActivity = "";

    public String platformLabel() {
        if ("fireos".equals(platform)) {
            if (sdk >= 30) return "Fire OS 8 (Android " + androidRelease + ")";
            if (sdk >= 28) return "Fire OS 7 (Android " + androidRelease + ")";
            if (sdk >= 25) return "Fire OS 6 (Android " + androidRelease + ")";
            return "Fire OS (SDK " + sdk + ")";
        }
        if ("fireos5".equals(platform)) {
            return "Fire OS 5 (unsupported)";
        }
        if ("androidtv".equals(platform)) {
            return "Android TV / Google TV (Android " + androidRelease + ")";
        }
        return "Unknown (SDK " + sdk + ")";
    }

    public boolean isSupported() {
        return "fireos".equals(platform) || "androidtv".equals(platform);
    }

    public boolean isFireOs6() {
        return "fireos".equals(platform) && sdk < 28;
    }

    public boolean isAndroid11Plus() {
        return sdk >= 30;
    }

    public String allDnsRoutes() {
        StringBuilder sb = new StringBuilder(gateway == null ? "" : gateway);
        for (String ip : extraDnsRoutes) {
            if (sb.length() > 0) {
                sb.append("; ");
            }
            sb.append(ip);
        }
        return sb.toString();
    }
}
