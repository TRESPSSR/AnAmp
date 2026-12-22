package org.acoustixaudio.eva;

import nl.mattix.alpaca.R;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.util.List;

/** Classic Winamp 2.x UI kit: skin-reactive palette, sharp 3D bevels, recessed LCD panels, and classic windows. */
public final class ClassicUi {
    public static final int LED_GREEN = 0xff26f77a;
    private static final String PREF_BG = "ui.skin.bg";
    private static final String PREF_SEL = "ui.skin.sel";
    private static final String PREF_NORMAL = "ui.skin.normal";
    private static final String PREF_CURRENT = "ui.skin.current";
    private static final String PREF_ACCENT = "ui.skin.accent";
    private static final String PREF_CUSTOM = "ui.skin.custom";
    private static final String PREF_CHASSIS = "ui.skin.chassis";
    private static final String PREF_HEADER = "ui.skin.header";
    private static final String PREF_TEXT_BG = "ui.skin.textBg";
    private static final String PREF_TEXT_FG = "ui.skin.textFg";

    private ClassicUi() {}

    public static final class Palette {
        public final int windowBg;
        public final int lcdBg;
        public final int rowBg;
        public final int selectionBg;
        public final int textPrimary;
        public final int textHighlight;
        public final int textMuted;
        public final int bevelLight;
        public final int bevelDark;
        public final int titleBarStart;
        public final int titleBarEnd;
        public final int titleText;
        public final int ledGreen = LED_GREEN;

        Palette(int rawBg, int rawSel, int rawNormal, int rawCurrent, int rawAccent) {
            this(false, rawBg, rawSel, rawNormal, rawCurrent, rawAccent, 0xff28303c, 0xff1b3158, rawBg, rawNormal);
        }

        Palette(boolean customSkin, int rawBg, int rawSel, int rawNormal, int rawCurrent, int rawAccent,
                int chassis, int header, int textBg, int textFg) {
            if (!customSkin) {
                this.lcdBg = clampDark(rawBg, 0xff06080c, 0.10f);
                this.windowBg = blend(0xff1c212b, this.lcdBg, 0.30f);
                this.rowBg = blend(this.lcdBg, 0xff19202a, 0.35f);
                int sel = ensureOpaque(rawSel, 0xff28425e);
                this.selectionBg = luminance(sel) > 0.45f ? blend(sel, 0xff101824, 0.45f) : sel;
                this.textPrimary = ensureReadable(rawNormal, 0xffe4ecf4, 0.84f);
                this.textHighlight = ensureReadable(rawCurrent, 0xff6ef7a0, 0.80f);
                this.textMuted = blend(this.textPrimary, this.lcdBg, 0.38f);
                this.bevelLight = blend(0xff5b6778, rawAccent, 0.20f);
                this.bevelDark = 0xff050608;
                int barBase = ensureOpaque(rawAccent, 0xff223d66);
                this.titleBarStart = clampTitle(blend(0xff1b3158, barBase, 0.42f));
                this.titleBarEnd = clampTitle(blend(0xff0b1322, barBase, 0.22f));
                this.titleText = 0xfff5e8b8;
                return;
            }
            int darkBase = luminance(ensureOpaque(textBg, rawBg)) <= luminance(ensureOpaque(rawBg, 0xff0a0a0a))
                ? ensureOpaque(textBg, 0xff0a0a0a) : ensureOpaque(rawBg, 0xff0a0a0a);
            this.lcdBg = luminance(darkBase) <= 0.14f ? darkBase : blend(darkBase, 0xff080808, 0.82f);
            int ch = ensureOpaque(chassis, this.lcdBg);
            this.windowBg = luminance(ch) > 0.30f ? blend(ch, this.lcdBg, 0.66f) : blend(ch, 0xff181818, 0.28f);
            this.rowBg = blend(this.lcdBg, this.windowBg, 0.38f);
            int sel = ensureOpaque(rawSel, ch);
            this.selectionBg = luminance(sel) > 0.42f
                ? blend(sel, this.lcdBg, 0.52f)
                : (colorDistSq(sel, this.rowBg) < 25 * 25 ? blend(ch, 0xff303030, 0.45f) : sel);
            int opTextFg = ensureOpaque(textFg, 0xfff0eee8);
            int opNormal = ensureOpaque(rawNormal, opTextFg);
            this.textPrimary = ensureReadable(luminance(opTextFg) >= luminance(opNormal) ? opTextFg : opNormal, 0xfff0eee8, 0.82f);
            int opCurrent = ensureOpaque(rawCurrent, LED_GREEN);
            int candHi = colorDistSq(opTextFg, this.lcdBg) >= colorDistSq(opCurrent, this.lcdBg) ? opTextFg : opCurrent;
            this.textHighlight = ensureReadable(candHi, LED_GREEN, 0.76f);
            this.textMuted = blend(this.textPrimary, this.lcdBg, 0.34f);
            this.bevelLight = luminance(ch) > 0.30f ? blend(ch, 0xffffffff, 0.10f) : blend(this.windowBg, this.textPrimary, 0.32f);
            this.bevelDark = blend(this.lcdBg, 0xff000000, 0.65f);
            int hdr = ensureOpaque(header, this.lcdBg);
            this.titleBarStart = luminance(hdr) > 0.32f ? blend(hdr, this.lcdBg, 0.58f) : blend(hdr, this.bevelLight, 0.18f);
            this.titleBarEnd = blend(this.titleBarStart, this.bevelDark, 0.45f);
            this.titleText = ensureReadable(opTextFg, 0xfff5ebd2, 0.80f);
        }
    }

