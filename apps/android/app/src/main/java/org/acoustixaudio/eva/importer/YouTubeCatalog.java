package org.acoustixaudio.eva.importer;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** YouTube search, playlist/album discovery, and phone + YouTube auto-playlist assembly. */
public final class YouTubeCatalog {
    public static final class PlaylistHit {
        public String playlistId = "";
        public String title = "";
        public String author = "";
        public String countText = "";

        public String label() {
            StringBuilder sb = new StringBuilder();
            if (!author.isEmpty()) sb.append(author).append(" — ");
            sb.append(title);
            if (!countText.isEmpty()) sb.append(" · ").append(countText);
            return sb.toString();
        }

        public String url() {
            return "https://www.youtube.com/playlist?list=" + playlistId;
        }
    }

    private YouTubeCatalog() {}

    public static List<ImportTrack> searchTracks(String query, int limit) throws Exception {
        String clean = query == null ? "" : query.trim();
        if (clean.isEmpty()) return new ArrayList<>();
        String html = fetch("https://www.youtube.com/results?search_query=" + ImportWebCatalog.encode(clean) + "&sp=EgIQAQ%253D%253D");
        JSONObject initial = new JSONObject(ImportWebCatalog.extractObject(html, "ytInitialData"));
        return parseTrackResults(initial, limit);
    }

    public static List<PlaylistHit> searchPlaylists(String query, int limit) throws Exception {
        String clean = query == null ? "" : query.trim();
        if (clean.isEmpty()) return new ArrayList<>();
        String html = fetch("https://www.youtube.com/results?search_query=" + ImportWebCatalog.encode(clean) + "&sp=EgIQAw%253D%253D");
        JSONObject initial = new JSONObject(ImportWebCatalog.extractObject(html, "ytInitialData"));
        return parsePlaylistResults(initial, limit);
    }

    public static List<ImportTrack> parseTrackResults(JSONObject initialData, int limit) {
        List<ImportTrack> out = new ArrayList<>();
        if (initialData == null || limit <= 0) return out;
        List<JSONObject> videos = new ArrayList<>();
        List<JSONObject> lockups = new ArrayList<>();
        collectKey(initialData, "videoRenderer", videos, 0, 120);
        collectKey(initialData, "lockupViewModel", lockups, 0, 120);

        Set<String> seenKeys = new HashSet<>();
        for (JSONObject v : videos) {
            if (out.size() >= limit) break;
            String id = v.optString("videoId", "").trim();
            String title = text(v.opt("title")).trim();
            long dur = ImportTrack.duration(text(v.opt("lengthText")));
            if (!id.matches("[A-Za-z0-9_-]{11}") || title.isEmpty() || dur < 15_000L) continue;
            String byline = text(v.opt("ownerText"));
            if (byline.isEmpty()) byline = text(v.opt("shortBylineText"));
            if (byline.isEmpty()) byline = text(v.opt("longBylineText"));
            ImportTrack track = toCleanTrack(title, byline, dur, id);
            String dedup = dedupKey(track);
            if (!seenKeys.add(dedup)) continue;
            track.ordinal = out.size();
            out.add(track);
        }

        for (JSONObject card : lockups) {
            if (out.size() >= limit) break;
            if (!"LOCKUP_CONTENT_TYPE_VIDEO".equals(card.optString("contentType"))) continue;
            String id = card.optString("contentId", "").trim();
            if (!id.matches("[A-Za-z0-9_-]{11}")) continue;
            JSONObject meta = findFirst(card, "lockupMetadataViewModel", 0);
            if (meta == null) continue;
            String title = text(meta.opt("title")).trim();
            String byline = extractLockupByline(meta);
            JSONObject badge = findFirst(card, "thumbnailBadgeViewModel", 0);
            long dur = badge == null ? 0L : ImportTrack.duration(badge.optString("text", ""));
            if (title.isEmpty() || dur < 15_000L) continue;
            ImportTrack track = toCleanTrack(title, byline, dur, id);
            String dedup = dedupKey(track);
            if (!seenKeys.add(dedup)) continue;
            track.ordinal = out.size();
            out.add(track);
        }
        return out;
    }

