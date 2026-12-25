package org.acoustixaudio.eva.importer;

import org.json.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.*;

/** Public track metadata only. Never reads stream manifests, audio URLs or service tokens. */
public final class ImportWebCatalog {
    public static final class VkSignInRequired extends IOException {public final String source;public VkSignInRequired(String source){super("VK did not expose this playlist. Open VK, sign in if needed, then import its visible tracklist.");this.source=source;}}
    public static boolean isVk(String host){return Arrays.asList("vk.com","www.vk.com","m.vk.com","music.vk.com","vk.ru","www.vk.ru","m.vk.ru","music.vk.ru").contains(host.toLowerCase(Locale.ROOT));}
    private static final String YTM_VERSION = "1.20241118.01.00";

    public static ImportCatalog.Plan youtube(URL url)throws Exception {
        String host = url.getHost() == null ? "" : url.getHost().toLowerCase(Locale.ROOT);
        String path = url.getPath() == null ? "" : url.getPath();
        Map<String,String> query=query(url);
        String browseId = "";
        Matcher bm = Pattern.compile("/browse/(MPREb_[A-Za-z0-9_-]+|VL[A-Za-z0-9_-]+)").matcher(path);
        if (bm.find()) browseId = bm.group(1);

        String id=query.get("list");
        if (id == null && browseId.startsWith("VL")) id = browseId.substring(2);
        if (id != null && id.startsWith("VL") && id.length() > 12) id = id.substring(2);
        String video=host.equals("youtu.be")?path.replaceFirst("^/",""):query.get("v");
        if(video==null&&path.startsWith("/shorts/"))video=path.substring(8);

        if(id==null&&browseId.isEmpty()){
            if(video==null||!video.matches("[A-Za-z0-9_-]{11}"))throw new IOException("Choose a YouTube / YouTube Music song, album, or public playlist link");
            JSONObject metadata=new JSONObject(ImportCatalog.get("https://www.youtube.com/oembed?format=json&url="+encode("https://www.youtube.com/watch?v="+video)));ImportCatalog.Plan plan=new ImportCatalog.Plan();plan.source="https://www.youtube.com/watch?v="+video;plan.title=metadata.optString("title","YouTube song");ImportTrack track=videoTrack(plan.title,metadata.optString("author_name"),0,video);plan.tracks.add(track);plan.note="YouTube titles may need editing before matching a song. No YouTube audio is downloaded.";return plan;
        }

        boolean preferMusic = host.equals("music.youtube.com")
            || browseId.startsWith("MPREb_")
            || (id != null && (id.startsWith("RDCLAK5uy_") || id.startsWith("OLAK5uy_") || id.startsWith("RDAMVM") || id.startsWith("RDEM")));

        if (preferMusic) {
            try {
                if (browseId.startsWith("MPREb_")) {
                    ImportCatalog.Plan p = youtubeMusicBrowse(browseId, url.toString());
                    if (!p.tracks.isEmpty()) return p;
                } else if (id != null && (id.startsWith("RDAM") || id.startsWith("RDEM") || (id.startsWith("RD") && !id.startsWith("RDCLAK5uy_")))) {
                    ImportCatalog.Plan p = youtubeMusicNext(video, id, url.toString());
                    if (!p.tracks.isEmpty()) return p;
                } else if (id != null && id.matches("[A-Za-z0-9_-]{8,120}")) {
                    ImportCatalog.Plan p = youtubeMusicBrowse("VL" + id, url.toString());
                    if (!p.tracks.isEmpty()) return p;
                }
            } catch (Exception ignored) {
                if (browseId.startsWith("MPREb_") || (id != null && !id.startsWith("PL") && !id.startsWith("OLAK"))) throw ignored;
            }
        }

        if(id==null||!id.matches("[A-Za-z0-9_-]{8,120}"))throw new IOException("This YouTube playlist ID is invalid");String source="https://www.youtube.com/playlist?list="+id;String html=ImportCatalog.get(source);
        JSONObject initial=new JSONObject(extractObject(html,"ytInitialData"));ImportCatalog.Plan plan=youtubePage(initial);plan.source=source;
        Matcher version=Pattern.compile("\"(?:INNERTUBE_CLIENT_VERSION|clientVersion)\"\\s*:\\s*\"([^\"]{1,80})\"").matcher(html);String clientVersion=version.find()?version.group(1):"";
        Matcher client=Pattern.compile("\"clientName\"\\s*:\\s*\"(WEB|MWEB)\"").matcher(html);String clientName=client.find()?client.group(1):"WEB";
        Set<String> seen=new HashSet<>();String continuation=continuation(initial);int pages=0;
        while(!continuation.isEmpty()&&!clientVersion.isEmpty()){
            if(!seen.add(continuation)||++pages>100)throw new IOException("YouTube pagination did not finish. Import a playlist export instead.");
            JSONObject body=new JSONObject().put("context",new JSONObject().put("client",new JSONObject().put("clientName",clientName).put("clientVersion",clientVersion).put("hl","en"))).put("continuation",continuation);
            JSONObject next=new JSONObject(postYoutube(body,clientVersion,clientName));int previous=plan.tracks.size();appendYoutube(next,plan.tracks);if(plan.tracks.size()==previous)throw new IOException("YouTube did not expose the remaining songs. Import an export for the complete playlist.");continuation=continuation(next);if(plan.tracks.size()>ImportText.MAX_TRACKS)throw new IOException("Playlist has more than 10,000 songs");
        }
        if(plan.tracks.isEmpty())throw new IOException("YouTube did not expose this playlist. Private playlists need an exported tracklist.");plan.note="Public YouTube tracklist · video titles may need editing. Private or removed videos can be absent."+(continuation.isEmpty()?"":" Some pages were not exposed; use an export for the complete list.");return plan;
    }

