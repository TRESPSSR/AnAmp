package org.acoustixaudio.eva.importer;

import org.json.*;
import java.io.IOException;
import java.net.URL;
import java.net.URLEncoder;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Lightweight public playlist/album metadata scrapers for Apple Music, Yandex Music, Bandcamp, Tidal & playlist files. */
public final class ImportExtraCatalogs {
    private ImportExtraCatalogs() {}

    public static boolean isAppleMusic(String host) {
        if (host == null) return false;
        String h = host.toLowerCase(Locale.ROOT);
        return h.equals("music.apple.com") || h.equals("itunes.apple.com") || h.equals("geo.music.apple.com");
    }

    public static boolean isYandexMusic(String host) {
        if (host == null) return false;
        String h = host.toLowerCase(Locale.ROOT);
        return h.equals("music.yandex.ru") || h.equals("music.yandex.com")
            || h.equals("music.yandex.by") || h.equals("music.yandex.kz") || h.equals("music.yandex.uz");
    }

    public static boolean isBandcamp(String host) {
        if (host == null) return false;
        String h = host.toLowerCase(Locale.ROOT);
        return h.equals("bandcamp.com") || h.endsWith(".bandcamp.com");
    }

    public static boolean isTidal(String host) {
        if (host == null) return false;
        String h = host.toLowerCase(Locale.ROOT);
        return h.equals("tidal.com") || h.equals("www.tidal.com")
            || h.equals("listen.tidal.com") || h.equals("embed.tidal.com");
    }

    public static boolean isPlaylistFileUrl(URL url) {
        if (url == null || url.getPath() == null) return false;
        String p = url.getPath().toLowerCase(Locale.ROOT);
        return p.endsWith(".m3u") || p.endsWith(".m3u8") || p.endsWith(".pls")
            || p.endsWith(".xspf") || p.endsWith(".csv") || p.endsWith(".tsv") || p.endsWith(".cue");
    }

    public static ImportCatalog.Plan remotePlaylistFile(URL url) throws Exception {
        String text = ImportCatalog.get(url.toString());
        String name = url.getPath();
        if (name == null || name.isEmpty()) name = "playlist.m3u";
        int slash = name.lastIndexOf('/');
        if (slash >= 0) name = name.substring(slash + 1);
        ImportCatalog.Plan plan = ImportCatalog.file(name, text);
        plan.source = url.toString();
        for (ImportTrack t : plan.tracks) t.uri = "";
        return plan;
    }

    public static ImportCatalog.Plan appleMusic(URL url) throws Exception {
        String path = url.getPath() == null ? "" : url.getPath();
        Matcher albumMatch = Pattern.compile("/(?:[a-z]{2}/)?(?:album|song)/[^/]+/(\\d+)", Pattern.CASE_INSENSITIVE).matcher(path);
        if (albumMatch.find()) {
            String albumId = albumMatch.group(1);
            try {
                String json = ImportCatalog.get("https://itunes.apple.com/lookup?id=" + albumId + "&entity=song&limit=200");
                ImportCatalog.Plan plan = parseItunesLookup(json, url.toString());
                if (!plan.tracks.isEmpty()) return plan;
            } catch (Exception ignored) {}
        }
        String html = ImportCatalog.get(url.toString());
        ImportCatalog.Plan plan = parseAppleHtml(html, url.toString());
        if (plan.tracks.isEmpty()) {
            throw new IOException("Apple Music did not expose public tracks for this link. Try exporting to CSV via TuneMyMusic / Soundiiz.");
        }
        return plan;
    }

    public static ImportCatalog.Plan parseItunesLookup(String json, String source) throws Exception {
        JSONObject root = new JSONObject(json);
        JSONArray results = root.optJSONArray("results");
        ImportCatalog.Plan plan = new ImportCatalog.Plan();
        plan.source = source;
        if (results == null) return plan;
        for (int i = 0; i < results.length(); i++) {
            JSONObject row = results.optJSONObject(i);
            if (row == null) continue;
            String wrapper = row.optString("wrapperType", "");
            if ("collection".equals(wrapper)) {
                plan.title = row.optString("collectionName", plan.title);
                continue;
            }
            if (!"track".equals(wrapper) && !"song".equals(row.optString("kind"))) continue;
            String title = row.optString("trackName", "").trim();
            String artist = row.optString("artistName", "").trim();
            String album = row.optString("collectionName", "");
            long dur = Math.max(0L, row.optLong("trackTimeMillis"));
            if (title.isEmpty()) continue;
            ImportTrack t = new ImportTrack(title, artist, dur);
            t.album = album;
            t.number = row.optInt("trackNumber");
            t.disc = row.optInt("discNumber");
            t.sourceId = "apple:" + row.optString("trackId");
            t.ordinal = plan.tracks.size();
            plan.tracks.add(t);
            if (plan.tracks.size() > ImportText.MAX_TRACKS) throw new IOException("Playlist has more than 10,000 songs");
        }
        plan.note = "Imported via Apple Music / iTunes public metadata.";
        return plan;
    }

