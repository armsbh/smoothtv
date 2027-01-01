package tv.smoothtv.app.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import tv.smoothtv.app.core.DeviceInfo;
import tv.smoothtv.app.core.PackageRules;
import tv.smoothtv.app.core.SmoothTvEngine;

/**
 * On-TV Package Builder & Catalog Inspector: browse every package on the TV, toggle safe
 * disable/enable per package with hard never-disable enforcement, and export a privacy-scrubbed
 * YAML device report directly to /sdcard/Android/media/tv.smoothtv.app/device-report.yaml.
 */
public final class PackageBuilderActivity extends Activity {
    private static final String[] FILTERS = {
        "recommended", "candidate", "protected", "user", "disabled", "all"
    };
    private static final String[] FILTER_LABELS = {
        "Recommended", "Candidates", "Protected", "User Apps", "Disabled", "All"
    };

    private ExecutorService executor;
    private List<SmoothTvEngine.PackageRow> allRows = new ArrayList<SmoothTvEngine.PackageRow>();
    private List<SmoothTvEngine.PackageRow> shownRows = new ArrayList<SmoothTvEngine.PackageRow>();
    private final Set<String> pendingDisable = new LinkedHashSet<String>();
    private final Set<String> pendingEnable = new LinkedHashSet<String>();
    private String activeFilter = "recommended";
    private boolean busy;