    public static final class MusicPick {
        public final String title, subtitle, id, image;
        MusicPick(String title, String subtitle, String id, String image) {
            this.title = title;
            this.subtitle = subtitle;
            this.id = id;
            this.image = image;
        }
    }

    /** Guest recommendations from YouTube Music. Never send a local track list or account data. */
    public static List<MusicPick> youtubePicks() throws Exception {
        JSONObject client = new JSONObject().put("clientName", "WEB_REMIX").put("clientVersion", YTM_VERSION)
            .put("hl", Locale.getDefault().getLanguage());
        JSONObject body = new JSONObject().put("context", new JSONObject().put("client", client))
            .put("browseId", "FEmusic_home");
        return parseMusicPicks(new JSONObject(postYoutubeMusic(
            "https://music.youtube.com/youtubei/v1/browse?prettyPrint=false", body)));
    }

    public static List<MusicPick> parseMusicPicks(JSONObject data) throws Exception {
        List<JSONObject> items = new ArrayList<>();
        collect(data.opt("contents"), "musicTwoRowItemRenderer", items, 0);
        Map<String,MusicPick> picks = new LinkedHashMap<>();
        for (JSONObject item : items) {
            JSONObject nav = item.optJSONObject("navigationEndpoint");
            JSONObject browse = nav == null ? null : nav.optJSONObject("browseEndpoint");
            if (browse == null) continue;
            String id = browse.optString("browseId");
            String label = text(item.opt("title")).trim();
            if (label.isEmpty() || !id.matches("(?:VL|MPREb_)[A-Za-z0-9_-]{8,120}")) continue;
            String image = "";
            JSONObject thumb = find(item.opt("thumbnailRenderer"), "musicThumbnailRenderer", 0);
            if (thumb != null && thumb.optJSONObject("thumbnail") != null) {
                JSONArray sizes = thumb.optJSONObject("thumbnail").optJSONArray("thumbnails");
                if (sizes != null && sizes.length() > 0) {
                    JSONObject size = sizes.optJSONObject(Math.min(1, sizes.length() - 1));
                    String url = size != null ? size.optString("url") : "";
                    if (url.startsWith("https://yt3.googleusercontent.com/") ||
                        url.startsWith("https://lh3.googleusercontent.com/") || url.startsWith("https://i.ytimg.com/"))
                        image = url;
                }
            }
            picks.putIfAbsent(id, new MusicPick(label, text(item.opt("subtitle")), id, image));
        }
        return new ArrayList<>(picks.values());
    }

