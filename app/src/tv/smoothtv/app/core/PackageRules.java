package tv.smoothtv.app.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Pure-Java rule engine mirroring scripts/lib.sh, scripts/discover.sh, and scripts/dnsfilter.sh.
 * Kept free of Android framework dependencies so host unit tests exercise every rule directly.
 */
public final class PackageRules {
    public static final String SELF_PACKAGE = "tv.smoothtv.app";
    public static final String LAUNCHER_PACKAGE = "tv.dumbtv.home";
    public static final String DNSFILTER_PACKAGE = "dnsfilter.android";
    public static final String SMARTTUBE_PACKAGE = "org.smarttube.stable";
    public static final String FIRETV_YOUTUBE_PACKAGE = "com.amazon.firetv.youtube";
    public static final String DEVELOPER_DATASERVICE = "com.amazon.tv.developer.dataservice";

    public static final int MIN_FEED_ENTRIES = 50;

    private static final Pattern DOMAIN_PATTERN = Pattern.compile(
            "^(\\*\\.)?([A-Za-z0-9_]([A-Za-z0-9_-]*[A-Za-z0-9])?\\.)+[A-Za-z][A-Za-z0-9-]*$");

    private static final Pattern CANDIDATE_PATTERN = Pattern.compile(
            "(^|\\.)(ads?|adservice|advert|advertising|analytics|metrics?|telemetry|"
                    + "tracking|tracker|crash|logger|logging|promo|weblab|experiment|"
                    + "abtest|attribution|referrer|recommendations?|suggestions?)(\\.|$)",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern ESSENTIAL_PATTERN = Pattern.compile(
            "^(android|com\\.android\\.(systemui|settings|packageinstaller|permissioncontroller|"
                    + "shell|providers\\..*)|com\\.google\\.android\\.(gms|gsf|vending)|"
                    + "com\\.amazon\\.(tv\\.launcher|tv\\.settings.*|tv\\.inputpreference\\.service|"
                    + "tv\\.routing|tv\\.devicecontrol.*|tv\\.keypolicymanager|firehomestarter|"
                    + "fireinputdevices|autopairservice|device\\.bluetoothpa|device\\.blepa|"
                    + "whisperjoin\\..*|tv\\.oobe|tv\\.ooberesource|webview\\.chromium|venezia))$");

    private static final Pattern IPV4_PATTERN =
            Pattern.compile("\\b(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\b");
    private static final Pattern MAC_PATTERN =
            Pattern.compile("\\b([0-9a-fA-F]{2}:){5}[0-9a-fA-F]{2}\\b");

    private static final Set<String> HARD_NEVER_DISABLE = Collections.unmodifiableSet(
            new LinkedHashSet<String>(Arrays.asList(
                    SELF_PACKAGE,
                    LAUNCHER_PACKAGE,
                    DNSFILTER_PACKAGE,
                    "com.amazon.vizzini",
                    "com.amazon.tv.launcher",
                    "com.amazon.firehomestarter",
                    "com.amazon.tv.settings.v2",
                    "com.amazon.tv.settings.core",
                    "com.amazon.tv.inputpreference.service",
                    "com.amazon.tv.routing",
                    "com.amazon.fireinputdevices",
                    "com.amazon.autopairservice",
                    "com.google.android.apps.tv.launcherx",
                    "com.google.android.tungsten.setupwraith")));

    public static final class SettingEntry {
        public final String namespace;
        public final String key;
        public final String value;

        public SettingEntry(String namespace, String key, String value) {
            this.namespace = namespace;
            this.key = key;
            this.value = value;
        }
    }

    private PackageRules() {}

    public static Set<String> hardNeverDisable() {
        return HARD_NEVER_DISABLE;
    }

    public static boolean isNeverDisable(String pkg, Set<String> platformNeverDisable) {
        return HARD_NEVER_DISABLE.contains(pkg)
                || (platformNeverDisable != null && platformNeverDisable.contains(pkg));
    }

    /** Parses whitespace/comment package or domain lists, taking the first token per line. */
    public static Set<String> parseList(String text) {
        Set<String> out = new LinkedHashSet<String>();
        if (text == null) {
            return out;
        }
        String[] lines = text.replace("\r", "").split("\n");
        for (String raw : lines) {
            int hash = raw.indexOf('#');
            String line = (hash >= 0 ? raw.substring(0, hash) : raw).trim();
            if (line.isEmpty()) {
                continue;
            }
            int sp = indexOfWhitespace(line);
            out.add(sp >= 0 ? line.substring(0, sp) : line);
        }
        return out;
    }

    /** Parses `namespace key value` settings files, ignoring comments and blank lines. */
    public static List<SettingEntry> parseSettings(String text) {
        List<SettingEntry> out = new ArrayList<SettingEntry>();
        if (text == null) {
            return out;
        }
        String[] lines = text.replace("\r", "").split("\n");
        for (String raw : lines) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            String[] parts = line.split("\\s+", 3);
            if (parts.length == 3) {
                out.add(new SettingEntry(parts[0], parts[1], parts[2]));
            }
        }
        return out;
    }

