package tv.smoothtv.app.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import tv.smoothtv.app.adb.AdbClient;
import tv.smoothtv.app.core.CleanupOptions;
import tv.smoothtv.app.core.DeviceInfo;
import tv.smoothtv.app.core.SmoothTvEngine;

/**
 * TV-remote-first control center for SmoothTV: connects over loopback ADB (127.0.0.1:5555)
 * or a LAN TV IP, probes hardware against the bundled device catalog, runs reversible cleanup,
 * installs the embedded dumbtv home launcher + verified DNS filter, and restores cleanly.
 */
public final class MainActivity extends Activity {
    private static final String PREFS = "smoothtv_prefs";

    private ExecutorService executor;
    private SmoothTvEngine engine;
    private SharedPreferences prefs;

    private String targetHost = "127.0.0.1";
    private int targetPort = 5555;
    private boolean busy;

    private TextView targetChip;
    private TextView connBadge;
    private TextView deviceTitle;
    private TextView deviceMeta;
    private TextView catalogMeta;
    private TextView statusBanner;
    private TextView consoleText;
    private ScrollView consoleScroll;

    private TextView btnConnect;
    private TextView btnApply;
    private TextView btnBuilder;
    private TextView btnVerify;
    private TextView btnRestore;

    private TextView optPrime;
    private TextView optAlexa;
    private TextView optLauncher;
    private TextView optDns;
    private TextView optSmartTube;