    public static List<ImportTrack> searchYoutubeMusic(String query) throws Exception {
        JSONObject body = new JSONObject()
            .put("context", new JSONObject().put("client", new JSONObject()
                .put("clientName", "WEB_REMIX").put("clientVersion", YTM_VERSION).put("hl", "en")))
            .put("query", query)
            .put("params", "EgWKAQIIAWoKEAkQBRAKEAMQBA%3D%3D"); // Songs
        JSONObject result = new JSONObject(postYoutubeMusic(
            "https://music.youtube.com/youtubei/v1/search?prettyPrint=false", body));
        List<ImportTrack> rows = new ArrayList<>();
        appendYoutubeMusicItems(result.getJSONObject("contents"), rows, "", "");
        return rows;
    }

    private static ImportCatalog.Plan youtubeMusicBrowse(String browseId, String source) throws Exception {
        JSONObject body = new JSONObject()
            .put("context", new JSONObject().put("client", new JSONObject().put("clientName", "WEB_REMIX").put("clientVersion", YTM_VERSION).put("hl", "en")))
            .put("browseId", browseId);
        JSONObject initial = new JSONObject(postYoutubeMusic("https://music.youtube.com/youtubei/v1/browse?prettyPrint=false", body));
        ImportCatalog.Plan plan = parseYoutubeMusicBrowse(initial, source);
        Set<String> seen = new HashSet<>();
        String cont = ytmContinuation(initial);
        int pages = 0;
        while (!cont.isEmpty() && seen.add(cont) && ++pages <= 100) {
            JSONObject nextBody = new JSONObject()
                .put("context", new JSONObject().put("client", new JSONObject().put("clientName", "WEB_REMIX").put("clientVersion", YTM_VERSION).put("hl", "en")))
                .put("continuation", cont);
            String endpoint = "https://music.youtube.com/youtubei/v1/browse?ctoken=" + encode(cont) + "&continuation=" + encode(cont) + "&type=next&prettyPrint=false";
            JSONObject next = new JSONObject(postYoutubeMusic(endpoint, nextBody));
            int before = plan.tracks.size();
            appendYoutubeMusicItems(next, plan.tracks, "", "");
            if (plan.tracks.size() == before) break;
            cont = ytmContinuation(next);
            if (plan.tracks.size() > ImportText.MAX_TRACKS) throw new IOException("Playlist has more than 10,000 songs");
        }
        if (plan.tracks.isEmpty()) throw new IOException("YouTube Music did not expose public songs for this link.");
        plan.note = "Imported from YouTube Music public listing.";
        return plan;
    }

    private static ImportCatalog.Plan youtubeMusicNext(String videoId, String playlistId, String source) throws Exception {
        JSONObject body = new JSONObject()
            .put("context", new JSONObject().put("client", new JSONObject().put("clientName", "WEB_REMIX").put("clientVersion", YTM_VERSION).put("hl", "en")))
            .put("playlistId", playlistId);
        if (videoId != null && !videoId.isEmpty()) body.put("videoId", videoId);
        JSONObject data = new JSONObject(postYoutubeMusic("https://music.youtube.com/youtubei/v1/next?prettyPrint=false", body));
        ImportCatalog.Plan plan = parseYoutubeMusicNext(data, source);
        if (plan.tracks.isEmpty()) throw new IOException("YouTube Music mix did not expose tracks.");
        plan.note = "Imported from YouTube Music mix queue.";
        return plan;
    }

    public static ImportCatalog.Plan parseYoutubeMusicBrowse(JSONObject data, String source) throws Exception {
        ImportCatalog.Plan plan = new ImportCatalog.Plan();
        plan.source = source;
        String headerArtist = "", headerAlbum = "";
        JSONObject hdr = find(data, "musicResponsiveHeaderRenderer", 0);
        if (hdr == null) hdr = find(data, "musicDetailHeaderRenderer", 0);
        if (hdr == null) hdr = find(data, "musicEditablePlaylistDetailHeaderRenderer", 0);
        if (hdr != null) {
            String t = text(hdr.opt("title")).trim();
            if (!t.isEmpty()) plan.title = t;
            String strap = text(hdr.opt("straplineTextOne")).trim();
            if (!strap.isEmpty()) {
                headerArtist = strap;
                headerAlbum = t;
            }
            if (headerArtist.isEmpty()) {
                String sub = text(hdr.opt("subtitle"));
                for (String part : sub.split("•")) {
                    String p = part.trim();
                    if (!p.isEmpty() && !p.matches("(?i)(album|ep|single|playlist|\\d{4}|song.*|views?)")) {
                        headerArtist = p;
                        break;
                    }
                }
            }
        }
        if (plan.title.equals("Imported playlist")) {
            JSONObject md = find(data, "microformatDataRenderer", 0);
            if (md != null && !md.optString("title").isEmpty()) {
                plan.title = md.optString("title").replaceFirst(" - YouTube Music$", "").trim();
            }
        }
        appendYoutubeMusicItems(data, plan.tracks, headerArtist, headerAlbum);
        return plan;
    }

