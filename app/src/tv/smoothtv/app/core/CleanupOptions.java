package tv.smoothtv.app.core;

import java.util.LinkedHashSet;
import java.util.Set;

/** User-chosen SmoothTV cleanup options, defaulting to the repo's safe defaults. */
public final class CleanupOptions {
    public boolean prime = true;
    public boolean alexa = true;
    public boolean installLauncher = true;
    public boolean installDnsFilter = true;
    public boolean installSmartTube = false;
    public boolean disableStockYouTube = true;
    public boolean systemDns = false;
    public boolean filterAutostart = true;
    public String dnsUpstream = "";
    public final Set<String> keepPackages = new LinkedHashSet<String>();
    public final Set<String> removePackages = new LinkedHashSet<String>();
    public final Set<String> customDisablePackages = new LinkedHashSet<String>();

    public CleanupOptions copy() {
        CleanupOptions c = new CleanupOptions();
        c.prime = prime;
        c.alexa = alexa;
        c.installLauncher = installLauncher;
        c.installDnsFilter = installDnsFilter;
        c.installSmartTube = installSmartTube;
        c.disableStockYouTube = disableStockYouTube;
        c.systemDns = systemDns;
        c.filterAutostart = filterAutostart;
        c.dnsUpstream = dnsUpstream;
        c.keepPackages.addAll(keepPackages);
        c.removePackages.addAll(removePackages);
        c.customDisablePackages.addAll(customDisablePackages);
        return c;
    }
}
