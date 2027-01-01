package tv.smoothtv.app.ui;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Shared dark TV-first design primitives matching dumbtv home's visual language. */
public final class UiKit {
    public static final int BG = 0xFF0B0C0F;
    public static final int CARD = 0xFF16181D;
    public static final int CARD_BORDER = 0xFF232730;
    public static final int IDLE = 0xFF222630;
    public static final int ACCENT = 0xFF4C8DFF;
    public static final int ACCENT_WARN = 0xFFF59E0B;
    public static final int ACCENT_DANGER = 0xFFEF4444;
    public static final int ACCENT_OK = 0xFF34D399;
    public static final int TEXT = 0xFFF2F2F3;
    public static final int MUTED = 0xFFA2A9B8;
    public static final int FAINT = 0xFF6B7280;
    public static final int CONSOLE_BG = 0xFF0E1014;
    public static final int DIALOG = android.R.style.Theme_DeviceDefault_Dialog_Alert;

    public static final Typeface LIGHT = Typeface.create("sans-serif-light", Typeface.NORMAL);
    public static final Typeface MEDIUM = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    public static final Typeface MONO = Typeface.MONOSPACE;

    private UiKit() {}

    public static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    public static int ink(int color) {
        return Color.luminance(color) > 0.5f ? 0xFF000000 : 0xFFFFFFFF;
    }

    public static TextView text(Context c, String content, float sp, int color, Typeface face) {
        TextView v = new TextView(c);
        v.setText(content);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        v.setTextColor(color);
        v.setTypeface(face);
        v.setIncludeFontPadding(false);
        return v;
    }

    public static GradientDrawable round(int fill, float radiusPx) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(radiusPx);
        return d;
    }

    public static GradientDrawable card(Context c, int fill, int border, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(c, radiusDp));
        if (border != 0) {
            d.setStroke(Math.max(1, dp(c, 1)), border);
        }
        return d;
    }

    public static LinearLayout cardBox(Context c) {
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(card(c, CARD, CARD_BORDER, 10));
        int pad = dp(c, 14);
        box.setPadding(pad, pad, pad, pad);
        return box;
    }

    public static TextView button(Context c, String label, int focusColor, int idleColor) {
        TextView b = text(c, label, 14, TEXT, MEDIUM);
        b.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        b.setFocusable(true);
        b.setClickable(true);
        int ph = dp(c, 14);
        int pv = dp(c, 10);
        b.setPadding(ph, pv, ph, pv);
        applyFocusStyle(b, focusColor, idleColor, dp(c, 8));
        return b;
    }

    public static TextView chip(Context c, String label, int focusColor, int idleColor) {
        TextView b = text(c, label, 12, TEXT, MEDIUM);
        b.setGravity(Gravity.CENTER);
        b.setFocusable(true);
        b.setClickable(true);
        int ph = dp(c, 12);
        int pv = dp(c, 6);
        b.setPadding(ph, pv, ph, pv);
        applyFocusStyle(b, focusColor, idleColor, dp(c, 14));
        return b;
    }

    public static void applyFocusStyle(TextView v, int focusColor, int idleColor, float radiusPx) {
        StateListDrawable bg = new StateListDrawable();
        GradientDrawable focused = round(focusColor, radiusPx);
        focused.setStroke(2, 0x66FFFFFF);
        bg.addState(new int[] {android.R.attr.state_focused}, focused);
        bg.addState(new int[] {android.R.attr.state_pressed}, focused);
        bg.addState(new int[0], round(idleColor, radiusPx));
        v.setBackground(bg);
        v.setTextColor(new ColorStateList(
                new int[][] {
                    {android.R.attr.state_focused},
                    {android.R.attr.state_pressed},
                    {}
                },
                new int[] {ink(focusColor), ink(focusColor), TEXT}));
    }

    public static LinearLayout.LayoutParams lp(int w, int h, int bottomMarginPx) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.bottomMargin = bottomMarginPx;
        return p;
    }
}