    public static ImportCatalog.Plan parseYoutubeMusicNext(JSONObject data, String source) throws Exception {
        ImportCatalog.Plan plan = new ImportCatalog.Plan();
        plan.source = source;
        JSONObject panel = find(data, "playlistPanelRenderer", 0);
        if (panel != null) {
            String title = panel.optString("title", "").trim();
            if (!title.isEmpty()) plan.title = title;
        }
        List<JSONObject> rows = new ArrayList<>();
        collect(data, "playlistPanelVideoRenderer", rows, 0);
        for (JSONObject v : rows) {
            String title = text(v.opt("title")).trim();
            String vid = v.optString("videoId", "").trim();
            if (title.isEmpty()) continue;
            String byline = text(v.opt("longBylineText"));
            if (byline.isEmpty()) byline = text(v.opt("shortBylineText"));
            String artist = byline.contains("•") ? byline.split("•")[0].trim() : byline.trim();
            long dur = ImportTrack.duration(text(v.opt("lengthText")));
            ImportTrack t = new ImportTrack(title, artist, dur);
            if (!vid.isEmpty()) t.sourceId = "youtube:" + vid;
            t.ordinal = plan.tracks.size();
            plan.tracks.add(t);
            if (plan.tracks.size() > ImportText.MAX_TRACKS) throw new IOException("Playlist has more than 10,000 songs");
        }
        return plan;
    }