    public static List<PlaylistHit> parsePlaylistResults(JSONObject initialData, int limit) {
        List<PlaylistHit> out = new ArrayList<>();
        if (initialData == null || limit <= 0) return out;
        List<JSONObject> pls = new ArrayList<>();
        List<JSONObject> lockups = new ArrayList<>();
        collectKey(initialData, "playlistRenderer", pls, 0, 80);
        collectKey(initialData, "lockupViewModel", lockups, 0, 100);

        Set<String> seenIds = new HashSet<>();
        for (JSONObject pl : pls) {
            if (out.size() >= limit) break;
            String pid = pl.optString("playlistId", "").trim();
            String title = text(pl.opt("title")).trim();
            if (pid.isEmpty() || title.isEmpty() || !seenIds.add(pid)) continue;
            PlaylistHit hit = new PlaylistHit();
            hit.playlistId = pid;
            hit.title = title;
            hit.author = cleanChannel(text(pl.opt("shortBylineText")));
            if (hit.author.isEmpty()) hit.author = cleanChannel(text(pl.opt("longBylineText")));
            hit.countText = text(pl.opt("videoCountText"));
            if (hit.countText.isEmpty()) hit.countText = pl.optString("videoCount", "");
            out.add(hit);
        }

        for (JSONObject card : lockups) {
            if (out.size() >= limit) break;
            String type = card.optString("contentType", "");
            String cid = card.optString("contentId", "").trim();
            boolean looksPlaylist = type.contains("PLAYLIST") || type.contains("ALBUM")
                || cid.startsWith("PL") || cid.startsWith("OLAK5uy_");
            if (!looksPlaylist || cid.length() < 10 || !seenIds.add(cid)) continue;
            JSONObject meta = findFirst(card, "lockupMetadataViewModel", 0);
            if (meta == null) continue;
            String title = text(meta.opt("title")).trim();
            if (title.isEmpty()) continue;
            PlaylistHit hit = new PlaylistHit();
            hit.playlistId = cid;
            hit.title = title;
            hit.author = cleanChannel(extractLockupByline(meta));
            JSONObject badge = findFirst(card, "thumbnailBadgeViewModel", 0);
            if (badge != null) hit.countText = badge.optString("text", "");
            out.add(hit);
        }
        return out;
    }

    public static List<ImportTrack> searchLocalLibrary(Context ctx, ImportStore store, String query, int limit) {
        List<ImportTrack> out = new ArrayList<>();
        if (ctx == null || store == null || limit <= 0) return out;
        String normQ = TrackMatcher.normalize(query);
        if (normQ.isEmpty()) return out;
        String[] tokens = normQ.split(" ");
        List<String> reqTokens = new ArrayList<>();
        for (String t : tokens) {
            if (t.length() >= 2) reqTokens.add(t);
        }
        if (reqTokens.isEmpty()) reqTokens.add(normQ);

        List<ImportTrack> library = store.library();
        Map<ImportTrack, Integer> scores = new LinkedHashMap<>();
        for (ImportTrack item : library) {
            if (item.uri.isEmpty()) continue;
            String hay = " " + TrackMatcher.normalize(item.artist + " " + item.title + " " + item.album) + " ";
            int hits = 0;
            for (String tk : reqTokens) {
                if (hay.contains(" " + tk + " ") || hay.contains(tk)) hits++;
            }
            if (hits == reqTokens.size() || (reqTokens.size() > 1 && hits * 2 >= reqTokens.size() + 1)) {
                if (LocalMusicIndex.readable(ctx, item.uri)) {
                    scores.put(item, hits * 100 - Math.abs(hay.length() - normQ.length()));
                }
            }
        }
        List<ImportTrack> sorted = new ArrayList<>(scores.keySet());
        sorted.sort(Comparator.<ImportTrack>comparingInt(scores::get).reversed());
        Set<String> seen = new HashSet<>();
        for (ImportTrack item : sorted) {
            if (out.size() >= limit) break;
            if (!seen.add(dedupKey(item))) continue;
            ImportTrack copy = new ImportTrack(item.title, item.artist, item.duration);
            copy.album = item.album;
            copy.uri = item.uri;
            copy.state = "local";
            copy.disc = item.disc;
            copy.number = item.number;
            copy.qualityBadge = QualityBadge.resolveForTrack(copy);
            copy.ordinal = out.size();
            out.add(copy);
        }
        return out;
    }

    public static ImportCatalog.Plan buildAutoPlaylist(Context ctx, ImportStore store, String titleQuery, int maxTracks) throws Exception {
        String clean = titleQuery == null ? "" : titleQuery.trim();
        ImportCatalog.Plan plan = new ImportCatalog.Plan();
        plan.title = clean.isEmpty() ? "My Playlist" : clean;
        plan.source = "Auto playlist: " + plan.title;
        if (clean.isEmpty()) return plan;

        List<ImportTrack> local = searchLocalLibrary(ctx, store, clean, Math.max(8, maxTracks / 2));
        Set<String> seen = new HashSet<>();
        for (ImportTrack t : local) {
            if (plan.tracks.size() >= maxTracks) break;
            if (seen.add(dedupKey(t))) {
                t.ordinal = plan.tracks.size();
                plan.tracks.add(t);
            }
        }

        List<ImportTrack> yt = new ArrayList<>();
        Exception ytError = null;
        try {
            yt = searchTracks(clean, maxTracks);
        } catch (Exception e) {
            ytError = e;
        }
        for (ImportTrack t : yt) {
            if (plan.tracks.size() >= maxTracks) break;
            if (seen.add(dedupKey(t))) {
                t.ordinal = plan.tracks.size();
                plan.tracks.add(t);
            }
        }
        if (plan.tracks.isEmpty() && ytError != null) {
            throw ytError;
        }
        plan.note = "Phone library (" + local.size() + ") + YouTube search (" + Math.max(0, plan.tracks.size() - local.size()) + ")";
        return plan;
    }

