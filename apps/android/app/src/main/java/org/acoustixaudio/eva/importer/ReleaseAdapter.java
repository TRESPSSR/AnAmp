package org.acoustixaudio.eva.importer;

import android.content.Context;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import org.acoustixaudio.eva.ClassicUi;
import org.json.JSONObject;
import java.util.*;

/** Only visible release cards are allocated; detailed paths remain available for comparison. */
final class ReleaseAdapter extends BaseAdapter {
    private final Context context;
    private final List<JSONObject> files;
    private final int[] selected;
    private final boolean folders;
    private final ClassicUi.Palette palette;

    ReleaseAdapter(Context context, List<JSONObject> files, int[] selected, boolean folders) {
        this.context = context;
        this.files = files;
        this.selected = selected;
        this.folders = folders;
        this.palette = ClassicUi.fromPrefs(context);
    }

    @Override public int getCount() { return files.size(); }
    @Override public JSONObject getItem(int position) { return files.get(position); }
    @Override public long getItemId(int position) { return position; }

    private int dp(int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    private TextView line(String text, int size, int color, int lines) {
        TextView view = new TextView(context);
        view.setText(text);
        view.setTextSize(size);
        view.setTypeface(Typeface.MONOSPACE);
        view.setTextColor(color);
        view.setMaxLines(lines);
        view.setEllipsize(TextUtils.TruncateAt.END);
        view.setPadding(0, dp(2), 0, dp(2));
        return view;
    }

    @Override public View getView(int position, View recycled, ViewGroup parent) {
        LinearLayout outer = recycled instanceof LinearLayout ? (LinearLayout) recycled : new LinearLayout(context);
        outer.removeAllViews();
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setPadding(dp(12), dp(4), dp(12), dp(4));

        boolean chosen = selected != null && selected[0] == position;
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(10), dp(8), dp(10), dp(8));
        card.setBackground(ClassicUi.rowBox(context, palette, chosen));
        outer.addView(card, new LinearLayout.LayoutParams(-1, -2));

        JSONObject file = files.get(position);
        String path = file.optString("path").replace('\\', '/');
        String folder = folders ? file.optString("folder") : ImportCandidates.folder(path);
        int split = path.lastIndexOf('/');
        String name = folders ? file.optString("artist") + " — " + file.optString("album") : path.substring(split + 1);

        TextView title = line((selected == null ? "" : chosen ? "■  " : "□  ") + name, 14, chosen ? palette.textHighlight : palette.textPrimary, 2);
        title.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        card.addView(title);

        String format = folders ? file.optString("format") : ImportCandidates.extension(path).toUpperCase(Locale.ROOT);
        String badgeText = folders ? ("SLSK · " + format) : QualityBadge.fromSoulseekCandidate(file);
        LinearLayout metaRow = new LinearLayout(context);
        metaRow.setOrientation(LinearLayout.HORIZONTAL);
        metaRow.setBaselineAligned(false);
        metaRow.setGravity(Gravity.CENTER_VERTICAL);
        metaRow.setPadding(0, dp(3), 0, dp(2));
        ClassicUi.PixelBadgeView pxBadge = ClassicUi.createPixelBadge(context, palette);
        pxBadge.setBadge(badgeText, palette.ledGreen);
        LinearLayout.LayoutParams bdp = new LinearLayout.LayoutParams(-2, -2);
        bdp.rightMargin = dp(6);
        metaRow.addView(pxBadge, bdp);
        String details = folders
            ? (file.has("label") ? file.optString("label") : file.optInt("count") + " / " + file.optInt("total") + " songs matched")
            : ((file.optLong("duration") > 0 ? ImportCandidates.duration(file.optLong("duration")) + " · " : "")
                + ImportCandidates.bytes(file.optLong("size")));
        TextView detailView = line(details, 11, palette.textHighlight, 1);
        detailView.setPadding(0, 0, 0, 0);
        metaRow.addView(detailView, new LinearLayout.LayoutParams(0, -2, 1f));
        card.addView(metaRow, new LinearLayout.LayoutParams(-1, -2));

        String clean = folder.replace('\\', '/');
        String leaf = clean.substring(clean.lastIndexOf('/') + 1);
        if (!leaf.isEmpty()) {
            TextView album = line("Folder: " + leaf, 12, palette.textPrimary, 2);
            album.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            card.addView(album);
        }
        String peer = "Peer: " + file.optString("user") + " · " + (file.optInt("slots") > 0 ? "Free slot" : "No free slot");
        if (file.optLong("speed") > 0) peer += " · " + ImportCandidates.bytes(file.optLong("speed")) + "/s";
        card.addView(line(peer, 11, palette.textMuted, 2));

        if (!clean.isEmpty()) {
            TextView full = line(clean, 10, palette.textMuted, 1);
            full.setEllipsize(TextUtils.TruncateAt.START);
            card.addView(full);
        }
        String warning = file.optString("warning");
        if (!warning.isEmpty()) card.addView(line("⚠ " + warning, 11, 0xffffd0a5, 4));
        return outer;
    }
}