    public static final class MenuItem {
        public final String badge;
        public final String title;
        public final String subtitle;
        public final Runnable onClick;

        public MenuItem(String badge, String title, String subtitle, Runnable onClick) {
            this.badge = badge == null ? "▸" : badge;
            this.title = title;
            this.subtitle = subtitle == null ? "" : subtitle;
            this.onClick = onClick;
        }
    }

    public static Palette fromPrefs(Context context) {
        SharedPreferences prefs = context.getSharedPreferences("classic", Context.MODE_PRIVATE);
        return new Palette(
            prefs.getBoolean(PREF_CUSTOM, false),
            prefs.getInt(PREF_BG, 0xff06080c),
            prefs.getInt(PREF_SEL, 0xff28425e),
            prefs.getInt(PREF_NORMAL, 0xffd7e2ec),
            prefs.getInt(PREF_CURRENT, 0xff52f28a),
            prefs.getInt(PREF_ACCENT, 0xff2a528a),
            prefs.getInt(PREF_CHASSIS, 0xff28303c),
            prefs.getInt(PREF_HEADER, 0xff1b3158),
            prefs.getInt(PREF_TEXT_BG, 0xff06080c),
            prefs.getInt(PREF_TEXT_FG, 0xffd7e2ec)
        );
    }

    public static int dp(Context context, float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    /** Sharp 3D Winamp raised chassis or sunken LCD/PLEDIT container. */
    public static Drawable bevelPanel(Context context, Palette p, boolean sunken) {
        return bevelRect(
            dp(context, 1.5f),
            sunken ? p.lcdBg : p.windowBg,
            sunken ? p.bevelDark : p.bevelLight,
            sunken ? p.bevelLight : p.bevelDark
        );
    }

    public static Drawable rowBox(Context context, Palette p, boolean selected) {
        return bevelRect(
            dp(context, 1),
            selected ? p.selectionBg : p.rowBg,
            selected ? p.textHighlight : p.bevelDark,
            selected ? p.textHighlight : p.bevelLight
        );
    }

    public static Drawable bevelButton(Context context, Palette p, boolean accent) {
        int stroke = Math.max(1, dp(context, 1.5f));
        int normalFill = accent ? blend(p.selectionBg, p.windowBg, 0.25f) : blend(p.windowBg, p.bevelLight, 0.16f);
        int pressedFill = p.selectionBg;
        int disabledFill = blend(p.windowBg, p.bevelDark, 0.45f);

        Drawable normal = bevelRect(stroke, normalFill, accent ? p.textHighlight : p.bevelLight, p.bevelDark);
        Drawable pressed = bevelRect(stroke, pressedFill, p.bevelDark, p.textHighlight);
        Drawable disabled = bevelRect(stroke, disabledFill, p.bevelDark, p.bevelDark);

        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{-android.R.attr.state_enabled}, disabled);
        states.addState(new int[]{android.R.attr.state_pressed}, pressed);
        states.addState(new int[]{android.R.attr.state_focused}, pressed);
        states.addState(new int[0], normal);
        return states;
    }

