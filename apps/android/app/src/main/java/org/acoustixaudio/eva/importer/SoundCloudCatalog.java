package org.acoustixaudio.eva.importer;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Reads track and playlist metadata from public SoundCloud listings. */
public final class SoundCloudCatalog {
    public static final class SearchHit {
        public final ImportTrack track;
        public final String qualityBadge;
        public final String permalinkUrl;

        public SearchHit(ImportTrack track, String qualityBadge, String permalinkUrl) {
            this.track = track;
            this.qualityBadge = qualityBadge;
            this.permalinkUrl = permalinkUrl;
        }
    }

    private static volatile String cachedClientId = "";
    private static volatile long cachedClientIdAt;

    private SoundCloudCatalog() {}

    public static boolean isSoundCloud(String host) {
        if (host == null) return false;
        String h = host.toLowerCase(Locale.ROOT);
        return Arrays.asList("soundcloud.com", "www.soundcloud.com", "m.soundcloud.com", "on.soundcloud.com").contains(h);
    }

    public static ImportCatalog.Plan parseLink(URL initialUrl) throws Exception {
        URL url = resolveShort(initialUrl);
        String html = httpGet(url.toString(), null);
        String hydrationJson = extractHydrationArray(html);
        if (hydrationJson == null) {
            throw new IOException("Could not read this SoundCloud track or playlist page");
        }
        String clientId = findClientId(html);
        JSONArray entries = new JSONArray(hydrationJson);
        for (int i = 0; i < entries.length(); i++) {
            JSONObject entry = entries.optJSONObject(i);
            if (entry == null) continue;
            String kind = entry.optString("hydratable");
            if ("playlist".equals(kind)) {
                JSONObject data = entry.optJSONObject("data");
                if (data != null) return parsePlaylist(data, url.toString(), clientId);
            }
        }
        for (int i = 0; i < entries.length(); i++) {
            JSONObject entry = entries.optJSONObject(i);
            if (entry == null) continue;
            if ("sound".equals(entry.optString("hydratable"))) {
                JSONObject data = entry.optJSONObject("data");
                if (data != null) {
                    ImportCatalog.Plan plan = new ImportCatalog.Plan();
                    ImportTrack track = toTrack(data, 0);
                    plan.source = data.optString("permalink_url", url.toString());
                    plan.title = track.artist.isEmpty() ? track.title : (track.artist + " - " + track.title);
                    plan.tracks.add(track);
                    plan.note = "Track details from SoundCloud";
                    return plan;
                }
            }
        }
        throw new IOException("No SoundCloud track or playlist found at this link");
    }

    private static ImportCatalog.Plan parsePlaylist(JSONObject data, String sourceUrl, String clientId) throws Exception {
        ImportCatalog.Plan plan = new ImportCatalog.Plan();
        plan.source = data.optString("permalink_url", sourceUrl);
        plan.title = data.optString("title", "SoundCloud playlist");
        JSONArray rows = data.optJSONArray("tracks");
        if (rows == null || rows.length() == 0) {
            throw new IOException("This SoundCloud playlist is empty or private");
        }

        List<Long> missingIds = new ArrayList<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            if (!row.has("title") && row.has("id")) {
                missingIds.add(row.optLong("id"));
            }
        }