    private static void appendYoutubeMusicItems(Object root, List<ImportTrack> out, String defaultArtist, String defaultAlbum) throws Exception {
        List<JSONObject> items = new ArrayList<>();
        collect(root, "musicResponsiveListItemRenderer", items, 0);
        for (JSONObject item : items) {
            JSONArray flex = item.optJSONArray("flexColumns");
            if (flex == null || flex.length() == 0) continue;
            JSONObject c0 = flex.optJSONObject(0) != null ? flex.optJSONObject(0).optJSONObject("musicResponsiveListItemFlexColumnRenderer") : null;
            String title = c0 == null ? "" : text(c0.opt("text")).trim();
            if (title.isEmpty() || title.equals("[Private video]") || title.equals("[Deleted video]")) continue;

            String artist = "", album = defaultAlbum;
            if (flex.length() > 1) {
                JSONObject c1 = flex.optJSONObject(1) != null ? flex.optJSONObject(1).optJSONObject("musicResponsiveListItemFlexColumnRenderer") : null;
                JSONObject tx1 = c1 == null ? null : c1.optJSONObject("text");
                JSONArray runs = tx1 == null ? null : tx1.optJSONArray("runs");
                if (runs != null) {
                    StringBuilder artistBuf = new StringBuilder();
                    List<String> plainSegs = new ArrayList<>();
                    for (int r = 0; r < runs.length(); r++) {
                        JSONObject run = runs.optJSONObject(r);
                        if (run == null) continue;
                        String s = run.optString("text", "");
                        if (s.trim().equals("•") || s.trim().equals("&") || s.trim().equals(",")) continue;
                        JSONObject nav = run.optJSONObject("navigationEndpoint");
                        JSONObject browse = nav == null ? null : nav.optJSONObject("browseEndpoint");
                        String pageType = "";
                        if (browse != null) {
                            JSONObject cfg = find(browse, "browseEndpointContextMusicConfig", 0);
                            if (cfg != null) pageType = cfg.optString("pageType", "");
                        }
                        if ("MUSIC_PAGE_TYPE_ARTIST".equals(pageType) || "MUSIC_PAGE_TYPE_USER_CHANNEL".equals(pageType)) {
                            if (artistBuf.length() > 0) artistBuf.append(", ");
                            artistBuf.append(s.trim());
                        } else if ("MUSIC_PAGE_TYPE_ALBUM".equals(pageType)) {
                            if (album.isEmpty()) album = s.trim();
                        } else if (!s.trim().isEmpty()) {
                            plainSegs.add(s.trim());
                        }
                    }
                    artist = artistBuf.toString();
                    if (artist.isEmpty() && !plainSegs.isEmpty()) {
                        for (String seg : plainSegs) {
                            if (!seg.matches("(?i)(?:\\d+\\s+(?:plays?|views?|songs?)|\\d+:\\d+|song|video|episode)")) {
                                artist = seg;
                                break;
                            }
                        }
                    }
                }
            }
            if (artist.isEmpty()) artist = defaultArtist;

            long dur = 0L;
            JSONArray fixed = item.optJSONArray("fixedColumns");
            if (fixed != null && fixed.length() > 0) {
                JSONObject fc0 = fixed.optJSONObject(0) != null ? fixed.optJSONObject(0).optJSONObject("musicResponsiveListItemFixedColumnRenderer") : null;
                if (fc0 != null) dur = ImportTrack.duration(text(fc0.opt("text")));
            }
            if (dur == 0 && flex.length() > 1) {
                JSONObject meta = flex.optJSONObject(1);
                JSONObject col = meta == null ? null : meta.optJSONObject("musicResponsiveListItemFlexColumnRenderer");
                if (col != null) {
                    Matcher length = Pattern.compile("(?:^|•\\s*)((?:\\d+:){1,2}\\d{2})\\s*$").matcher(text(col.opt("text")));
                    if (length.find()) dur = ImportTrack.duration(length.group(1));
                }
            }
            String vid = "";
            JSONObject pid = item.optJSONObject("playlistItemData");
            if (pid != null) vid = pid.optString("videoId", "").trim();
            if (vid.isEmpty()) {
                JSONObject watch = find(item, "watchEndpoint", 0);
                if (watch != null) vid = watch.optString("videoId", "").trim();
            }
            ImportTrack t = new ImportTrack(title, artist, dur);
            t.album = album;
            t.sourceId = vid.isEmpty() ? ("ytmusic:" + title) : ("youtube:" + vid);
            t.ordinal = out.size();
            out.add(t);
            if (out.size() > ImportText.MAX_TRACKS) throw new IOException("Playlist has more than 10,000 songs");
        }
    }

    private static String ytmContinuation(JSONObject data) throws Exception {
        JSONObject nextCont = find(data, "nextContinuationData", 0);
        if (nextCont != null && !nextCont.optString("continuation", "").isEmpty()) {
            return nextCont.optString("continuation");
        }
        return continuation(data);
    }