    public static ImportCatalog.Plan parseAppleHtml(String html, String source) throws Exception {
        ImportCatalog.Plan plan = new ImportCatalog.Plan();
        plan.source = source;
        Matcher ogTitle = Pattern.compile("<meta[^>]+(?:property|name)=[\"']og:title[\"'][^>]+content=[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE).matcher(html);
        if (ogTitle.find()) {
            plan.title = ImportWebCatalog.entities(ogTitle.group(1))
                .replaceFirst("\\s+(?:on|en|в|auf|sur)\\s+Apple Music.*$", "").trim();
        }
        Matcher m = Pattern.compile("<script[^>]+id=[\"']serialized-server-data[\"'][^>]*>(.*?)</script>", Pattern.DOTALL).matcher(html);
        if (!m.find()) return plan;
        Object root = new JSONTokener(m.group(1)).nextValue();
        List<JSONObject> lockups = new ArrayList<>();
        collectAppleTracks(root, lockups, 0);
        Set<String> seen = new HashSet<>();
        for (JSONObject row : lockups) {
            String title = row.optString("title", "").trim();
            if (title.isEmpty()) continue;
            String artist = row.optString("artistName", "").trim();
            if (artist.isEmpty()) {
                JSONArray subs = row.optJSONArray("subtitleLinks");
                if (subs != null && subs.length() > 0) artist = subs.optJSONObject(0) != null ? subs.optJSONObject(0).optString("title", "").trim() : "";
            }
            String album = "";
            JSONArray tert = row.optJSONArray("tertiaryLinks");
            if (tert != null && tert.length() > 0 && tert.optJSONObject(0) != null) {
                album = tert.optJSONObject(0).optString("title", "").trim();
            }
            long dur = Math.max(0L, row.optLong("duration"));
            String id = row.optString("id", title + "\0" + artist + "\0" + dur);
            if (!seen.add(id)) continue;
            ImportTrack t = new ImportTrack(title, artist, dur);
            t.album = album;
            t.number = row.optInt("trackNumber");
            t.sourceId = "apple:" + id;
            t.ordinal = plan.tracks.size();
            plan.tracks.add(t);
            if (plan.tracks.size() > ImportText.MAX_TRACKS) throw new IOException("Playlist has more than 10,000 songs");
        }
        plan.note = "Imported from Apple Music public listing.";
        return plan;
    }

    private static void collectAppleTracks(Object node, List<JSONObject> out, int depth) {
        if (depth > 40 || out.size() > ImportText.MAX_TRACKS || node == null) return;
        if (node instanceof JSONObject) {
            JSONObject obj = (JSONObject) node;
            if (obj.has("title") && obj.optLong("duration", -1L) > 0L
                && (obj.has("artistName") || obj.has("subtitleLinks"))) {
                out.add(obj);
                return;
            }
            Iterator<String> keys = obj.keys();
            while (keys.hasNext()) collectAppleTracks(obj.opt(keys.next()), out, depth + 1);
        } else if (node instanceof JSONArray) {
            JSONArray arr = (JSONArray) node;
            for (int i = 0; i < arr.length(); i++) collectAppleTracks(arr.opt(i), out, depth + 1);
        }
    }

    public static ImportCatalog.Plan yandexMusic(URL url) throws Exception {
        String path = url.getPath() == null ? "" : url.getPath();
        Matcher trackM = Pattern.compile("/album/\\d+/track/(\\d+)|/track/(\\d+)").matcher(path);
        if (trackM.find()) {
            String tid = trackM.group(1) != null ? trackM.group(1) : trackM.group(2);
            String raw = ImportCatalog.get("https://api.music.yandex.net/tracks/" + tid);
            return parseYandexTracksResponse(raw, url.toString());
        }
        Matcher albumM = Pattern.compile("/album/(\\d+)").matcher(path);
        if (albumM.find()) {
            String raw = ImportCatalog.get("https://api.music.yandex.net/albums/" + albumM.group(1) + "/with-tracks");
            return parseYandexAlbumResponse(raw, url.toString());
        }
        Matcher userPlM = Pattern.compile("/users/([^/]+)/playlists/(\\d+)").matcher(path);
        if (userPlM.find()) {
            String owner = URLEncoder.encode(userPlM.group(1), "UTF-8");
            String kind = userPlM.group(2);
            String raw = ImportCatalog.get("https://api.music.yandex.net/users/" + owner + "/playlists/" + kind);
            return parseYandexPlaylistResponse(raw, url.toString());
        }
        Matcher uuidPlM = Pattern.compile("/playlists/([A-Za-z0-9._-]+)").matcher(path);
        if (uuidPlM.find()) {
            String pid = URLEncoder.encode(uuidPlM.group(1), "UTF-8");
            String raw = ImportCatalog.get("https://api.music.yandex.net/playlists/" + pid);
            return parseYandexPlaylistResponse(raw, url.toString());
        }
        throw new IOException("Choose a Yandex Music album, playlist, or track link");
    }

    public static ImportCatalog.Plan parseYandexAlbumResponse(String raw, String source) throws Exception {
        JSONObject res = unwrapYandexResultObject(raw);
        ImportCatalog.Plan plan = new ImportCatalog.Plan();
        plan.source = source;
        plan.title = res.optString("title", "Yandex Music Album");
        String albumArtist = yandexArtists(res.optJSONArray("artists"));
        JSONArray volumes = res.optJSONArray("volumes");
        if (volumes != null) {
            for (int v = 0; v < volumes.length(); v++) {
                JSONArray tracks = volumes.optJSONArray(v);
                if (tracks == null) continue;
                for (int i = 0; i < tracks.length(); i++) {
                    ImportTrack t = yandexTrack(tracks.optJSONObject(i), plan.title, albumArtist, res.optString("id"));
                    if (t != null) {
                        t.disc = v + 1;
                        t.number = i + 1;
                        t.ordinal = plan.tracks.size();
                        plan.tracks.add(t);
                    }
                }
            }
        }
        if (plan.tracks.isEmpty()) throw new IOException("No tracks found in Yandex Music album.");
        plan.note = "Imported from Yandex Music public API.";
        return plan;
    }

    public static ImportCatalog.Plan parseYandexPlaylistResponse(String raw, String source) throws Exception {
        JSONObject res = unwrapYandexResultObject(raw);
        ImportCatalog.Plan plan = new ImportCatalog.Plan();
        plan.source = source;
        plan.title = res.optString("title", "Yandex Music Playlist");
        JSONArray rows = res.optJSONArray("tracks");
        if (rows != null) {
            for (int i = 0; i < rows.length(); i++) {
                JSONObject item = rows.optJSONObject(i);
                if (item == null) continue;
                JSONObject tr = item.optJSONObject("track");
                if (tr == null) tr = item;
                ImportTrack t = yandexTrack(tr, "", "", "");
                if (t != null) {
                    t.ordinal = plan.tracks.size();
                    plan.tracks.add(t);
                    if (plan.tracks.size() > ImportText.MAX_TRACKS) throw new IOException("Playlist has more than 10,000 songs");
                }
            }
        }
        if (plan.tracks.isEmpty()) throw new IOException("No public tracks exposed in this Yandex Music playlist.");
        plan.note = "Imported from Yandex Music public playlist.";
        return plan;
    }

    public static ImportCatalog.Plan parseYandexTracksResponse(String raw, String source) throws Exception {
        if (!raw.trim().startsWith("{")) throw new IOException("Yandex Music returned a challenge page. Use CSV export if blocked.");
        JSONObject root = new JSONObject(raw);
        JSONArray list = root.optJSONArray("result");
        ImportCatalog.Plan plan = new ImportCatalog.Plan();
        plan.source = source;
        if (list != null && list.length() > 0) {
            ImportTrack t = yandexTrack(list.optJSONObject(0), "", "", yandexAlbumFromLink(source));
            if (t != null) {
                plan.title = t.artist.isEmpty() ? t.title : t.artist + " — " + t.title;
                plan.tracks.add(t);
            }
        }
        if (plan.tracks.isEmpty()) throw new IOException("Yandex Music track could not be read.");
        return plan;
    }

    private static JSONObject unwrapYandexResultObject(String raw) throws IOException {
        if (raw == null || !raw.trim().startsWith("{")) {
            throw new IOException("Yandex Music blocked public scraping or returned captcha. Try CSV export.");
        }
        try {
            JSONObject root = new JSONObject(raw);
            JSONObject res = root.optJSONObject("result");
            if (res == null) throw new IOException("This Yandex Music link is private or unavailable.");
            return res;
        } catch (JSONException e) {
            throw new IOException("Yandex Music response could not be parsed.", e);
        }
    }

    private static String yandexAlbumFromLink(String source) {
        Matcher album = Pattern.compile("/album/([0-9]+)(?:/|$)").matcher(source);
        return album.find() ? album.group(1) : "";
    }

    public static List<ImportTrack> searchYandexTracks(String query) throws Exception {
        String address = "https://api.music.yandex.net/search?type=track&page=0&text="
            + URLEncoder.encode(query, "UTF-8");
        JSONObject result = new JSONObject(ImportCatalog.get(address)).getJSONObject("result");
        JSONObject tracks = result.optJSONObject("tracks");
        JSONArray rows = tracks == null ? null : tracks.optJSONArray("results");
        List<ImportTrack> out = new ArrayList<>();
        for (int i = 0; rows != null && i < rows.length(); i++) {
            ImportTrack row = yandexTrack(rows.optJSONObject(i), "", "", "");
            if (row != null) out.add(row);
        }
        return out;
    }

    private static ImportTrack yandexTrack(JSONObject tr, String fallbackAlbum, String fallbackArtist, String fallbackAlbumId) {
        if (tr == null) return null;
        String title = tr.optString("title", "").trim();
        String ver = tr.optString("version", "").trim();
        if (!ver.isEmpty() && !title.toLowerCase(Locale.ROOT).contains(ver.toLowerCase(Locale.ROOT))) {
            title = title + " (" + ver + ")";
        }
        if (title.isEmpty()) return null;
        String artist = yandexArtists(tr.optJSONArray("artists"));
        if (artist.isEmpty()) artist = fallbackArtist;
        long dur = Math.max(0L, tr.optLong("durationMs"));
        ImportTrack t = new ImportTrack(title, artist, dur);
        JSONArray albums = tr.optJSONArray("albums");
        String albumId = fallbackAlbumId;
        if (albums != null && albums.length() > 0 && albums.optJSONObject(0) != null) {
            t.album = albums.optJSONObject(0).optString("title", fallbackAlbum);
            albumId = albums.optJSONObject(0).optString("id", fallbackAlbumId);
        } else {
            t.album = fallbackAlbum;
        }
        String trackId = tr.optString("id");
        t.sourceId = "yandex:" + trackId + (albumId.matches("[0-9]+") ? ":" + albumId : "");
        return t;
    }

    private static String yandexArtists(JSONArray arr) {
        if (arr == null || arr.length() == 0) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject a = arr.optJSONObject(i);
            if (a == null) continue;
            String n = a.optString("name", "").trim();
            if (n.isEmpty()) continue;
            if (sb.length() > 0) sb.append(", ");
            sb.append(n);
        }
        return sb.toString();
    }