    public static Drawable tabBackground(Context context, Palette p, boolean active) {
        int stroke = Math.max(1, dp(context, 1.5f));
        if (active) {
            return bevelRect(stroke, p.selectionBg, p.textHighlight, p.bevelDark);
        }
        return bevelRect(stroke, p.windowBg, p.bevelLight, p.bevelDark);
    }

    public static Drawable ledChipBackground(Context context, Palette p, boolean active) {
        int stroke = Math.max(1, dp(context, 1.5f));
        if (active) {
            return bevelRect(stroke, blend(p.windowBg, LED_GREEN, 0.22f), LED_GREEN, blend(LED_GREEN, p.bevelDark, 0.55f));
        }
        return bevelRect(stroke, p.windowBg, p.bevelLight, p.bevelDark);
    }

    public static void stylizeButton(Button button, Palette p, boolean accent) {
        Context ctx = button.getContext();
        if (button instanceof MaterialButton) {
            MaterialButton mb = (MaterialButton) button;
            mb.setCornerRadius(0);
            mb.setStrokeWidth(0);
            mb.setBackgroundTintList(null);
            mb.setInsetTop(0);
            mb.setInsetBottom(0);
        } else {
            button.setBackgroundTintList(null);
        }
        button.setBackground(bevelButton(ctx, p, accent));
        button.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        button.setAllCaps(false);
        int textColor = accent ? p.textHighlight : p.textPrimary;
        button.setTextColor(new ColorStateList(
            new int[][]{new int[]{android.R.attr.state_enabled}, new int[]{}},
            new int[]{textColor, p.textMuted}
        ));
    }