    private TextView statusText;
    private PackageAdapter adapter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        executor = Executors.newSingleThreadExecutor();
        if (!SessionHolder.isConnected()) {
            finish();
            return;
        }
        setContentView(buildLayout());
        loadInventory();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (executor != null) {
            executor.shutdownNow();
        }
    }

    private View buildLayout() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(UiKit.BG);
        int padH = UiKit.dp(this, 28);
        int padV = UiKit.dp(this, 18);
        root.setPadding(padH, padV, padH, padV);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        DeviceInfo d = SessionHolder.device;
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.addView(UiKit.text(this, "Package Builder · " + d.model, 22, UiKit.TEXT, UiKit.LIGHT));
        statusText = UiKit.text(this, "Loading packages from TV...", 12, UiKit.MUTED, UiKit.MEDIUM);
        titles.addView(statusText);
        header.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView btnApply = UiKit.chip(this, "Apply Changes", UiKit.ACCENT_OK, UiKit.IDLE);
        btnApply.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                applyPending();
            }
        });
        LinearLayout.LayoutParams lpA = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lpA.rightMargin = UiKit.dp(this, 8);
        header.addView(btnApply, lpA);

        TextView btnExport = UiKit.chip(this, "Export YAML Report", UiKit.ACCENT, UiKit.IDLE);
        btnExport.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                exportReport();
            }
        });
        LinearLayout.LayoutParams lpE = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lpE.rightMargin = UiKit.dp(this, 8);
        header.addView(btnExport, lpE);

        TextView btnBack = UiKit.chip(this, "Back", UiKit.ACCENT, UiKit.IDLE);
        btnBack.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        header.addView(btnBack);

        root.addView(header, UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, UiKit.dp(this, 10)));

        // Category filter chips.
        HorizontalScrollView filterScroll = new HorizontalScrollView(this);
        filterScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout filterRow = new LinearLayout(this);
        filterRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < FILTERS.length; i++) {
            final String key = FILTERS[i];
            TextView chip = UiKit.chip(this, FILTER_LABELS[i], UiKit.ACCENT, UiKit.IDLE);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    activeFilter = key;
                    applyFilter();
                }
            });
            LinearLayout.LayoutParams lpC = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lpC.rightMargin = UiKit.dp(this, 8);
            filterRow.addView(chip, lpC);
        }
        filterScroll.addView(filterRow);
        root.addView(filterScroll, UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, UiKit.dp(this, 10)));

        ListView list = new ListView(this);
        list.setDivider(UiKit.round(0xFF1F222A, 0));
        list.setDividerHeight(UiKit.dp(this, 4));
        list.setBackgroundColor(0x00000000);
        list.setDrawSelectorOnTop(false);
        StateListDrawable selector = new StateListDrawable();
        GradientDrawable focusBg = UiKit.card(this, 0xFF1F2D46, UiKit.ACCENT, 8);
        focusBg.setStroke(Math.max(2, UiKit.dp(this, 2)), UiKit.ACCENT);
        selector.addState(new int[] {android.R.attr.state_focused}, focusBg);
        selector.addState(new int[] {android.R.attr.state_pressed}, focusBg);
        selector.addState(new int[0], UiKit.round(0x00000000, 8));
        list.setSelector(selector);
        adapter = new PackageAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                toggleRow(shownRows.get(position));
            }
        });
        root.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        return root;
    }

    private void loadInventory() {
        busy = true;
        executor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    final List<SmoothTvEngine.PackageRow> rows =
                            SessionHolder.engine.buildPackageInventory(SessionHolder.adb, SessionHolder.device);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (isFinishing()) return;
                            allRows = rows;
                            pendingDisable.clear();
                            pendingEnable.clear();
                            busy = false;
                            applyFilter();
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (isFinishing()) return;
                            busy = false;
                            statusText.setText("Error: " + e.getMessage());
                            statusText.setTextColor(UiKit.ACCENT_DANGER);
                        }
                    });
                }
            }
        });
    }

    private void applyFilter() {
        shownRows = new ArrayList<SmoothTvEngine.PackageRow>();
        for (SmoothTvEngine.PackageRow r : allRows) {
            if ("all".equals(activeFilter)) {
                shownRows.add(r);
            } else if ("disabled".equals(activeFilter)) {
                if (r.disabled) shownRows.add(r);
            } else if (activeFilter.equals(r.category)) {
                shownRows.add(r);
            }
        }
        adapter.notifyDataSetChanged();
        updateStatusLine();
    }

    private void toggleRow(SmoothTvEngine.PackageRow row) {
        if (busy) return;
        if (row.protectedByPolicy) {
            statusText.setText("Blocked: " + row.pkg + " is on the never-disable safety list.");
            statusText.setTextColor(UiKit.ACCENT_WARN);
            return;
        }
        if (row.disabled) {
            if (pendingEnable.contains(row.pkg)) {
                pendingEnable.remove(row.pkg);
            } else {
                pendingEnable.add(row.pkg);
                pendingDisable.remove(row.pkg);
            }
        } else {
            if (pendingDisable.contains(row.pkg)) {
                pendingDisable.remove(row.pkg);
            } else {
                pendingDisable.add(row.pkg);
                pendingEnable.remove(row.pkg);
            }
        }
        adapter.notifyDataSetChanged();
        updateStatusLine();
    }

    private void updateStatusLine() {
        statusText.setTextColor(UiKit.MUTED);
        statusText.setText("Showing " + shownRows.size() + " of " + allRows.size()
                + " · Pending disable: " + pendingDisable.size()
                + " · Pending enable: " + pendingEnable.size());
    }

    private void applyPending() {
        if (busy) return;
        if (pendingDisable.isEmpty() && pendingEnable.isEmpty()) {
            statusText.setText("No pending changes — press OK on a package to toggle it.");
            statusText.setTextColor(UiKit.ACCENT_WARN);
            return;
        }
        final Set<String> toDis = new LinkedHashSet<String>(pendingDisable);
        final Set<String> toEn = new LinkedHashSet<String>(pendingEnable);
        busy = true;
        statusText.setText("Applying " + (toDis.size() + toEn.size()) + " package change(s)...");
        statusText.setTextColor(UiKit.ACCENT);
        executor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    SessionHolder.engine.applyCustomPackages(
                            SessionHolder.adb,
                            SessionHolder.device,
                            toDis,
                            toEn,
                            new SmoothTvEngine.Sink() {
                                @Override
                                public void onLog(String line) {}

                                @Override
                                public void onStatus(String status) {}

                                @Override
                                public void onAuthRequired(String fp) {}
                            });
                    SessionHolder.options.customDisablePackages.addAll(toDis);
                    SessionHolder.options.customDisablePackages.removeAll(toEn);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (!isFinishing()) {
                                loadInventory();
                            }
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (isFinishing()) return;
                            busy = false;
                            statusText.setText("Error: " + e.getMessage());
                            statusText.setTextColor(UiKit.ACCENT_DANGER);
                        }
                    });
                }
            }
        });
    }

    private void exportReport() {
        if (busy) return;
        busy = true;
        int disCount = 0;
        int protCount = 0;
        for (SmoothTvEngine.PackageRow r : allRows) {
            if (r.disabled) disCount++;
            if ("protected".equals(r.category)) protCount++;
        }
        final String yaml = PackageRules.buildDeviceReportYaml(
                SessionHolder.device, disCount, protCount, 0);
        final String remotePath = "/sdcard/Android/media/" + PackageRules.SELF_PACKAGE + "/device-report.yaml";
        executor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    SessionHolder.adb.shell("mkdir -p /sdcard/Android/media/" + PackageRules.SELF_PACKAGE);
                    SessionHolder.adb.pushBytes(remotePath, yaml.getBytes(StandardCharsets.UTF_8));
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (isFinishing()) return;
                            busy = false;
                            statusText.setText("Saved privacy-scrubbed YAML to " + remotePath);
                            statusText.setTextColor(UiKit.ACCENT_OK);
                            new AlertDialog.Builder(PackageBuilderActivity.this, UiKit.DIALOG)
                                    .setTitle("Device Report Exported")
                                    .setMessage("Saved to:\n" + remotePath + "\n\n" + yaml)
                                    .setPositiveButton("OK", null)
                                    .show();
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (isFinishing()) return;
                            busy = false;
                            statusText.setText("Export failed: " + e.getMessage());
                            statusText.setTextColor(UiKit.ACCENT_DANGER);
                        }
                    });
                }
            }
        });
    }

    private final class PackageAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return shownRows.size();
        }

        @Override
        public Object getItem(int position) {
            return shownRows.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            LinearLayout row;
            TextView nameView;
            TextView badgeView;
            TextView stateView;
            if (convertView == null) {
                row = new LinearLayout(PackageBuilderActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                int ph = UiKit.dp(PackageBuilderActivity.this, 14);
                int pv = UiKit.dp(PackageBuilderActivity.this, 10);
                row.setPadding(ph, pv, ph, pv);
                row.setBackground(UiKit.card(PackageBuilderActivity.this, 0x6616181D, UiKit.CARD_BORDER, 8));

                nameView = UiKit.text(PackageBuilderActivity.this, "", 13, UiKit.TEXT, UiKit.MONO);
                badgeView = UiKit.text(PackageBuilderActivity.this, "", 10, UiKit.MUTED, UiKit.MEDIUM);
                stateView = UiKit.text(PackageBuilderActivity.this, "", 11, UiKit.TEXT, UiKit.MEDIUM);

                row.addView(nameView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                LinearLayout.LayoutParams lpB = new LinearLayout.LayoutParams(
                        UiKit.dp(PackageBuilderActivity.this, 110), ViewGroup.LayoutParams.WRAP_CONTENT);
                lpB.rightMargin = UiKit.dp(PackageBuilderActivity.this, 12);
                badgeView.setGravity(Gravity.CENTER);
                row.addView(badgeView, lpB);
                stateView.setGravity(Gravity.END);
                row.addView(stateView, new LinearLayout.LayoutParams(
                        UiKit.dp(PackageBuilderActivity.this, 120), ViewGroup.LayoutParams.WRAP_CONTENT));
                row.setTag(new View[] {nameView, badgeView, stateView});
            } else {
                row = (LinearLayout) convertView;
                View[] refs = (View[]) row.getTag();
                nameView = (TextView) refs[0];
                badgeView = (TextView) refs[1];
                stateView = (TextView) refs[2];
            }

            SmoothTvEngine.PackageRow item = shownRows.get(position);
            nameView.setText(item.pkg);
            badgeView.setText(item.category.toUpperCase(java.util.Locale.US));
            if ("never".equals(item.category)) {
                badgeView.setTextColor(UiKit.ACCENT_WARN);
            } else if ("recommended".equals(item.category) || "candidate".equals(item.category)) {
                badgeView.setTextColor(UiKit.ACCENT);
            } else if ("protected".equals(item.category)) {
                badgeView.setTextColor(UiKit.ACCENT_DANGER);
            } else {
                badgeView.setTextColor(UiKit.MUTED);
            }

            if (pendingDisable.contains(item.pkg)) {
                stateView.setText("WILL DISABLE");
                stateView.setTextColor(UiKit.ACCENT_DANGER);
            } else if (pendingEnable.contains(item.pkg)) {
                stateView.setText("WILL ENABLE");
                stateView.setTextColor(UiKit.ACCENT_OK);
            } else if (item.disabled) {
                stateView.setText("DISABLED");
                stateView.setTextColor(UiKit.FAINT);
            } else {
                stateView.setText("ENABLED");
                stateView.setTextColor(UiKit.ACCENT_OK);
            }
            return row;
        }
    }
}
