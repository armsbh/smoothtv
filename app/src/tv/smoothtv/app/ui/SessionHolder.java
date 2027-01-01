package tv.smoothtv.app.ui;

import tv.smoothtv.app.adb.AdbClient;
import tv.smoothtv.app.core.CleanupOptions;
import tv.smoothtv.app.core.DeviceInfo;
import tv.smoothtv.app.core.SmoothTvEngine;

/** Holds the active loopback/LAN ADB session across SmoothTV activities. */
public final class SessionHolder {
    public static SmoothTvEngine engine;
    public static AdbClient adb;
    public static DeviceInfo device;
    public static CleanupOptions options = new CleanupOptions();

    private SessionHolder() {}

    public static synchronized boolean isConnected() {
        return adb != null && adb.isOpen() && device != null;
    }

    public static synchronized void closeAdb() {
        if (adb != null) {
            adb.close();
            adb = null;
        }
    }
}