    /** Square classic 3D beveled Winamp overlay button matching the active skin. */
    public static void stylizeSubtleOverlayButton(Button button, Palette p) {
        Context ctx = button.getContext();
        if (button instanceof MaterialButton) {
            MaterialButton mb = (MaterialButton) button;
            mb.setCornerRadius(0);
            mb.setStrokeWidth(0);
            mb.setBackgroundTintList(null);
            mb.setInsetTop(0);
            mb.setInsetBottom(0);
        } else {
            button.setBackgroundTintList(null);
        }
        int stroke = Math.max(1, dp(ctx, 1.5f));
        int normalFill = (blend(p.windowBg, p.lcdBg, 0.25f) & 0x00ffffff) | 0xf0000000;
        int pressedFill = (p.selectionBg & 0x00ffffff) | 0xf6000000;
        Drawable normal = bevelRect(stroke, normalFill, p.bevelLight, p.bevelDark);
        Drawable pressed = bevelRect(stroke, pressedFill, p.bevelDark, p.textHighlight);

        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_pressed}, pressed);
        states.addState(new int[]{android.R.attr.state_focused}, pressed);
        states.addState(new int[0], normal);

        button.setBackground(states);
        button.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        button.setAllCaps(false);
        button.setSingleLine(true);
        button.setIncludeFontPadding(false);
        button.setGravity(Gravity.CENTER);
        button.setTextColor(p.textHighlight);
        button.setShadowLayer(1.5f, 1f, 1f, 0xff000000);
    }

    /** Crisp integer-scaled bitmap pixel badge rendered with WinampFont inside a sunken LCD box. */
    public static final class PixelBadgeView extends View {
        private final Paint paint = new Paint();
        private final Palette palette;
        private String text = "";
        private int textColor;

        public PixelBadgeView(Context context, Palette p) {
            super(context);
            this.palette = p;
            this.textColor = p.textHighlight;
            this.paint.setAntiAlias(false);
            this.paint.setDither(false);
            this.paint.setStyle(Paint.Style.FILL);
        }

        public void setBadge(String badgeText, int fgColor) {
            String next = badgeText == null ? "" : badgeText.trim().toUpperCase(java.util.Locale.ROOT);
            if (next.equals(this.text) && fgColor == this.textColor) return;
            this.text = next;
            this.textColor = fgColor;
            setVisibility(next.isEmpty() ? GONE : VISIBLE);
            requestLayout();
            invalidate();
        }

        private float pixelStep() {
            return Math.max(2f, Math.round(getResources().getDisplayMetrics().density * 1.45f));
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            if (text.isEmpty()) {
                setMeasuredDimension(0, 0);
                return;
            }
            float step = pixelStep();
            float density = getResources().getDisplayMetrics().density;
            int padH = Math.max(3, Math.round(5f * density));
            int padV = Math.max(2, Math.round(3f * density));
            int w = Math.round(WinampFont.measurePx(text) * step) + padH * 2;
            int h = Math.round(5f * step) + padV * 2;
            setMeasuredDimension(resolveSize(w, widthMeasureSpec), resolveSize(h, heightMeasureSpec));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (text.isEmpty() || getWidth() <= 0 || getHeight() <= 0) return;
            int w = getWidth(), h = getHeight();
            paint.setColor(palette.lcdBg);
            canvas.drawRect(0f, 0f, w, h, paint);
            paint.setColor(palette.bevelDark);
            canvas.drawRect(0f, 0f, w, 1.5f, paint);
            canvas.drawRect(0f, 0f, 1.5f, h, paint);
            paint.setColor(palette.bevelLight);
            canvas.drawRect(0f, h - 1.5f, w, h, paint);
            canvas.drawRect(w - 1.5f, 0f, w, h, paint);

            float step = pixelStep();
            float textW = WinampFont.measurePx(text) * step;
            float textH = 5f * step;
            float dx = Math.max(2f, (w - textW) * 0.5f);
            float dy = Math.max(2f, (h - textH) * 0.5f);
            canvas.save();
            canvas.translate(dx, dy);
            canvas.scale(step, step);
            WinampFont.drawString(canvas, paint, text, 0f, 0f, textColor, text.length());
            canvas.restore();
        }
    }

    public static PixelBadgeView createPixelBadge(Context context, Palette p) {
        return new PixelBadgeView(context, p);
    }

    /** Classic Winamp title bar with horizontal gold/steel stripes behind the centered label. */
    public static Drawable titleBarDrawable(Context context, Palette p) {
        return new TitleBarDrawable(context, p);
    }

    public static AlertDialog windowDialog(
        Context context,
        Palette p,
        String title,
        View bodyView,
        Runnable onBack,
        String posText,
        Runnable onPos,
        String negText,
        Runnable onNeg,
        String neuText,
        Runnable onNeu
    ) {
        return windowDialogCustom(context, p, title, bodyView, onBack,
            posText, true, onPos,
            negText, onNeg,
            neuText, true, onNeu,
            null);
    }

    public static AlertDialog windowDialogCustom(
        Context context,
        Palette p,
        String title,
        View bodyView,
        Runnable onBack,
        String posText,
        boolean autoDismissPos,
        Runnable onPos,
        String negText,
        Runnable onNeg,
        String neuText,
        boolean autoDismissNeu,
        Runnable onNeu,
        Button[] outFooterButtons
    ) {
        LinearLayout outer = new LinearLayout(context);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setBackground(bevelPanel(context, p, false));
        int pad = dp(context, 4);
        outer.setPadding(pad, pad, pad, pad);

        final AlertDialog[] ref = new AlertDialog[1];

        // Title bar
        LinearLayout titleBar = new LinearLayout(context);
        titleBar.setOrientation(LinearLayout.HORIZONTAL);
        titleBar.setBaselineAligned(false);
        titleBar.setGravity(Gravity.CENTER_VERTICAL);
        titleBar.setBackground(titleBarDrawable(context, p));
        titleBar.setPadding(dp(context, 6), dp(context, 4), dp(context, 6), dp(context, 4));

        if (onBack != null) {
            Button backBtn = miniTitleButton(context, p, "◄", () -> {
                if (ref[0] != null) ref[0].dismiss();
                onBack.run();
            });
            backBtn.setContentDescription(context.getString(R.string.action_back));
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(dp(context, 34), dp(context, 28));
            bp.rightMargin = dp(context, 6);
            titleBar.addView(backBtn, bp);
        }

        TextView titleView = new TextView(context);
        titleView.setText(title == null ? "" : title);
        titleView.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        titleView.setTextSize(12);
        titleView.setTextColor(p.titleText);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        titleView.setShadowLayer(2f, 1f, 1f, 0xff000000);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        titleBar.addView(titleView, tp);

        Button closeBtn = miniTitleButton(context, p, "✕", () -> {
            if (ref[0] != null) ref[0].dismiss();
            if (onNeg != null) onNeg.run();
        });
        closeBtn.setContentDescription(context.getString(R.string.action_close));
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(dp(context, 34), dp(context, 28));
        cp.leftMargin = dp(context, 6);
        titleBar.addView(closeBtn, cp);

        outer.addView(titleBar, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Body wrapper
        LinearLayout bodyWrap = new LinearLayout(context);
        bodyWrap.setOrientation(LinearLayout.VERTICAL);
        bodyWrap.setPadding(dp(context, 6), dp(context, 6), dp(context, 6), dp(context, 6));
        if (bodyView != null) {
            bodyWrap.addView(bodyView, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        LinearLayout.LayoutParams bwp = new LinearLayout.LayoutParams(-1, 0, 1f);
        outer.addView(bodyWrap, bwp);

        // Footer buttons
        boolean hasFooter = posText != null || negText != null || neuText != null;
        if (hasFooter) {
            LinearLayout footer = new LinearLayout(context);
            footer.setOrientation(LinearLayout.HORIZONTAL);
            footer.setBaselineAligned(false);
            footer.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            footer.setPadding(dp(context, 6), dp(context, 2), dp(context, 6), dp(context, 4));
            if (neuText != null) {
                Button b = footerButton(context, p, neuText, false, () -> {
                    if (autoDismissNeu && ref[0] != null) ref[0].dismiss();
                    if (onNeu != null) onNeu.run();
                });
                if (outFooterButtons != null && outFooterButtons.length > 2) outFooterButtons[2] = b;
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(context, 40));
                lp.rightMargin = dp(context, 6);
                footer.addView(b, lp);
            }
            View spacer = new View(context);
            footer.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));
            if (negText != null) {
                Button b = footerButton(context, p, negText, false, () -> {
                    if (ref[0] != null) ref[0].dismiss();
                    if (onNeg != null) onNeg.run();
                });
                if (outFooterButtons != null && outFooterButtons.length > 1) outFooterButtons[1] = b;
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(context, 40));
                lp.rightMargin = dp(context, 6);
                footer.addView(b, lp);
            }
            if (posText != null) {
                Button b = footerButton(context, p, posText, true, () -> {
                    if (autoDismissPos && ref[0] != null) ref[0].dismiss();
                    if (onPos != null) onPos.run();
                });
                if (outFooterButtons != null && outFooterButtons.length > 0) outFooterButtons[0] = b;
                footer.addView(b, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(context, 40)));
            }
            outer.addView(footer, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        AlertDialog dialog = new MaterialAlertDialogBuilder(context).setView(outer).create();
        ref[0] = dialog;
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawableResource(android.R.color.transparent);
            w.setWindowAnimations(0);
        }
        dialog.show();
        return dialog;
    }

    public static AlertDialog showSingleChoiceWindow(
        Context context,
        Palette p,
        String title,
        String[] items,
        int selectedIndex,
        java.util.function.IntConsumer onSelect
    ) {
        LinearLayout lcd = new LinearLayout(context);
        lcd.setOrientation(LinearLayout.VERTICAL);
        lcd.setBackground(bevelPanel(context, p, true));
        int pad = dp(context, 6);
        lcd.setPadding(pad, pad, pad, pad);
        final AlertDialog[] ref = new AlertDialog[1];
        for (int i = 0; i < items.length; i++) {
            final int idx = i;
            boolean chosen = i == selectedIndex;
            Button row = new Button(context);
            row.setText((chosen ? "● " : "  ") + items[i]);
            row.setTextSize(13);
            row.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            row.setPadding(dp(context, 10), dp(context, 8), dp(context, 10), dp(context, 8));
            stylizeButton(row, p, chosen);
            row.setOnClickListener(v -> {
                v.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
                if (ref[0] != null) ref[0].dismiss();
                if (onSelect != null) onSelect.accept(idx);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) lp.topMargin = dp(context, 5);
            lcd.addView(row, lp);
        }
        ScrollView scroll = new ScrollView(context);
        scroll.addView(lcd);
        AlertDialog d = windowDialog(context, p, title, scroll, null, null, null,
            context.getString(R.string.action_close), null, null, null);
        ref[0] = d;
        return d;
    }

    public static AlertDialog showMenu(
        Context context,
        Palette p,
        String title,
        Runnable onBack,
        List<MenuItem> items
    ) {
        return showMenu(context, p, title, onBack, null, items);
    }

    public static AlertDialog showMenu(
        Context context,
        Palette p,
        String title,
        Runnable onBack,
        View topHeader,
        List<MenuItem> items
    ) {
        LinearLayout lcd = new LinearLayout(context);
        lcd.setOrientation(LinearLayout.VERTICAL);
        lcd.setBackground(bevelPanel(context, p, true));
        int pad = dp(context, 6);
        lcd.setPadding(pad, pad, pad, pad);

        if (topHeader != null) {
            LinearLayout.LayoutParams thp = new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT);
            thp.bottomMargin = dp(context, 6);
            lcd.addView(topHeader, thp);
        }

        final AlertDialog[] ref = new AlertDialog[1];
        for (int i = 0; i < items.size(); i++) {
            MenuItem item = items.get(i);
            LinearLayout row = new LinearLayout(context);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(bevelButton(context, p, false));
            row.setPadding(dp(context, 10), dp(context, 10), dp(context, 10), dp(context, 10));
            row.setClickable(true);
            row.setFocusable(true);
        row.setOnClickListener(v -> {
            v.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
            if (ref[0] != null) ref[0].dismiss();
            if (item.onClick != null) item.onClick.run();
        });

            TextView badge = new TextView(context);
            badge.setText(item.badge);
            badge.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            badge.setTextSize(13);
            badge.setTextColor(p.textHighlight);
            badge.setGravity(Gravity.CENTER);
            badge.setBackground(bevelPanel(context, p, true));
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(dp(context, 34), dp(context, 34));
            bp.rightMargin = dp(context, 10);
            row.addView(badge, bp);

            LinearLayout labels = new LinearLayout(context);
            labels.setOrientation(LinearLayout.VERTICAL);
            TextView mainLabel = new TextView(context);
            mainLabel.setText(item.title);
            mainLabel.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            mainLabel.setTextSize(14);
            mainLabel.setTextColor(p.textPrimary);
            mainLabel.setMaxLines(2);
            labels.addView(mainLabel);

            if (!item.subtitle.isEmpty()) {
                TextView sub = new TextView(context);
                sub.setText(item.subtitle);
                sub.setTypeface(Typeface.MONOSPACE);
                sub.setTextSize(11);
                sub.setTextColor(p.textMuted);
                sub.setMaxLines(2);
                sub.setPadding(0, dp(context, 2), 0, 0);
                labels.addView(sub);
            }
            row.addView(labels, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView arrow = new TextView(context);
            arrow.setText("▸");
            arrow.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            arrow.setTextSize(14);
            arrow.setTextColor(p.textHighlight);
            arrow.setPadding(dp(context, 6), 0, 0, 0);
            row.addView(arrow);

            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) rp.topMargin = dp(context, 5);
            lcd.addView(row, rp);
        }

        ScrollView scroll = new ScrollView(context);
        scroll.addView(lcd);

        AlertDialog dialog = windowDialog(
            context,
            p,
            title,
            scroll,
            onBack,
            null,
            null,
            context.getString(R.string.action_close),
            null,
            null,
            null
        );
        ref[0] = dialog;
        return dialog;
    }

    public static AlertDialog showMessageWindow(
        Context context,
        Palette p,
        String title,
        String message,
        Runnable onBack,
        String posText,
        Runnable onPos,
        String neuText,
        Runnable onNeu
    ) {
        return showMessageWindow(context, p, title, message, onBack, posText, onPos, null, null, neuText, onNeu);
    }

    public static AlertDialog showMessageWindow(
        Context context,
        Palette p,
        String title,
        String message,
        Runnable onBack,
        String posText,
        Runnable onPos,
        String negText,
        Runnable onNeg,
        String neuText,
        Runnable onNeu
    ) {
        TextView body = new TextView(context);
        body.setText(message);
        body.setTypeface(Typeface.MONOSPACE);
        body.setTextSize(13);
        body.setLineSpacing(dp(context, 3), 1f);
        body.setTextColor(p.textPrimary);
        body.setBackground(bevelPanel(context, p, true));
        int pad = dp(context, 12);
        body.setPadding(pad, pad, pad, pad);

        ScrollView scroll = new ScrollView(context);
        scroll.addView(body);
        return windowDialog(
            context,
            p,
            title,
            scroll,
            onBack,
            posText,
            onPos,
            negText,
            onNeg,
            neuText,
            onNeu
        );
    }

    private static Button miniTitleButton(Context context, Palette p, String text, Runnable click) {
        Button b = new Button(context);
        b.setText(text);
        b.setTextSize(11);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setPadding(0, 0, 0, 0);
        stylizeButton(b, p, false);
        b.setOnClickListener(v -> click.run());
        return b;
    }

    private static Button footerButton(Context context, Palette p, String text, boolean accent, Runnable click) {
        Button b = new Button(context);
        b.setText(text);
        b.setTextSize(12);
        b.setMinWidth(dp(context, 64));
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setPadding(dp(context, 12), 0, dp(context, 12), 0);
        stylizeButton(b, p, accent);
        b.setOnClickListener(v -> click.run());
        return b;
    }

    private static Drawable bevelRect(int borderPx, int fillColor, int topLeftColor, int bottomRightColor) {
        GradientDrawable br = new GradientDrawable();
        br.setColor(bottomRightColor);
        GradientDrawable tl = new GradientDrawable();
        tl.setColor(topLeftColor);
        GradientDrawable fill = new GradientDrawable();
        fill.setColor(fillColor);
        LayerDrawable layers = new LayerDrawable(new Drawable[]{br, tl, fill});
        layers.setLayerInset(1, 0, 0, borderPx, borderPx);
        layers.setLayerInset(2, borderPx, borderPx, borderPx, borderPx);
        return layers;
    }

    private static final class TitleBarDrawable extends Drawable {
        private final Palette palette;
        private final Paint bgPaint = new Paint();
        private final Paint linePaint = new Paint();
        private final float density;
        private int lastLeft = -1, lastRight = -1;

        TitleBarDrawable(Context context, Palette palette) {
            this.palette = palette;
            this.density = context.getResources().getDisplayMetrics().density;
            this.linePaint.setColor(blend(palette.titleText, palette.titleBarStart, 0.55f));
        }

        @Override
        public void draw(@NonNull Canvas canvas) {
            android.graphics.Rect b = getBounds();
            if (b.width() <= 0 || b.height() <= 0) return;
            if (b.left != lastLeft || b.right != lastRight) {
                lastLeft = b.left;
                lastRight = b.right;
                bgPaint.setShader(new android.graphics.LinearGradient(
                    b.left, 0f, b.right, 0f,
                    palette.titleBarStart, palette.titleBarEnd,
                    android.graphics.Shader.TileMode.CLAMP
                ));
            }
            canvas.drawRect(b, bgPaint);
            float step = Math.max(2f, 3f * density);
            float y = b.top + step;
            while (y < b.bottom - step * 0.5f) {
                canvas.drawLine(b.left + 4f * density, y, b.right - 4f * density, y, linePaint);
                y += step;
            }
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter colorFilter) {}
        @Override public int getOpacity() { return PixelFormat.OPAQUE; }
    }

    private static int ensureOpaque(int color, int fallback) {
        if ((color >>> 24) < 0x80) return fallback;
        return color | 0xff000000;
    }

    private static float luminance(int color) {
        float r = Color.red(color) / 255f;
        float g = Color.green(color) / 255f;
        float b = Color.blue(color) / 255f;
        return 0.2126f * r + 0.7152f * g + 0.0722f * b;
    }

    private static int clampDark(int color, int fallback, float maxLum) {
        int c = ensureOpaque(color, fallback);
        if (luminance(c) <= maxLum) return c;
        return blend(c, 0xff05070a, 0.85f);
    }

    private static int clampTitle(int color) {
        if (luminance(color) <= 0.28f) return color;
        return blend(color, 0xff0c1424, 0.65f);
    }

    private static int ensureReadable(int color, int fallback, float minLum) {
        int c = ensureOpaque(color, fallback);
        float lum = luminance(c);
        if (lum >= minLum) return c;
        float ratio = Math.min(1f, (minLum - lum) / Math.max(0.05f, 1f - lum));
        return blend(c, 0xfff2f8ff, ratio);
    }

    private static int colorDistSq(int a, int b) {
        int dr = Color.red(a) - Color.red(b), dg = Color.green(a) - Color.green(b), db = Color.blue(a) - Color.blue(b);
        return dr * dr + dg * dg + db * db;
    }

    public static int blend(int a, int b, float ratio) {
        float inv = 1f - ratio;
        int r = Math.round(Color.red(a) * inv + Color.red(b) * ratio);
        int g = Math.round(Color.green(a) * inv + Color.green(b) * ratio);
        int bl = Math.round(Color.blue(a) * inv + Color.blue(b) * ratio);
        return Color.rgb(Math.max(0, Math.min(255, r)), Math.max(0, Math.min(255, g)), Math.max(0, Math.min(255, bl)));
    }
}
