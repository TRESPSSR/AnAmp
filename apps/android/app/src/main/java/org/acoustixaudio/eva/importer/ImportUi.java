// SPDX-License-Identifier: GPL-3.0-or-later
package org.acoustixaudio.eva.importer;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.util.function.IntConsumer;
import nl.mattix.alpaca.R;

/** View equivalents of the light and dark mobile settings surfaces. */
final class ImportUi {
    private ImportUi() {}

    static final class Palette {
        final boolean dark;
        final int windowBg, card, control, selected, textPrimary, textMuted, textHighlight, success, error, edge;

        Palette(Context context) {
            dark = (context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
            windowBg = dark ? 0xff18191c : 0xfff7f8fa;
            card = dark ? 0xff23252a : 0xffffffff;
            control = dark ? 0xff2c2e35 : 0xffeceef2;
            selected = dark ? 0xff1e3a5f : 0xffdbeafe;
            textPrimary = dark ? 0xfff2f4f8 : 0xff14161a;
            textMuted = dark ? 0xffb2b8c4 : 0xff585f70;
            textHighlight = dark ? 0xffa7c8ff : 0xff1d56cc;
            success = dark ? 0xff88dfba : 0xff12684e;
            error = dark ? 0xffffb4ab : 0xffb3261e;
            edge = dark ? 0xff383b44 : 0xffd8dde6;
        }
    }

    static int dp(Context context, int v) {
        return Math.round(v * context.getResources().getDisplayMetrics().density);
    }

    static Drawable surface(Context c, int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(c, radius));
        return shape;
    }

    static Drawable panel(Context c, Palette p, boolean inset) {
        return surface(c, inset ? p.card : p.windowBg, 14);
    }

    static Drawable rowBox(Context c, Palette p, boolean selected) {
        return surface(c, selected ? p.selected : p.card, 14);
    }

    static void stylizeButton(Button button, Palette p, boolean accent) {
        button.setAllCaps(false);
        button.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        button.setLetterSpacing(0);
        int[][] states = {{-android.R.attr.state_enabled}, {}};
        button.setTextColor(new ColorStateList(states, new int[]{p.textMuted, accent ? 0xffffffff : p.textHighlight}));
        if (button instanceof MaterialButton) {
            MaterialButton b = (MaterialButton) button;
            b.setCornerRadius(dp(b.getContext(), 24));
            b.setBackgroundTintList(new ColorStateList(states, new int[]{p.control, accent ? 0xff245dd7 : p.selected}));
            b.setInsetTop(dp(b.getContext(), 2));
            b.setInsetBottom(dp(b.getContext(), 2));
            b.setElevation(0);
        }
    }

    static final class Badge extends androidx.appcompat.widget.AppCompatTextView {
        Badge(Context context, Palette p) {
            super(context);
            int x = dp(context, 8), y = dp(context, 3);
            setPadding(x, y, x, y);
            setBackground(surface(context, p.control, 8));
            setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            setTextSize(12);
            setSingleLine();
            setMaxWidth(dp(context, 144));
            setEllipsize(TextUtils.TruncateAt.END);
            setGravity(Gravity.CENTER);
        }
        void setBadge(String text, int color) {
            setText(text);
            setTextColor(color);
            setVisibility(TextUtils.isEmpty(text) ? GONE : VISIBLE);
        }
    }

    static AlertDialog windowDialog(Context c, Palette p, String title, View body, Runnable back,
            String positive, Runnable ok, String negative, Runnable cancel, String neutral, Runnable other) {
        return windowDialogCustom(c, p, title, body, back, positive, true, ok,
            negative, cancel, neutral, true, other, null);
    }

    // A list or scroll view already owns scrolling. Wrap short forms so the keyboard
    // never makes the last field or the dialog's actions unreachable.
    private static boolean scrolls(View view) {
        if (view instanceof ListView || view instanceof ScrollView) return true;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) if (scrolls(group.getChildAt(i))) return true;
        }
        return false;
    }

    static AlertDialog windowDialogCustom(Context c, Palette p, String title, View body, Runnable back,
            String positive, boolean dismissOk, Runnable ok, String negative, Runnable cancel,
            String neutral, boolean dismissOther, Runnable other, Button[] buttons) {
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(c).setTitle(title);
        if (positive != null) builder.setPositiveButton(positive, null);
        if (negative != null) builder.setNegativeButton(negative, null);
        if (neutral != null) builder.setNeutralButton(neutral, null);
        if (body != null) {
            View content = body;
            if (!scrolls(body)) {
                ScrollView scroll = new ScrollView(c);
                scroll.addView(body);
                content = scroll;
            }
            int x = dp(c, 12), y = dp(c, 8);
            content.setPadding(content.getPaddingLeft()+x, content.getPaddingTop()+y,
                content.getPaddingRight()+x, content.getPaddingBottom()+y);
            builder.setView(content);
        }
        builder.setOnCancelListener(d -> { if (back != null) back.run(); });
        AlertDialog dialog = builder.show();
        bind(dialog, AlertDialog.BUTTON_POSITIVE, 0, buttons, dismissOk, ok);
        bind(dialog, AlertDialog.BUTTON_NEGATIVE, 1, buttons, true, cancel);
        bind(dialog, AlertDialog.BUTTON_NEUTRAL, 2, buttons, dismissOther, other);
        return dialog;
    }

    private static void bind(AlertDialog dialog, int which, int slot, Button[] out, boolean dismiss, Runnable action) {
        Button button = dialog.getButton(which);
        if (button == null) return;
        if (out != null && out.length > slot) out[slot] = button;
        button.setOnClickListener(v -> {
            if (dismiss) dialog.dismiss();
            if (action != null) action.run();
        });
    }

    static AlertDialog showSingleChoiceWindow(Context c, Palette p, String title, String[] items,
            int selected, IntConsumer choose) {
        return new MaterialAlertDialogBuilder(c).setTitle(title)
            .setSingleChoiceItems(items, selected, (dialog, index) -> {
                dialog.dismiss();
                choose.accept(index);
            }).setNegativeButton(R.string.action_cancel, null).show();
    }

    static AlertDialog showMessageWindow(Context c, Palette p, String title, String message, Runnable back,
            String positive, Runnable ok, String neutral, Runnable other) {
        return showMessageWindow(c, p, title, message, back, positive, ok, null, null, neutral, other);
    }

    static AlertDialog showMessageWindow(Context c, Palette p, String title, String message, Runnable back,
            String positive, Runnable ok, String negative, Runnable cancel, String neutral, Runnable other) {
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(c).setTitle(title).setMessage(message);
        if (positive != null) builder.setPositiveButton(positive, (d, w) -> { if (ok != null) ok.run(); });
        if (negative != null) builder.setNegativeButton(negative, (d, w) -> { if (cancel != null) cancel.run(); });
        if (neutral != null) builder.setNeutralButton(neutral, (d, w) -> { if (other != null) other.run(); });
        if (back != null) builder.setOnCancelListener(d -> back.run());
        return builder.show();
    }
}