    private static String postYoutubeMusic(String endpoint, JSONObject body) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(endpoint).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(12000);
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/json");
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/124.0.0.0 Safari/537.36");
        c.setRequestProperty("X-Youtube-Client-Name", "67");
        c.setRequestProperty("X-Youtube-Client-Version", YTM_VERSION);
        c.setRequestProperty("Origin", "https://music.youtube.com");
        c.setRequestProperty("Cookie", "CONSENT=YES+cb; SOCS=CAI");
        try {
            try (OutputStream out = c.getOutputStream()) {
                out.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }
            if (c.getResponseCode() != 200) {
                throw new IOException("YouTube Music returned HTTP " + c.getResponseCode());
            }
            try (InputStream in = c.getInputStream()) {
                return ImportCatalog.read(in);
            }
        } finally {
            c.disconnect();
        }
    }
    public static ImportCatalog.Plan youtubePage(JSONObject data)throws Exception {
        ImportCatalog.Plan plan=new ImportCatalog.Plan();JSONObject metadata=find(data,"playlistMetadataRenderer",0);if(metadata!=null)plan.title=metadata.optString("title",plan.title);
        JSONObject panel=find(data,"playlistHeaderRenderer",0);if(panel!=null&&plan.title.equals("Imported playlist"))plan.title=text(panel.opt("title"));appendYoutube(data,plan.tracks);return plan;
    }
    private static void appendYoutube(Object data,List<ImportTrack> rows)throws Exception {
        Object scope=youtubeScope(data);
        List<JSONObject> videos=new ArrayList<>();collect(scope,"playlistVideoRenderer",videos,0);
        if(videos.isEmpty()){
            List<JSONObject> cards=new ArrayList<>();collect(scope,"lockupViewModel",cards,0);
            for(JSONObject card:cards){
                if(!card.optString("contentType").equals("LOCKUP_CONTENT_TYPE_VIDEO"))continue;
                String id=card.optString("contentId");if(!id.matches("[A-Za-z0-9_-]{11}"))continue;
                JSONObject metadata=find(card,"lockupMetadataViewModel",0);if(metadata==null)continue;
                String title=text(metadata.opt("title"));if(title.isEmpty()||title.equals("[Private video]")||title.equals("[Deleted video]"))continue;
                JSONObject parts=find(metadata,"contentMetadataViewModel",0);String byline="";boolean official=false;
                if(parts!=null){JSONArray lines=parts.optJSONArray("metadataRows");if(lines!=null&&lines.length()>0){JSONArray names=lines.getJSONObject(0).optJSONArray("metadataParts");if(names!=null&&names.length()>0){JSONObject first=names.getJSONObject(0);byline=text(first.opt("text"));JSONObject icon=first.optJSONObject("icon");official=icon!=null&&icon.optString("name").equals("AUDIO_BADGE");}}}
                JSONObject badge=find(card,"thumbnailBadgeViewModel",0);long duration=badge==null?0:ImportTrack.duration(badge.optString("text"));
                ImportTrack track=videoTrack(title,byline,duration,id);if(track.artist.isEmpty()&&official)track.artist=byline;track.ordinal=rows.size();rows.add(track);if(rows.size()>ImportText.MAX_TRACKS)throw new IOException("Playlist has more than 10,000 songs");
            }
            if(!cards.isEmpty())return;
        }
        if(videos.isEmpty()){JSONObject list=find(data,"playlistPanelRenderer",0);if(list!=null)collect(list,"playlistPanelVideoRenderer",videos,0);}
        for(JSONObject video:videos){String title=text(video.opt("title"));String id=video.optString("videoId");if(title.isEmpty()||id.isEmpty()||title.equals("[Private video]")||title.equals("[Deleted video]"))continue;String byline=text(video.opt("shortBylineText"));ImportTrack t=videoTrack(title,byline,ImportTrack.duration(text(video.opt("lengthText"))),id);t.ordinal=rows.size();rows.add(t);if(rows.size()>ImportText.MAX_TRACKS)throw new IOException("Playlist has more than 10,000 songs");}
    }
    public static volatile boolean cleanYoutubeTitles = true;
    public static ImportTrack videoTrack(String title,String byline,long duration,String id){
        String cleaned=cleanYoutubeTitles
            ? title.replaceAll("(?i)\\s*[\\[(](?:official\\s+(?:music\\s+)?(?:video|audio|lyric\\s+video)|lyrics?|visuali[sz]er|hd|4k)[\\])]\\s*", " ").trim()
            : title.trim();
        String artist="";
        for(String separator:new String[]{" — "," – "," - "}){int split=cleaned.indexOf(separator);if(split>0){artist=cleaned.substring(0,split).trim();cleaned=cleaned.substring(split+separator.length()).trim();break;}}
        if(artist.isEmpty()&&(byline.endsWith(" - Topic")||byline.toUpperCase(Locale.ROOT).endsWith("VEVO")))artist=byline.replaceFirst("(?i)( - Topic|VEVO)$", "").trim();ImportTrack t=new ImportTrack(cleaned,artist,duration);t.sourceId="youtube:"+id;return t;
    }
    public static ImportCatalog.Plan vk(URL url)throws Exception {
        if(!isVk(url.getHost()))throw new IOException("Choose a VK Music link");String html=ImportCatalog.get(url.toString());ImportCatalog.Plan plan=vkPage(html,url.toString());if(plan.tracks.isEmpty())throw new VkSignInRequired(url.toString());return plan;
    }
    public static ImportCatalog.Plan vkPage(String html,String source)throws Exception {
        ImportCatalog.Plan plan=new ImportCatalog.Plan();plan.source=source;plan.title="VK Music playlist";Matcher title=Pattern.compile("<meta[^>]+(?:property|name)=[\"']og:title[\"'][^>]+content=[\"']([^\"']+)",Pattern.CASE_INSENSITIVE).matcher(html);if(title.find())plan.title=entities(title.group(1)).replaceFirst("\\s*[|·]\\s*VK.*$", "");
        Matcher audio=Pattern.compile("data-audio=[\"']([^\"']*)[\"']",Pattern.CASE_INSENSITIVE).matcher(html);Set<String> seen=new HashSet<>();while(audio.find()){
            String raw=entities(audio.group(1));try{String artist,name,key;long duration;if(raw.startsWith("[")){JSONArray row=new JSONArray(raw);if(row.length()<6)continue;name=entities(row.optString(3));artist=entities(row.optString(4));duration=row.optLong(5)*1000;key=row.optString(1)+"_"+row.optString(0);}else{JSONObject row=new JSONObject(raw);name=entities(row.optString("title"));artist=entities(row.optString("artist",row.optString("performer")));duration=row.optLong("duration")*1000;key=row.optString("owner_id")+"_"+row.optString("id");}if(name.isEmpty()||!seen.add(key))continue;ImportTrack t=new ImportTrack(name,artist,duration);t.sourceId="vk:"+key;t.ordinal=plan.tracks.size();plan.tracks.add(t);}catch(JSONException ignored){}if(plan.tracks.size()>ImportText.MAX_TRACKS)throw new IOException("Playlist has more than 10,000 songs");
        }
        plan.note="VK tracklist from the visible page. Check the count; sign in or use an export if some songs are missing.";return plan;
    }
    public static String entities(String value){return value.replace("&quot;","\"").replace("&#34;","\"").replace("&#39;","'").replace("&apos;","'").replace("&lt;","<").replace("&gt;",">").replace("&amp;","&").replace("&nbsp;"," ");}
    private static String text(Object o){if(o instanceof String)return (String)o;if(!(o instanceof JSONObject))return "";JSONObject v=(JSONObject)o;if(v.has("content"))return v.optString("content");if(v.has("simpleText"))return v.optString("simpleText");JSONArray runs=v.optJSONArray("runs");StringBuilder s=new StringBuilder();if(runs!=null)for(int i=0;i<runs.length();i++)s.append(runs.optJSONObject(i)==null?"":runs.optJSONObject(i).optString("text"));return s.toString();}
    private static JSONObject find(Object value,String key,int depth)throws Exception {List<JSONObject> found=new ArrayList<>();collect(value,key,found,depth);return found.isEmpty()?null:found.get(0);}
    private static void collect(Object value,String key,List<JSONObject> found,int depth)throws Exception {if(depth>48)return;if(value instanceof JSONObject){JSONObject object=(JSONObject)value;JSONObject row=object.optJSONObject(key);if(row!=null){found.add(row);return;}Iterator<String> keys=object.keys();while(keys.hasNext())collect(object.opt(keys.next()),key,found,depth+1);}else if(value instanceof JSONArray){JSONArray array=(JSONArray)value;for(int i=0;i<array.length();i++)collect(array.opt(i),key,found,depth+1);}if(found.size()>10000)throw new IOException("Tracklist is too large");}
    private static Object youtubeScope(Object data)throws Exception {if(!(data instanceof JSONObject))return data;JSONObject object=(JSONObject)data;if(object.has("onResponseReceivedActions")||object.has("onResponseReceivedEndpoints")){JSONObject append=find(object,"appendContinuationItemsAction",0);if(append!=null)return append.opt("continuationItems");return object.has("onResponseReceivedActions")?object.opt("onResponseReceivedActions"):object.opt("onResponseReceivedEndpoints");}return object.has("contents")?object.opt("contents"):object;}
    private static String continuation(JSONObject data)throws Exception {Object scope=youtubeScope(data);JSONObject renderer=find(scope,"continuationItemRenderer",0);if(renderer==null)renderer=find(scope,"continuationItemViewModel",0);if(renderer==null)return "";JSONObject command=find(renderer,"continuationCommand",0);for(int depth=0;command!=null&&depth<4;depth++){if(command.has("token"))return command.optString("token");command=find(command,"continuationCommand",0);}return "";}
    public static String extractObject(String html,String key)throws IOException {
        Matcher match=Pattern.compile("(?:(?:var\\s+)?"+Pattern.quote(key)+"|window\\[[\"']"+Pattern.quote(key)+"[\"']\\])\\s*=\\s*|[\"']"+Pattern.quote(key)+"[\"']\\s*:\\s*").matcher(html);
        while(match.find()){
            int start=match.end();while(start<html.length()&&Character.isWhitespace(html.charAt(start)))start++;
            if(start<html.length()&&(html.charAt(start)=='\''||html.charAt(start)=='\"')){String decoded=decodeJsString(html,start);if(decoded.startsWith("{"))return decoded;continue;}
            // YouTube first initializes this variable to null before assigning the real object.
            if(start>=html.length()||html.charAt(start)!='{')continue;
            int depth=0;boolean string=false,escape=false;for(int i=start;i<html.length();i++){char c=html.charAt(i);if(escape){escape=false;continue;}if(string&&c=='\\'){escape=true;continue;}if(c=='\"'){string=!string;continue;}if(!string){if(c=='{')depth++;if(c=='}'&&--depth==0)return html.substring(start,i+1);}}
            throw new IOException("Tracklist data is incomplete");
        }
        throw new IOException("The service did not expose its public tracklist. Use a playlist export.");
    }
    private static String decodeJsString(String text,int start)throws IOException {
        char quote=text.charAt(start);StringBuilder value=new StringBuilder();
        for(int i=start+1;i<text.length();i++){
            char c=text.charAt(i);if(c==quote)return value.toString();if(c!='\\'){value.append(c);continue;}if(++i>=text.length())break;c=text.charAt(i);
            if(c=='x'||c=='u'){int digits=c=='x'?2:4;if(i+digits>=text.length())break;try{value.append((char)Integer.parseInt(text.substring(i+1,i+1+digits),16));}catch(NumberFormatException e){throw new IOException("Tracklist string has an invalid escape");}i+=digits;}
            else switch(c){case 'n':value.append('\n');break;case 'r':value.append('\r');break;case 't':value.append('\t');break;case 'b':value.append('\b');break;case 'f':value.append('\f');break;case '\n':break;case '\r':if(i+1<text.length()&&text.charAt(i+1)=='\n')i++;break;default:value.append(c);}
        }
        throw new IOException("Tracklist data is incomplete");
    }
    private static Map<String,String> query(URL url)throws Exception {Map<String,String> map=new HashMap<>();if(url.getQuery()!=null)for(String p:url.getQuery().split("&")){String[] pair=p.split("=",2);if(pair.length==2)map.put(pair[0],URLDecoder.decode(pair[1],"UTF-8"));}return map;}
    static String encode(String value)throws Exception {return URLEncoder.encode(value,"UTF-8");}
    private static String postYoutube(JSONObject body,String version,String clientName)throws Exception {HttpURLConnection c=(HttpURLConnection)new URL("https://www.youtube.com/youtubei/v1/browse").openConnection();c.setConnectTimeout(10000);c.setReadTimeout(12000);c.setRequestMethod("POST");c.setDoOutput(true);c.setRequestProperty("Content-Type","application/json");c.setRequestProperty("User-Agent","Mozilla/5.0 anAMP/3.7");c.setRequestProperty("X-Youtube-Client-Name",clientName.equals("MWEB")?"2":"1");c.setRequestProperty("X-Youtube-Client-Version",version);c.setRequestProperty("Origin","https://www.youtube.com");try{try(OutputStream out=c.getOutputStream()){out.write(body.toString().getBytes(StandardCharsets.UTF_8));}if(c.getResponseCode()!=200)throw new IOException("YouTube could not expose the next page. Use an export for the full playlist.");try(InputStream in=c.getInputStream()){return ImportCatalog.read(in);}}finally{c.disconnect();}}
}