    private static ImportTrack toCleanTrack(String rawTitle, String byline, long dur, String id) {
        ImportTrack track = ImportWebCatalog.videoTrack(rawTitle, byline, dur, id);
        if (track.artist.isEmpty() && byline != null && !byline.trim().isEmpty()) {
            track.artist = cleanChannel(byline);
        }
        track.qualityBadge = "YT · OPUS ~160";
        return track;
    }

    private static String cleanChannel(String name) {
        if (name == null) return "";
        return name.replaceFirst("(?i)\\s*(?:-\\s*topic|vevo|official(?:\\s+channel)?)$", "").trim();
    }

    private static String dedupKey(ImportTrack t) {
        String k = TrackMatcher.normalize(t.artist + " " + TrackMatcher.canonicalTitle(t.title));
        return k.isEmpty() ? t.sourceId : k;
    }

    private static String extractLockupByline(JSONObject meta) {
        JSONObject parts = findFirst(meta, "contentMetadataViewModel", 0);
        if (parts == null) return "";
        JSONArray rows = parts.optJSONArray("metadataRows");
        if (rows == null || rows.length() == 0) return "";
        JSONArray cells = rows.optJSONObject(0) != null ? rows.optJSONObject(0).optJSONArray("metadataParts") : null;
        if (cells == null || cells.length() == 0) return "";
        JSONObject first = cells.optJSONObject(0);
        return first == null ? "" : text(first.opt("text"));
    }

    private static String text(Object o) {
        if (o instanceof String) return (String) o;
        if (!(o instanceof JSONObject)) return "";
        JSONObject v = (JSONObject) o;
        if (v.has("content")) return v.optString("content");
        if (v.has("simpleText")) return v.optString("simpleText");
        JSONArray runs = v.optJSONArray("runs");
        StringBuilder s = new StringBuilder();
        if (runs != null) {
            for (int i = 0; i < runs.length(); i++) {
                JSONObject item = runs.optJSONObject(i);
                if (item != null) s.append(item.optString("text"));
            }
        }
        return s.toString();
    }

    private static JSONObject findFirst(Object value, String key, int depth) {
        List<JSONObject> found = new ArrayList<>(1);
        collectKey(value, key, found, depth, 1);
        return found.isEmpty() ? null : found.get(0);
    }

    private static void collectKey(Object value, String key, List<JSONObject> out, int depth, int max) {
        if (depth > 40 || out.size() >= max || value == null) return;
        if (value instanceof JSONObject) {
            JSONObject obj = (JSONObject) value;
            JSONObject hit = obj.optJSONObject(key);
            if (hit != null) {
                out.add(hit);
                if (out.size() >= max) return;
            }
            Iterator<String> keys = obj.keys();
            while (keys.hasNext() && out.size() < max) {
                String k = keys.next();
                if (!k.equals(key)) collectKey(obj.opt(k), key, out, depth + 1, max);
            }
        } else if (value instanceof JSONArray) {
            JSONArray arr = (JSONArray) value;
            for (int i = 0; i < arr.length() && out.size() < max; i++) {
                collectKey(arr.opt(i), key, out, depth + 1, max);
            }
        }
    }

    private static String fetch(String address) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(address).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(12000);
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/124.0.0.0 Safari/537.36");
        c.setRequestProperty("Accept", "text/html,application/xhtml+xml,*/*");
        c.setRequestProperty("Accept-Language", "en-US,en;q=0.9,ru;q=0.8");
        c.setRequestProperty("Cookie", "CONSENT=YES+cb; SOCS=CAI");
        try {
            int code = c.getResponseCode();
            if (code != 200) throw new IOException("YouTube search returned HTTP " + code);
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (Thread.currentThread().isInterrupted()) throw new IOException("Search cancelled");
                    if (bos.size() + n > ImportText.MAX_BYTES * 2) break;
                    bos.write(buf, 0, n);
                }
                return new String(bos.toByteArray(), StandardCharsets.UTF_8);
            }
        } finally {
            c.disconnect();
        }
    }
}