    /** Parses KEY=VALUE env manifests such as launcher/version.env. */
    public static Map<String, String> parseEnv(String text) {
        Map<String, String> map = new LinkedHashMap<String, String>();
        if (text == null) {
            return map;
        }
        for (String raw : text.replace("\r", "").split("\n")) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            int eq = line.indexOf('=');
            if (eq > 0) {
                map.put(line.substring(0, eq).trim(), line.substring(eq + 1).trim());
            }
        }
        return map;
    }

    /**
     * Builds the ordered package disable list for the TV, enforcing never-disable guardrails,
     * Alexa opt-in, keep list overrides, and the Fire OS launcher=0 developer.dataservice quirk.
     */
    public static List<String> buildCleanupList(
            String platform,
            Set<String> basePackages,
            Set<String> alexaPackages,
            Set<String> platformNeverDisable,
            CleanupOptions options) {
        Set<String> merged = new LinkedHashSet<String>();
        if (basePackages != null) {
            merged.addAll(basePackages);
        }
        if ("fireos".equals(platform) && !options.alexa && alexaPackages != null) {
            merged.addAll(alexaPackages);
        }
        merged.addAll(options.customDisablePackages);

        List<String> result = new ArrayList<String>();
        for (String pkg : merged) {
            if (pkg == null || pkg.isEmpty()) {
                continue;
            }
            if (!options.installLauncher && DEVELOPER_DATASERVICE.equals(pkg)) {
                continue;
            }
            if (options.keepPackages.contains(pkg)) {
                continue;
            }
            if (isNeverDisable(pkg, platformNeverDisable)) {
                continue;
            }
            result.add(pkg);
        }
        return result;
    }

    /** Returns null when the downloaded tracker feed is valid, or an error description. */
    public static String validateFeed(String rawFeed, int minEntries) {
        if (rawFeed == null || rawFeed.trim().isEmpty()) {
            return "the tracker list is empty";
        }
        int count = 0;
        for (String raw : rawFeed.replace("\r", "").split("\n")) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            if (!DOMAIN_PATTERN.matcher(line).matches()) {
                String sample = line.length() > 60 ? line.substring(0, 60) : line;
                return "the tracker list has a line that is not a domain: " + sample;
            }
            count++;
        }
        if (count < minEntries) {
            return "the tracker list has only " + count + " entries";
        }
        return null;
    }

    /** Composes the final blocklist respecting Prime Video and Alexa toggles. */
    public static List<String> composeBlocklist(
            String hageziRaw,
            Set<String> extraHosts,
            Set<String> alexaHosts,
            boolean prime,
            boolean alexa) {
        Set<String> combined = new LinkedHashSet<String>();
        if (hageziRaw != null) {
            for (String raw : hageziRaw.replace("\r", "").split("\n")) {
                String line = raw.trim();
                if (!line.isEmpty() && !line.startsWith("#")) {
                    combined.add(line);
                }
            }
        }
        if (extraHosts != null) {
            combined.addAll(extraHosts);
        }
        if (!alexa && alexaHosts != null) {
            combined.addAll(alexaHosts);
        }
        List<String> out = new ArrayList<String>();
        for (String host : combined) {
            String lower = host.toLowerCase(Locale.US);
            if (prime && (lower.contains("aiv-delivery")
                    || lower.contains("aiv-cdn")
                    || "device-messaging-na.amazon.com".equals(lower))) {
                continue;
            }
            out.add(host);
        }
        return out;
    }

    public static List<String> expectedBlockedHosts(
            Set<String> verifyBlocked, boolean prime, boolean alexa) {
        Set<String> out = new LinkedHashSet<String>();
        if (verifyBlocked != null) {
            out.addAll(verifyBlocked);
        }
        if (!alexa) {
            out.add("api.amazonalexa.com");
        }
        if (!prime) {
            out.add("device-messaging-na.amazon.com");
        }
        return new ArrayList<String>(out);
    }

    /** Formats custom upstream resolver IPs for personalDNSfilter's fallbackDNS directive. */
    public static String formatUpstreamDns(String rawUpstream) {
        if (rawUpstream == null || rawUpstream.trim().isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (String token : rawUpstream.trim().split("[,;\\s]+")) {
            String ip = token.trim();
            if (ip.isEmpty()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append("; ");
            }
            sb.append("[").append(ip).append("]::53::UDP");
        }
        return sb.toString();
    }

    /** Patches personalDNSfilter's template dnsfilter.conf identically to scripts/dnsfilter.sh. */
    public static String patchDnsFilterConfig(
            String template,
            String routes,
            String gateway,
            String dnsUpstream,
            boolean systemDns,
            int sdk,
            boolean filterAutostart) {
        String upstreamFormatted = formatUpstreamDns(dnsUpstream);
        String fallback = upstreamFormatted.isEmpty()
                ? "#router; [" + gateway + "]::53::UDP"
                : upstreamFormatted;
        boolean useSystemDns = systemDns && sdk < 28;
        boolean disableAutostart = !filterAutostart && sdk >= 28;

        String[] lines = template.replace("\r", "").split("\n", -1);
        StringBuilder out = new StringBuilder();
        boolean sawAutoUpdate = false;
        boolean sawPrevAutoUpdate = false;
        boolean sawDetectDns = false;
        boolean sawRouteUnderlying = false;
        boolean sawWhitelist = false;
        boolean sawRouteIps = false;
        boolean sawFallback = false;
        boolean sawAutostart = false;

        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (line.startsWith("filterAutoUpdateURL = ")) {
                line = "#" + line;
                sawAutoUpdate = true;
            } else if (line.startsWith("#filterAutoUpdateURL = ")) {
                sawAutoUpdate = true;
            } else if (line.startsWith("previousAutoUpdateURL = ")) {
                line = "previousAutoUpdateURL = ";
                sawPrevAutoUpdate = true;
            } else if (line.startsWith("detectDNS = ")) {
                line = "detectDNS = false";
                sawDetectDns = true;
            } else if (line.startsWith("fallbackDNS = ")) {
                line = "fallbackDNS = " + fallback;
                sawFallback = true;
            } else if (line.startsWith("routeIPs =")) {
                line = "routeIPs = " + routes;
                sawRouteIps = true;
            } else if (line.startsWith("routeUnderlyingDNS = ")) {
                line = "routeUnderlyingDNS = true";
                sawRouteUnderlying = true;
            } else if (line.startsWith("showInitialInfoPopUp = ")) {
                line = "showInitialInfoPopUp = false";
            } else if (line.startsWith("reloadIntervalDays = ")) {
                line = "reloadIntervalDays = 3650";
            } else if (line.startsWith("filterHostsFile = ")) {
                line = "filterHostsFile = FILTERHOSTS.TXT";
            } else if (line.startsWith("androidAppWhiteList = ")) {
                line = "androidAppWhiteList = " + (useSystemDns ? "android" : "<none>");
                sawWhitelist = true;
            } else if (line.startsWith("AUTOSTART = ")) {
                if (disableAutostart) {
                    line = "AUTOSTART = false";
                }
                sawAutostart = true;
            }
            if (i > 0) {
                out.append('\n');
            }
            out.append(line);
        }

        if (!sawAutoUpdate || !sawPrevAutoUpdate || !sawDetectDns || !sawRouteUnderlying
                || !sawWhitelist || !sawRouteIps || !sawFallback
                || (disableAutostart && !sawAutostart)) {
            throw new IllegalArgumentException(
                    "personalDNSfilter config template changed upstream; missing required directive");
        }
        return out.toString();
    }

    /** Heuristic candidate discovery matching scripts/discover.sh (suggestions only). */
    public static Set<String> discoverCandidates(
            Set<String> allPackages, Set<String> platformNeverDisable) {
        Set<String> candidates = new LinkedHashSet<String>();
        if (allPackages == null) {
            return candidates;
        }
        for (String pkg : allPackages) {
            if (ESSENTIAL_PATTERN.matcher(pkg).matches()) {
                continue;
            }
            if (isNeverDisable(pkg, platformNeverDisable)) {
                continue;
            }
            if (CANDIDATE_PATTERN.matcher(pkg).find()) {
                candidates.add(pkg);
            }
        }
        return candidates;
    }

    /** Parses the TSV catalog bundled at build time from catalog/devices/*.yaml. */
    public static List<CatalogEntry> parseCatalogTsv(String tsv) {
        List<CatalogEntry> entries = new ArrayList<CatalogEntry>();
        if (tsv == null) {
            return entries;
        }
        for (String raw : tsv.replace("\r", "").split("\n")) {
            if (raw.isEmpty() || raw.startsWith("#")) {
                continue;
            }
            String[] cols = raw.split("\t", -1);
            if (cols.length >= 8) {
                entries.add(new CatalogEntry(
                        cols[0], cols[1], cols[2], cols[3], cols[4], cols[5], cols[6], cols[7]));
            }
        }
        return entries;
    }

    /** Matches a probed TV against the bundled device catalog. */
    public static CatalogEntry matchCatalog(
            List<CatalogEntry> entries,
            String platform,
            String model,
            String device,
            String buildId) {
        if (entries == null || model == null || model.trim().isEmpty()) {
            return null;
        }
        String m = model.trim().toUpperCase(Locale.US);
        String d = device == null ? "" : device.trim().toLowerCase(Locale.US);
        String b = buildId == null ? "" : buildId.trim().toUpperCase(Locale.US);

        CatalogEntry modelMatch = null;
        CatalogEntry deviceMatch = null;
        for (CatalogEntry e : entries) {
            if (!platform.isEmpty() && !platform.equals(e.platform)) {
                continue;
            }
            String modelsUpper = e.models.toUpperCase(Locale.US);
            String testedUpper = e.testedOn.toUpperCase(Locale.US);
            if (modelsUpper.contains(m)) {
                if (!b.isEmpty() && testedUpper.contains(b)) {
                    return e;
                }
                if (modelMatch == null) {
                    modelMatch = e;
                }
            }
            if (!d.isEmpty() && e.models.toLowerCase(Locale.US).contains(d) && deviceMatch == null) {
                deviceMatch = e;
            }
        }
        return modelMatch != null ? modelMatch : deviceMatch;
    }

    /** Strips private/local IPv4 addresses (except 0.0.0.0 / 127.0.0.1) and MAC addresses. */
    public static String scrubIdentifiers(String input) {
        if (input == null) {
            return "";
        }
        String s = MAC_PATTERN.matcher(input).replaceAll("[mac-redacted]");
        java.util.regex.Matcher m = IPV4_PATTERN.matcher(s);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String ip = m.group(0);
            if ("0.0.0.0".equals(ip) || "127.0.0.1".equals(ip)) {
                m.appendReplacement(sb, ip);
            } else {
                m.appendReplacement(sb, "[ip-redacted]");
            }
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /** Generates a privacy-scrubbed YAML device report draft ready for catalog/devices/. */
    public static String buildDeviceReportYaml(
            DeviceInfo info, int disabledCount, int protectedCount, int suspectCount) {
        String safeBrand = safeSlug(info.manufacturer.isEmpty() ? "unknown" : info.manufacturer);
        String safeModel = safeSlug(info.model.isEmpty() ? "device" : info.model);
        String id = info.platform + "-" + safeBrand + "-" + safeModel;
        StringBuilder sb = new StringBuilder();
        sb.append("id: ").append(id).append('\n');
        sb.append("title: \"").append(yamlEscape(info.manufacturer + " " + info.model)).append("\"\n");
        sb.append("contributors:\n  - smoothtv-on-tv\n");
        sb.append("platform: ").append(info.platform).append('\n');
        sb.append("status: partial\n");
        sb.append("tested_on: \"").append(yamlEscape(info.buildId)).append("\"\n");
        sb.append("models:\n  - \"").append(yamlEscape(info.model))
                .append(info.device.isEmpty() ? "" : " (codename " + yamlEscape(info.device) + ")")
                .append("\"\n");
        sb.append("adb:\n  port: ").append(info.port).append("\n  transport: loopback\n");
        sb.append("developer_mode: \"").append(yamlEscape(
                info.developerMenu.isEmpty()
                        ? "Settings > About > click build/device 7 times > Developer Options > ADB debugging"
                        : info.developerMenu)).append("\"\n");
        sb.append("ip_location: \"").append(yamlEscape(
                info.ipLocation.isEmpty() ? "Settings > Network" : info.ipLocation)).append("\"\n");
        sb.append("data:\n");
        if ("fireos".equals(info.platform)) {
            String dir = info.sdk < 28 ? "data/fireos6" : "data/fireos";
            sb.append("  packages: ").append(dir).append("/packages.txt\n");
            sb.append("  protected: ").append(dir).append("/protected.txt\n");
            sb.append("  never_disable: ").append(dir).append("/never-disable.txt\n");
        } else {
            sb.append("  packages: data/androidtv/packages.txt\n");
            sb.append("  never_disable: data/androidtv/never-disable.txt\n");
        }
        sb.append("notes: \"Generated on-TV by SmoothTV. disabled=")
                .append(disabledCount)
                .append(", protected=").append(protectedCount)
                .append(", suspect=").append(suspectCount)
                .append(", dns_vpn=").append(info.vpnActive)
                .append(", launcher=").append(info.launcherActive)
                .append("\"\n");
        return scrubIdentifiers(sb.toString());
    }

    private static String safeSlug(String raw) {
        String s = raw.toLowerCase(Locale.US).replaceAll("[^a-z0-9]+", "-");
        s = s.replaceAll("^-+|-+$", "");
        return s.isEmpty() ? "device" : s;
    }

    private static String yamlEscape(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ").trim();
    }

    private static int indexOfWhitespace(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (Character.isWhitespace(s.charAt(i))) {
                return i;
            }
        }
        return -1;
    }
}