    private final StringBuilder logBuffer = new StringBuilder();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        executor = Executors.newSingleThreadExecutor();
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        engine = new SmoothTvEngine(this);
        SessionHolder.engine = engine;
        loadPrefs();
        setContentView(buildLayout());
        refreshUi();
        appendLog("SmoothTV On-TV Builder ready.");
        appendLog("Default target: This TV (" + targetHost + ":" + targetPort + ").");
        appendLog("Turn on Developer Options -> ADB debugging, then press Connect & Scan TV.");
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (executor != null) {
            executor.shutdownNow();
        }
    }

    private void loadPrefs() {
        targetHost = prefs.getString("host", "127.0.0.1");
        targetPort = prefs.getInt("port", 5555);
        CleanupOptions o = SessionHolder.options;
        o.prime = prefs.getBoolean("prime", true);
        o.alexa = prefs.getBoolean("alexa", true);
        o.installLauncher = prefs.getBoolean("launcher", true);
        o.installDnsFilter = prefs.getBoolean("dns", true);
        o.installSmartTube = prefs.getBoolean("smarttube", false);
    }

    private void savePrefs() {
        CleanupOptions o = SessionHolder.options;
        prefs.edit()
                .putString("host", targetHost)
                .putInt("port", targetPort)
                .putBoolean("prime", o.prime)
                .putBoolean("alexa", o.alexa)
                .putBoolean("launcher", o.installLauncher)
                .putBoolean("dns", o.installDnsFilter)
                .putBoolean("smarttube", o.installSmartTube)
                .apply();
    }

    private View buildLayout() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(UiKit.BG);
        int padH = UiKit.dp(this, 28);
        int padV = UiKit.dp(this, 20);
        root.setPadding(padH, padV, padH, padV);

        // Header bar.
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout titleWrap = new LinearLayout(this);
        titleWrap.setOrientation(LinearLayout.VERTICAL);
        titleWrap.addView(UiKit.text(this, "SmoothTV", 26, UiKit.TEXT, UiKit.LIGHT));
        titleWrap.addView(UiKit.text(
                this, "On-TV Debloat · DNS Filter · Embedded Home Launcher", 12, UiKit.MUTED, UiKit.MEDIUM));
        header.addView(titleWrap, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        targetChip = UiKit.chip(this, targetLabel(), UiKit.ACCENT, UiKit.IDLE);
        targetChip.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                promptTargetDialog();
            }
        });
        LinearLayout.LayoutParams targetLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        targetLp.rightMargin = UiKit.dp(this, 10);
        header.addView(targetChip, targetLp);

        connBadge = UiKit.text(this, "DISCONNECTED", 11, UiKit.MUTED, UiKit.MEDIUM);
        connBadge.setBackground(UiKit.round(UiKit.IDLE, UiKit.dp(this, 12)));
        connBadge.setPadding(UiKit.dp(this, 12), UiKit.dp(this, 6), UiKit.dp(this, 12), UiKit.dp(this, 6));
        header.addView(connBadge);

        root.addView(header, UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, UiKit.dp(this, 14)));

        // Two-column TV body.
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.HORIZONTAL);

        // Left column (scrollable for 720p TVs).
        ScrollView leftScroll = new ScrollView(this);
        leftScroll.setFillViewport(true);
        leftScroll.setFocusable(false);
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);

        LinearLayout deviceCard = UiKit.cardBox(this);
        deviceTitle = UiKit.text(this, "No TV connected yet", 16, UiKit.TEXT, UiKit.MEDIUM);
        deviceMeta = UiKit.text(this, "Press Connect & Scan TV to probe this device over ADB.", 12, UiKit.MUTED, UiKit.LIGHT);
        catalogMeta = UiKit.text(this, "Bundled catalog: Fire OS 6–8 & Android TV 9–14", 11, UiKit.FAINT, UiKit.MEDIUM);
        deviceCard.addView(deviceTitle, UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, UiKit.dp(this, 4)));
        deviceCard.addView(deviceMeta, UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, UiKit.dp(this, 4)));
        deviceCard.addView(catalogMeta);
        left.addView(deviceCard, UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, UiKit.dp(this, 10)));

        int gap = UiKit.dp(this, 6);
        btnConnect = UiKit.button(this, "1.  Connect & Scan TV", UiKit.ACCENT, UiKit.IDLE);
        btnConnect.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                actionConnectAndScan();
            }
        });
        left.addView(btnConnect, UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, gap));

        btnApply = UiKit.button(this, "2.  Build & Apply Cleanup", UiKit.ACCENT_OK, UiKit.IDLE);
        btnApply.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmAndApply();
            }
        });
        left.addView(btnApply, UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, gap));

        btnBuilder = UiKit.button(this, "3.  Package Builder (Inspect / Customize)", UiKit.ACCENT, UiKit.IDLE);
        btnBuilder.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openPackageBuilder();
            }
        });
        left.addView(btnBuilder, UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, gap));

        btnVerify = UiKit.button(this, "4.  Verify TV Status", UiKit.ACCENT, UiKit.IDLE);
        btnVerify.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                actionVerify();
            }
        });
        left.addView(btnVerify, UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, gap));

        btnRestore = UiKit.button(this, "Undo / Restore Everything", UiKit.ACCENT_DANGER, UiKit.IDLE);
        btnRestore.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmAndRestore();
            }
        });
        left.addView(btnRestore, UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, UiKit.dp(this, 10)));

        // Options card.
        LinearLayout optCard = UiKit.cardBox(this);
        optCard.addView(UiKit.text(this, "CLEANUP OPTIONS (OK TO TOGGLE)", 11, UiKit.FAINT, UiKit.MEDIUM),
                UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, UiKit.dp(this, 8)));

        optPrime = makeToggleRow(optCard, new Runnable() {
            @Override
            public void run() {
                SessionHolder.options.prime = !SessionHolder.options.prime;
                savePrefs();
                refreshToggles();
            }
        });
        optAlexa = makeToggleRow(optCard, new Runnable() {
            @Override
            public void run() {
                SessionHolder.options.alexa = !SessionHolder.options.alexa;
                savePrefs();
                refreshToggles();
            }
        });
        optLauncher = makeToggleRow(optCard, new Runnable() {
            @Override
            public void run() {
                SessionHolder.options.installLauncher = !SessionHolder.options.installLauncher;
                savePrefs();
                refreshToggles();
            }
        });
        optDns = makeToggleRow(optCard, new Runnable() {
            @Override
            public void run() {
                SessionHolder.options.installDnsFilter = !SessionHolder.options.installDnsFilter;
                savePrefs();
                refreshToggles();
            }
        });
        optSmartTube = makeToggleRow(optCard, new Runnable() {
            @Override
            public void run() {
                SessionHolder.options.installSmartTube = !SessionHolder.options.installSmartTube;
                savePrefs();
                refreshToggles();
            }
        });

        left.addView(optCard);
        leftScroll.addView(left);

        LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 0.48f);
        leftLp.rightMargin = UiKit.dp(this, 14);
        body.addView(leftScroll, leftLp);

        // Right column: status + live console.
        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);

        statusBanner = UiKit.text(this, "Ready — no changes made yet", 14, UiKit.TEXT, UiKit.MEDIUM);
        statusBanner.setBackground(UiKit.card(this, UiKit.CARD, UiKit.CARD_BORDER, 10));
        statusBanner.setPadding(UiKit.dp(this, 14), UiKit.dp(this, 12), UiKit.dp(this, 14), UiKit.dp(this, 12));
        right.addView(statusBanner, UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, UiKit.dp(this, 10)));

        LinearLayout consoleCard = UiKit.cardBox(this);
        consoleCard.setBackground(UiKit.card(this, UiKit.CONSOLE_BG, UiKit.CARD_BORDER, 10));
        consoleCard.addView(UiKit.text(this, "LIVE LOG", 11, UiKit.FAINT, UiKit.MEDIUM),
                UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, UiKit.dp(this, 6)));

        consoleScroll = new ScrollView(this);
        consoleScroll.setFocusable(false);
        consoleText = UiKit.text(this, "", 11, UiKit.MUTED, UiKit.MONO);
        consoleText.setLineSpacing(UiKit.dp(this, 2), 1.0f);
        consoleScroll.addView(consoleText);
        consoleCard.addView(consoleScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        right.addView(consoleCard, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        body.addView(right, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 0.52f));

        root.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        btnConnect.post(new Runnable() {
            @Override
            public void run() {
                btnConnect.requestFocus();
            }
        });
        return root;
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (btnConnect != null && !busy) {
            btnConnect.post(new Runnable() {
                @Override
                public void run() {
                    if (getCurrentFocus() == null || getCurrentFocus() == targetChip) {
                        btnConnect.requestFocus();
                    }
                }
            });
        }
    }

    private TextView makeToggleRow(LinearLayout parent, final Runnable onToggle) {
        TextView row = UiKit.button(this, "", UiKit.ACCENT, 0xFF1C2028);
        row.setTextSize(12);
        int ph = UiKit.dp(this, 12);
        int pv = UiKit.dp(this, 8);
        row.setPadding(ph, pv, ph, pv);
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!busy) {
                    onToggle.run();
                }
            }
        });
        parent.addView(row, UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, UiKit.dp(this, 5)));
        return row;
    }

    private void refreshUi() {
        targetChip.setText(targetLabel());
        refreshToggles();
        DeviceInfo d = SessionHolder.device;
        if (SessionHolder.isConnected() && d != null) {
            connBadge.setText("CONNECTED");
            connBadge.setBackground(UiKit.round(0xFF133A2E, UiKit.dp(this, 12)));
            connBadge.setTextColor(UiKit.ACCENT_OK);
            deviceTitle.setText(d.manufacturer + " " + d.model + " · " + d.platformLabel());
            deviceMeta.setText(d.totalPackages + " pkgs (" + d.disabledCount + " disabled) · "
                    + "DNS VPN: " + (d.vpnActive ? "UP" : "off") + " · "
                    + "Home: " + (d.launcherInstalled ? "installed" : "stock"));
            if (!d.matchedCatalogId.isEmpty()) {
                catalogMeta.setText("Catalog match: " + d.matchedCatalogId + " (" + d.matchedCatalogStatus + ")");
            } else {
                catalogMeta.setText("Not in catalog yet — Package Builder can inspect & export YAML");
            }
        } else {
            connBadge.setText("DISCONNECTED");
            connBadge.setBackground(UiKit.round(UiKit.IDLE, UiKit.dp(this, 12)));
            connBadge.setTextColor(UiKit.MUTED);
        }
    }

    private void refreshToggles() {
        CleanupOptions o = SessionHolder.options;
        optPrime.setText(toggleLabel("Keep Prime Video", o.prime));
        optAlexa.setText(toggleLabel("Keep Alexa & voice button", o.alexa));
        optLauncher.setText(toggleLabel("Install embedded dumbtv home", o.installLauncher));
        optDns.setText(toggleLabel("Install personalDNSfilter", o.installDnsFilter));
        optSmartTube.setText(toggleLabel("Replace YouTube with SmartTube", o.installSmartTube));
    }

    private static String toggleLabel(String name, boolean on) {
        return (on ? "[ON]   " : "[OFF]  ") + name;
    }

    private String targetLabel() {
        boolean local = "127.0.0.1".equals(targetHost) || "localhost".equalsIgnoreCase(targetHost);
        return (local ? "This TV · " : "Remote · ") + targetHost + ":" + targetPort;
    }

    private void promptTargetDialog() {
        if (busy) return;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = UiKit.dp(this, 18);
        box.setPadding(pad, pad, pad, pad);
        final EditText hostInput = new EditText(this);
        hostInput.setText(targetHost);
        hostInput.setHint("127.0.0.1 (this TV) or another TV IP");
        hostInput.setSingleLine(true);
        final EditText portInput = new EditText(this);
        portInput.setText(String.valueOf(targetPort));
        portInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        portInput.setSingleLine(true);
        box.addView(UiKit.text(this, "Target Host (127.0.0.1 = this TV)", 12, UiKit.MUTED, UiKit.MEDIUM));
        box.addView(hostInput);
        box.addView(UiKit.text(this, "ADB Port (usually 5555)", 12, UiKit.MUTED, UiKit.MEDIUM));
        box.addView(portInput);

        new AlertDialog.Builder(this, UiKit.DIALOG)
                .setTitle("ADB Target")
                .setView(box)
                .setPositiveButton("Save", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        String h = hostInput.getText().toString().trim();
                        if (!h.isEmpty()) targetHost = h;
                        try {
                            targetPort = Integer.parseInt(portInput.getText().toString().trim());
                        } catch (NumberFormatException ignored) {
                            targetPort = 5555;
                        }
                        SessionHolder.closeAdb();
                        SessionHolder.device = null;
                        savePrefs();
                        refreshUi();
                        appendLog("target set to " + targetHost + ":" + targetPort);
                    }
                })
                .setNeutralButton("This TV", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        targetHost = "127.0.0.1";
                        targetPort = 5555;
                        SessionHolder.closeAdb();
                        SessionHolder.device = null;
                        savePrefs();
                        refreshUi();
                        appendLog("target reset to this TV (127.0.0.1:5555)");
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void actionConnectAndScan() {
        if (busy) return;
        runTask("Connecting...", new Task() {
            @Override
            public void run(SmoothTvEngine.Sink sink) throws Exception {
                SessionHolder.closeAdb();
                AdbClient adb = engine.connect(targetHost, targetPort, sink);
                SessionHolder.adb = adb;
                DeviceInfo info = engine.probe(adb, targetHost, targetPort, sink);
                SessionHolder.device = info;
                if ("hostname".equals(info.privateDnsMode)) {
                    sink.onLog("warning: global private_dns_mode=hostname detected; it can break DNS on Fire OS 8 reboot");
                }
                if (!info.isSupported()) {
                    sink.onLog("warning: " + info.platformLabel() + " is not supported for automated cleanup");
                }
                setStatus("Connected: " + info.manufacturer + " " + info.model, UiKit.ACCENT_OK);
            }
        });
    }

    private void confirmAndApply() {
        if (busy) return;
        if (!SessionHolder.isConnected()) {
            setStatus("Connect & Scan TV first.", UiKit.ACCENT_WARN);
            appendLog("error: press Connect & Scan TV before applying cleanup.");
            return;
        }
        CleanupOptions o = SessionHolder.options;
        String summary = "Target: " + SessionHolder.device.model + "\n"
                + "• Disable ads/tracking packages (reversible)\n"
                + "• Prime Video: " + (o.prime ? "kept" : "blocked") + "\n"
                + "• Alexa & voice: " + (o.alexa ? "kept" : "disabled") + "\n"
                + "• DNS filter: " + (o.installDnsFilter ? "install personalDNSfilter" : "skip") + "\n"
                + "• Home screen: " + (o.installLauncher ? "install embedded dumbtv home" : "keep stock") + "\n"
                + "• YouTube: " + (o.installSmartTube ? "install SmartTube & disable stock" : "untouched");
        new AlertDialog.Builder(this, UiKit.DIALOG)
                .setTitle("Build & Apply Cleanup?")
                .setMessage(summary)
                .setPositiveButton("Apply", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        actionApply();
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void actionApply() {
        final CleanupOptions opts = SessionHolder.options.copy();
        runTask("Applying cleanup...", new Task() {
            @Override
            public void run(SmoothTvEngine.Sink sink) throws Exception {
                int[] counts = engine.runFullCleanup(SessionHolder.adb, SessionHolder.device, opts, sink);
                SessionHolder.device = engine.probe(SessionHolder.adb, targetHost, targetPort, sink);
                setStatus("Done — disabled " + counts[0] + ", protected " + counts[1]
                        + ". Reboot recommended.", UiKit.ACCENT_OK);
            }
        });
    }

    private void openPackageBuilder() {
        if (busy) return;
        if (!SessionHolder.isConnected()) {
            setStatus("Connect & Scan TV first.", UiKit.ACCENT_WARN);
            appendLog("error: connect to the TV before opening Package Builder.");
            return;
        }
        startActivity(new Intent(this, PackageBuilderActivity.class));
    }

    private void actionVerify() {
        if (busy) return;
        if (!SessionHolder.isConnected()) {
            setStatus("Connect & Scan TV first.", UiKit.ACCENT_WARN);
            return;
        }
        final CleanupOptions opts = SessionHolder.options.copy();
        runTask("Verifying...", new Task() {
            @Override
            public void run(SmoothTvEngine.Sink sink) throws Exception {
                SmoothTvEngine.VerifyResult vr = engine.verify(
                        SessionHolder.adb, SessionHolder.device, opts, sink);
                SessionHolder.device = engine.probe(SessionHolder.adb, targetHost, targetPort, sink);
                if (vr.passed) {
                    setStatus("All checks passed (" + vr.disabledCount + " disabled)", UiKit.ACCENT_OK);
                } else {
                    setStatus("Checks found issues — see live log", UiKit.ACCENT_WARN);
                }
            }
        });
    }

    private void confirmAndRestore() {
        if (busy) return;
        if (!SessionHolder.isConnected()) {
            setStatus("Connect & Scan TV first.", UiKit.ACCENT_WARN);
            return;
        }
        new AlertDialog.Builder(this, UiKit.DIALOG)
                .setTitle("Undo / Restore Everything?")
                .setMessage("Re-enables disabled packages, restores saved settings, clears network restrictions, and returns HOME to the stock launcher.")
                .setPositiveButton("Restore", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        actionRestore();
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void actionRestore() {
        runTask("Restoring...", new Task() {
            @Override
            public void run(SmoothTvEngine.Sink sink) throws Exception {
                engine.restore(SessionHolder.adb, SessionHolder.device, sink);
                SessionHolder.device = engine.probe(SessionHolder.adb, targetHost, targetPort, sink);
                setStatus("Restore complete — reboot to finish", UiKit.ACCENT_OK);
            }
        });
    }

    private interface Task {
        void run(SmoothTvEngine.Sink sink) throws Exception;
    }

    private void runTask(final String initialStatus, final Task task) {
        busy = true;
        setStatus(initialStatus, UiKit.ACCENT);
        final SmoothTvEngine.Sink sink = new SmoothTvEngine.Sink() {
            @Override
            public void onLog(String line) {
                appendLog(line);
            }

            @Override
            public void onStatus(String status) {
                setStatus(status, UiKit.ACCENT);
            }

            @Override
            public void onAuthRequired(String fingerprint) {
                setStatus("Press 'Always allow' then OK on the TV dialog (" + fingerprint + ")", UiKit.ACCENT_WARN);
            }
        };
        executor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    task.run(sink);
                } catch (Exception e) {
                    String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                    appendLog("ERROR: " + msg);
                    if (msg.contains("Connection refused") || msg.contains("ECONNREFUSED")) {
                        appendLog("Tip: enable Settings -> My Fire TV -> Developer Options -> ADB debugging.");
                    }
                    setStatus("Error: " + msg, UiKit.ACCENT_DANGER);
                } finally {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            busy = false;
                            if (!isFinishing()) {
                                refreshUi();
                            }
                        }
                    });
                }
            }
        });
    }

    private void setStatus(final String text, final int color) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (!isFinishing()) {
                    statusBanner.setText(text);
                    statusBanner.setTextColor(color);
                }
            }
        });
    }

    private void appendLog(final String line) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (isFinishing()) return;
                if (logBuffer.length() > 14000) {
                    logBuffer.delete(0, 4000);
                }
                logBuffer.append(line).append('\n');
                consoleText.setText(logBuffer.toString());
                consoleScroll.post(new Runnable() {
                    @Override
                    public void run() {
                        consoleScroll.fullScroll(View.FOCUS_DOWN);
                    }
                });
            }
        });
    }
}