    public static ImportCatalog.Plan bandcamp(URL url) throws Exception {
        String html = ImportCatalog.get(url.toString());
        ImportCatalog.Plan plan = parseBandcampHtml(html, url.toString());
        if (plan.tracks.isEmpty()) throw new IOException("No public Bandcamp tracks found at this URL.");
        return plan;
    }

    public static ImportCatalog.Plan parseBandcampHtml(String html, String source) throws Exception {
        ImportCatalog.Plan plan = new ImportCatalog.Plan();
        plan.source = source;
        Matcher m = Pattern.compile("data-tralbum=[\"']([^\"']+)[\"']", Pattern.DOTALL).matcher(html);
        if (!m.find()) return plan;
        String jsonStr = ImportWebCatalog.entities(m.group(1));
        JSONObject tralbum = new JSONObject(jsonStr);
        String artist = tralbum.optString("artist", "").trim();
        JSONObject cur = tralbum.optJSONObject("current");
        if (cur != null) plan.title = cur.optString("title", plan.title).trim();
        JSONArray trackinfo = tralbum.optJSONArray("trackinfo");
        if (trackinfo != null) {
            for (int i = 0; i < trackinfo.length(); i++) {
                JSONObject row = trackinfo.optJSONObject(i);
                if (row == null) continue;
                String title = row.optString("title", "").trim();
                if (title.isEmpty()) continue;
                String trArtist = row.optString("artist", "").trim();
                if (trArtist.isEmpty()) trArtist = artist;
                long dur = Math.round(Math.max(0.0, row.optDouble("duration", 0.0)) * 1000.0);
                ImportTrack t = new ImportTrack(title, trArtist, dur);
                t.album = plan.title;
                t.number = row.optInt("track_num", i + 1);
                t.sourceId = "bandcamp:" + row.optString("track_id", Integer.toString(i));
                t.ordinal = plan.tracks.size();
                plan.tracks.add(t);
            }
        }
        plan.note = "Imported from Bandcamp album/track metadata.";
        return plan;
    }