        java.util.Map<Long, JSONObject> resolvedById = new java.util.HashMap<>();
        if (!missingIds.isEmpty() && !clientId.isEmpty()) {
            for (int off = 0; off < missingIds.size(); off += 45) {
                int end = Math.min(missingIds.size(), off + 45);
                StringBuilder ids = new StringBuilder();
                for (int k = off; k < end; k++) {
                    if (ids.length() > 0) ids.append(',');
                    ids.append(missingIds.get(k));
                }
                try {
                    String api = "https://api-v2.soundcloud.com/tracks?ids=" + URLEncoder.encode(ids.toString(), "UTF-8")
                        + "&client_id=" + URLEncoder.encode(clientId, "UTF-8");
                    JSONArray batch = new JSONArray(httpGet(api, "https://soundcloud.com"));
                    for (int b = 0; b < batch.length(); b++) {
                        JSONObject item = batch.optJSONObject(b);
                        if (item != null && item.has("id")) resolvedById.put(item.optLong("id"), item);
                    }
                } catch (Exception ignored) {}
            }
        }

        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            if (!row.has("title") && row.has("id")) {
                JSONObject resolved = resolvedById.get(row.optLong("id"));
                if (resolved == null) continue;
                row = resolved;
            }
            ImportTrack track = toTrack(row, plan.tracks.size());
            if (track.album.isEmpty() && data.optBoolean("is_album", false)) {
                track.album = plan.title;
            }
            plan.tracks.add(track);
            if (plan.tracks.size() >= ImportText.MAX_TRACKS) break;
        }
        if (plan.tracks.isEmpty()) {
            throw new IOException("No tracks could be read from this SoundCloud playlist");
        }
        plan.note = "Track details from SoundCloud";
        return plan;
    }

    private static ImportTrack toTrack(JSONObject data, int ordinal) {
        JSONObject pub = data.optJSONObject("publisher_metadata");
        JSONObject user = data.optJSONObject("user");
        String rawTitle = data.optString("title", "SoundCloud track").trim();
        String artist = pub != null ? pub.optString("artist", "").trim() : "";
        if (artist.isEmpty() && user != null) {
            artist = user.optString("username", "").trim();
        }
        String album = pub != null ? pub.optString("album_title", "").trim() : "";
        long duration = data.optLong("duration", data.optLong("full_duration", 0));

        // Handle common "Artist - Title" SoundCloud upload names cleanly
        if (rawTitle.contains(" - ") && artist.equalsIgnoreCase(user != null ? user.optString("username", "") : "")) {
            int dash = rawTitle.indexOf(" - ");
            if (dash > 0 && dash + 3 < rawTitle.length()) {
                artist = rawTitle.substring(0, dash).trim();
                rawTitle = rawTitle.substring(dash + 3).trim();
            }
        }

        ImportTrack track = new ImportTrack(rawTitle, artist, duration);
        track.album = album;
        track.ordinal = ordinal;
        String permalink = data.optString("permalink_url", "");
        if (!permalink.isEmpty()) track.sourceId = "soundcloud:" + permalink;
        return track;
    }

    private static boolean isSupportedFormat(JSONObject item) {
        if (item == null) return false;
        String preset = item.optString("preset", "").toLowerCase(java.util.Locale.US);
        JSONObject fmt = item.optJSONObject("format");
        String mime = (fmt != null ? fmt.optString("mime_type", "") : item.optString("format", ""))
            .toLowerCase(java.util.Locale.US);
        return preset.contains("mp3") || preset.contains("aac") || preset.contains("opus") || preset.contains("ogg")
            || mime.contains("mpeg") || mime.contains("mp3") || mime.contains("mp4") || mime.contains("aac")
            || mime.contains("opus") || mime.contains("ogg");
    }

    static boolean isSnipped(JSONObject data) {
        if ("SNIP".equalsIgnoreCase(data.optString("policy"))) return true;
        JSONObject media = data.optJSONObject("media");
        if (media == null) return false;
        JSONArray trans = media.optJSONArray("transcodings");
        if (trans == null || trans.length() == 0) return true;
        for (int i = 0; i < trans.length(); i++) {
            JSONObject item = trans.optJSONObject(i);
            if (item != null && !item.optBoolean("snipped", false) && isSupportedFormat(item)) {
                return false;
            }
        }
        return true;
    }

    /** Returns a readable stream quality badge for a full (non-snipped) SoundCloud track. */
    public static String bestQualityBadge(JSONObject data) {
        if (data == null || isSnipped(data)) return "SC · Preview (30s)";
        JSONObject media = data.optJSONObject("media");
        JSONArray trans = media != null ? media.optJSONArray("transcodings") : null;
        if (trans == null) return "SC";
        List<ChosenTranscoding> choices = chooseTranscodings(trans);
        boolean hasAac160 = false, hasMp3 = false, hasAac = false, hasOgg = false;
        for (ChosenTranscoding c : choices) {
            String preset = c.item.optString("preset", "").toLowerCase(Locale.US);
            if (preset.contains("aac_160")) hasAac160 = true;
            else if (".mp3".equals(c.ext)) hasMp3 = true;
            else if (".m4a".equals(c.ext)) hasAac = true;
            else if (".ogg".equals(c.ext)) hasOgg = true;
        }
        if (hasAac160) return "SC · AAC 160";
        if (hasMp3) return "SC · MP3 128";
        if (hasAac) return "SC · AAC 96";
        if (hasOgg) return "SC · OPUS 64";
        return "SC";
    }

    static List<String> buildSearchQueries(String rawQuery) {
        String clean = (rawQuery == null ? "" : rawQuery)
            .replaceAll("\\|[^\\n]+$", "")
            .replaceAll("(?i)[\\[(](?:hbo|netflix|ost|soundtrack|official[^)\\]]*|hd|4k|lyrics?|audio)[\\])]", " ")
            .replaceAll("\\s+", " ")
            .trim();
        java.util.LinkedHashSet<String> queries = new java.util.LinkedHashSet<>();
        if (!clean.isEmpty()) queries.add(clean);
        if (rawQuery != null && !rawQuery.trim().isEmpty()) queries.add(rawQuery.trim());
        String alt = clean.replaceAll("(?i)\\bopening\\s+(?:sequence|credits|intro)\\b", "theme")
            .replaceAll("\\s+", " ").trim();
        if (!alt.isEmpty() && !alt.equalsIgnoreCase(clean)) queries.add(alt);
        return new ArrayList<>(queries);
    }

    /** Searches SoundCloud public catalog filtering out 30s Go+ previews and returning quality badges. */
    public static List<SearchHit> searchTracks(String rawQuery, int limit) throws Exception {
        String clientId = ensureClientId();
        boolean allowShort = rawQuery != null && rawQuery.toLowerCase(Locale.US).matches(".*\\b(intro|skit|interlude)\\b.*");
        java.util.LinkedHashMap<String, SearchHit> byUrl = new java.util.LinkedHashMap<>();
        List<String> queries = buildSearchQueries(rawQuery);
        for (int qi = 0; qi < queries.size(); qi++) {
            String q = queries.get(qi);
            if (byUrl.size() >= Math.min(limit, 4) && qi > 0) break;
            String url = "https://api-v2.soundcloud.com/search/tracks?q=" + URLEncoder.encode(q, "UTF-8")
                + "&limit=" + Math.max(10, Math.min(20, limit * 2))
                + "&client_id=" + URLEncoder.encode(clientId, "UTF-8");
            JSONObject reply = new JSONObject(httpGet(url, "https://soundcloud.com"));
            JSONArray items = reply.optJSONArray("collection");
            if (items == null) continue;
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.optJSONObject(i);
                if (item == null || isSnipped(item)) continue;
                long dur = item.optLong("duration", item.optLong("full_duration", 0L));
                if (dur > 0 && dur < 32_000L && !allowShort) continue;
                JSONObject media = item.optJSONObject("media");
                JSONArray trans = media != null ? media.optJSONArray("transcodings") : null;
                if (trans == null || chooseTranscodings(trans).isEmpty()) continue;
                ImportTrack track = toTrack(item, byUrl.size());
                String link = item.optString("permalink_url", "");
                if (!byUrl.containsKey(link)) {
                    byUrl.put(link, new SearchHit(track, bestQualityBadge(item), link));
                }
                if (byUrl.size() >= limit) break;
            }
        }
        return new ArrayList<>(byUrl.values());
    }

    private static final class ChosenTranscoding {
        final JSONObject item;
        final String protocol;
        final String ext;
        ChosenTranscoding(JSONObject item, String protocol, String ext) {
            this.item = item;
            this.protocol = protocol;
            this.ext = ext;
        }
    }

    private static List<ChosenTranscoding> chooseTranscodings(JSONArray transcodings) {
        JSONObject progMp3 = null;
        JSONObject hlsAac160 = null;
        JSONObject hlsMp3 = null;
        JSONObject hlsAac = null;
        JSONObject hlsOgg = null;
        JSONObject progOtherAac = null;
        JSONObject progOtherOgg = null;

        for (int i = 0; i < transcodings.length(); i++) {
            JSONObject item = transcodings.optJSONObject(i);
            if (item == null || item.optBoolean("snipped", false)) continue;
            JSONObject fmt = item.optJSONObject("format");
            String proto = fmt != null ? fmt.optString("protocol", "").toLowerCase(java.util.Locale.US) : "";
            String mime = fmt != null ? fmt.optString("mime_type", "").toLowerCase(java.util.Locale.US) : "";
            String preset = item.optString("preset", "").toLowerCase(java.util.Locale.US);
            boolean isMp3 = mime.contains("mpeg") || mime.contains("mp3") || preset.contains("mp3");
            boolean isAac = mime.contains("mp4") || mime.contains("aac") || preset.contains("aac");
            boolean isOgg = mime.contains("ogg") || mime.contains("opus") || preset.contains("opus") || preset.contains("ogg");

            if ("progressive".equals(proto)) {
                if (isMp3 && progMp3 == null) progMp3 = item;
                else if (isAac && progOtherAac == null) progOtherAac = item;
                else if (isOgg && progOtherOgg == null) progOtherOgg = item;
            } else if ("hls".equals(proto)) {
                if (isAac) {
                    if (preset.contains("aac_160") && hlsAac160 == null) hlsAac160 = item;
                    else if (hlsAac == null) hlsAac = item;
                } else if (isMp3 && hlsMp3 == null) {
                    hlsMp3 = item;
                } else if (isOgg && hlsOgg == null) {
                    hlsOgg = item;
                }
            }
        }

        List<ChosenTranscoding> list = new ArrayList<>();
        if (progMp3 != null) list.add(new ChosenTranscoding(progMp3, "progressive", ".mp3"));
        if (hlsAac160 != null) list.add(new ChosenTranscoding(hlsAac160, "hls", ".m4a"));
        if (hlsMp3 != null) list.add(new ChosenTranscoding(hlsMp3, "hls", ".mp3"));
        if (hlsAac != null) list.add(new ChosenTranscoding(hlsAac, "hls", ".m4a"));
        if (progOtherAac != null) list.add(new ChosenTranscoding(progOtherAac, "progressive", ".m4a"));
        if (hlsOgg != null) list.add(new ChosenTranscoding(hlsOgg, "hls", ".ogg"));
        if (progOtherOgg != null) list.add(new ChosenTranscoding(progOtherOgg, "progressive", ".ogg"));
        return list;
    }

    private static String ensureClientId() throws Exception {
        if (!cachedClientId.isEmpty() && System.currentTimeMillis() - cachedClientIdAt < 3600_000L) {
            return cachedClientId;
        }
        String html = httpGet("https://soundcloud.com/discover", null);
        String id = findClientId(html);
        if (id.isEmpty()) throw new IOException("SoundCloud client ID could not be resolved");
        return id;
    }

    static URL resolveShort(URL url) throws Exception {
        for (int i = 0; i < 6; i++) {
            String host = url.getHost().toLowerCase(Locale.ROOT);
            if (!isSoundCloud(host)) throw new IOException("Redirect left SoundCloud");
            if (!host.equals("on.soundcloud.com")) return url;
            HttpURLConnection c = (HttpURLConnection) url.openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(8000);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("User-Agent", "Mozilla/5.0 anAMP/3.7");
            try {
                int code = c.getResponseCode();
                if (code >= 300 && code < 400) {
                    String next = c.getHeaderField("Location");
                    if (next == null) throw new IOException("SoundCloud redirect is empty");
                    url = new URL(url, next);
                } else {
                    return url;
                }
            } finally {
                c.disconnect();
            }
        }
        throw new IOException("Too many SoundCloud redirects");
    }

    static String extractHydrationArray(String html) {
        if (html == null) return null;
        int idx = html.indexOf("__sc_hydration");
        if (idx < 0) return null;
        int start = html.indexOf('[', idx);
        if (start < 0) return null;
        int depth = 0;
        boolean inString = false;
        boolean escape = false;
        for (int i = start; i < html.length(); i++) {
            char ch = html.charAt(i);
            if (escape) { escape = false; continue; }
            if (inString && ch == '\\') { escape = true; continue; }
            if (ch == '"') { inString = !inString; continue; }
            if (!inString) {
                if (ch == '[') depth++;
                else if (ch == ']' && --depth == 0) return html.substring(start, i + 1);
            }
        }
        return null;
    }

    static String findClientId(String html) {
        if (!cachedClientId.isEmpty() && System.currentTimeMillis() - cachedClientIdAt < 3600_000L) {
            return cachedClientId;
        }
        Matcher inline = Pattern.compile("client_id[\"']?\\s*[:=]\\s*[\"']([A-Za-z0-9]{20,40})[\"']").matcher(html);
        if (inline.find()) {
            cachedClientId = inline.group(1);
            cachedClientIdAt = System.currentTimeMillis();
            return cachedClientId;
        }
        Matcher scriptMatcher = Pattern.compile("<script[^>]+src=[\"'](https://a-v2\\.sndcdn\\.com/assets/[^\"']+\\.js)[\"']", Pattern.CASE_INSENSITIVE).matcher(html);
        List<String> scripts = new ArrayList<>();
        while (scriptMatcher.find()) scripts.add(scriptMatcher.group(1));
        for (int i = scripts.size() - 1; i >= Math.max(0, scripts.size() - 6); i--) {
            try {
                String js = httpGet(scripts.get(i), "https://soundcloud.com");
                Matcher m = Pattern.compile("client_id\\s*[:=]\\s*[\"']([A-Za-z0-9]{20,40})[\"']").matcher(js);
                if (m.find()) {
                    cachedClientId = m.group(1);
                    cachedClientIdAt = System.currentTimeMillis();
                    return cachedClientId;
                }
            } catch (Exception ignored) {}
        }
        return "";
    }

    private static String httpGet(String address, String referer) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(address).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(15000);
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36");
        c.setRequestProperty("Accept", "application/json,text/html,*/*");
        c.setRequestProperty("Accept-Language", "en-US,en;q=0.9");
        if (referer != null) c.setRequestProperty("Referer", referer);
        try {
            int code = c.getResponseCode();
            if (code != 200) throw new IOException("SoundCloud returned HTTP " + code);
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (bos.size() + n > 8 * 1024 * 1024) throw new IOException("SoundCloud response too large");
                    bos.write(buf, 0, n);
                }
                return new String(bos.toByteArray(), StandardCharsets.UTF_8);
            }
        } finally {
            c.disconnect();
        }
    }
}
