package tv.smoothtv.app.core;

/** Metadata for one device profile bundled from catalog/devices/*.yaml. */
public final class CatalogEntry {
    public final String id;
    public final String platform;
    public final String title;
    public final String status;
    public final String models;
    public final String testedOn;
    public final String developerMode;
    public final String ipLocation;

    public CatalogEntry(
            String id,
            String platform,
            String title,
            String status,
            String models,
            String testedOn,
            String developerMode,
            String ipLocation) {
        this.id = id;
        this.platform = platform;
        this.title = title;
        this.status = status;
        this.models = models;
        this.testedOn = testedOn;
        this.developerMode = developerMode;
        this.ipLocation = ipLocation;
    }
}