    public static ImportCatalog.Plan tidal(URL url) throws Exception {
        String path = url.getPath() == null ? "" : url.getPath();
        Matcher m = Pattern.compile("/(?:browse/)?(playlist|album|track)/([A-Za-z0-9-]+)").matcher(path);
        if (!m.find()) throw new IOException("Choose a Tidal album, playlist, or track link.");
        String type = m.group(1), id = m.group(2);
        String embedUrl = "https://embed.tidal.com/" + type + "s/" + id;
        String html = ImportCatalog.get(embedUrl);
        ImportCatalog.Plan plan = parseTidalHtml(html, "https://tidal.com/" + type + "/" + id);
        if (plan.tracks.isEmpty()) {
            throw new IOException("Tidal did not expose public tracks for this link. Try a CSV export instead.");
        }
        return plan;
    }

    public static ImportCatalog.Plan parseTidalHtml(String html, String source) {
        ImportCatalog.Plan plan = new ImportCatalog.Plan();
        plan.source = source;
        Matcher og = Pattern.compile("<meta[^>]+(?:property|name)=[\"']og:title[\"'][^>]+content=[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE).matcher(html);
        if (og.find()) plan.title = ImportWebCatalog.entities(og.group(1)).trim();
        Matcher jsonMatch = Pattern.compile("<script[^>]+id=[\"']__NEXT_DATA__[\"'][^>]*>(.*?)</script>", Pattern.DOTALL).matcher(html);
        if (jsonMatch.find()) {
            try {
                Object root = new JSONTokener(jsonMatch.group(1)).nextValue();
                List<JSONObject> items = new ArrayList<>();
                collectTidalTracks(root, items, 0);
                Set<String> seen = new HashSet<>();
                for (JSONObject row : items) {
                    String title = row.optString("title", "").trim();
                    if (title.isEmpty()) continue;
                    String artist = "";
                    JSONObject artistObj = row.optJSONObject("artist");
                    if (artistObj != null) artist = artistObj.optString("name", "");
                    JSONArray artists = row.optJSONArray("artists");
                    if (artist.isEmpty() && artists != null && artists.length() > 0 && artists.optJSONObject(0) != null) {
                        artist = artists.optJSONObject(0).optString("name", "");
                    }
                    long dur = Math.max(0L, row.optLong("duration") * 1000L);
                    String id = row.optString("id", title + "\0" + artist);
                    if (!seen.add(id)) continue;
                    ImportTrack t = new ImportTrack(title, artist, dur);
                    JSONObject alb = row.optJSONObject("album");
                    if (alb != null) t.album = alb.optString("title", "");
                    t.sourceId = "tidal:" + id;
                    t.ordinal = plan.tracks.size();
                    plan.tracks.add(t);
                }
            } catch (Exception ignored) {}
        }
        plan.note = "Imported from Tidal public embed listing.";
        return plan;
    }

    private static void collectTidalTracks(Object node, List<JSONObject> out, int depth) {
        if (depth > 35 || out.size() > ImportText.MAX_TRACKS || node == null) return;
        if (node instanceof JSONObject) {
            JSONObject obj = (JSONObject) node;
            if (obj.has("title") && obj.has("duration") && (obj.has("artist") || obj.has("artists"))) {
                out.add(obj);
                return;
            }
            Iterator<String> keys = obj.keys();
            while (keys.hasNext()) collectTidalTracks(obj.opt(keys.next()), out, depth + 1);
        } else if (node instanceof JSONArray) {
            JSONArray arr = (JSONArray) node;
            for (int i = 0; i < arr.length(); i++) collectTidalTracks(arr.opt(i), out, depth + 1);
        }
    }
}
