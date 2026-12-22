package org.acoustixaudio.eva.importer;

import org.json.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.*;

/** Read-only public tracklists. Preview URLs and service credentials are never imported as music. */
public final class ImportCatalog {
    public static final class Plan {
        public String title="Imported playlist",source="",note="";
        public final List<ImportTrack> tracks=new ArrayList<>();
    }
    public static boolean isCatalogUrl(String raw) {
        if (raw == null) return false;
        try {
            Matcher m = Pattern.compile("https?://[^\\s<>]+", Pattern.CASE_INSENSITIVE).matcher(raw.trim());
            if (!m.find()) return false;
            URL url = new URL(m.group().replaceFirst("[\\])>,.]+$", ""));
            String host = url.getHost() == null ? "" : url.getHost().toLowerCase(Locale.ROOT);
            return SoundCloudCatalog.isSoundCloud(host)
                || host.equals("open.spotify.com") || host.equals("spotify.link") || host.equals("spotify.app.link") || host.equals("link.tospotify.com")
                || host.equals("deezer.com") || host.equals("www.deezer.com") || host.equals("api.deezer.com") || host.equals("deezer.page.link") || host.equals("dzr.page.link") || host.equals("link.deezer.com")
                || Arrays.asList("youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com", "youtu.be").contains(host)
                || ImportWebCatalog.isVk(host)
                || ImportExtraCatalogs.isAppleMusic(host)
                || ImportExtraCatalogs.isYandexMusic(host)
                || ImportExtraCatalogs.isBandcamp(host)
                || ImportExtraCatalogs.isTidal(host)
                || ImportExtraCatalogs.isPlaylistFileUrl(url);
        } catch (Exception ignored) {
            return false;
        }
    }

    public static Plan link(String input)throws Exception {
        Matcher matcher=Pattern.compile("https?://[^\\s<>]+",Pattern.CASE_INSENSITIVE).matcher(input.trim());
        if(!matcher.find()){
            Plan textPlan=new Plan();textPlan.title="Pasted tracklist";textPlan.source="Pasted text";
            textPlan.tracks.addAll(ImportText.plain(input,ImportText.MAX_TRACKS));
            if(textPlan.tracks.isEmpty())throw new IOException("Paste a music link (YouTube, YT Music, Spotify, Apple Music, Yandex, SoundCloud, Deezer, VK, Bandcamp) or tracks");
            return textPlan;
        }
        URL url=new URL(matcher.group().replaceFirst("[\\])>,.]+$", ""));String host=url.getHost().toLowerCase(Locale.ROOT);
        if(host.equals("spotify.link")||host.equals("spotify.app.link")||host.equals("link.tospotify.com")||host.equals("deezer.page.link")||host.equals("dzr.page.link")||host.equals("link.deezer.com")||host.equals("on.soundcloud.com")||host.equals("soundcloud.app.goo.gl"))url=resolveShort(url);
        host=url.getHost().toLowerCase(Locale.ROOT);
        if(SoundCloudCatalog.isSoundCloud(host))return SoundCloudCatalog.parseLink(url);
        if(host.equals("open.spotify.com"))return spotify(url);
        if(host.equals("deezer.com")||host.equals("www.deezer.com")||host.equals("api.deezer.com"))return deezer(url);
        if(Arrays.asList("youtube.com","www.youtube.com","m.youtube.com","music.youtube.com","youtu.be").contains(host))return ImportWebCatalog.youtube(url);
        if(ImportWebCatalog.isVk(host))return ImportWebCatalog.vk(url);
        if(ImportExtraCatalogs.isAppleMusic(host))return ImportExtraCatalogs.appleMusic(url);
        if(ImportExtraCatalogs.isYandexMusic(host))return ImportExtraCatalogs.yandexMusic(url);
        if(ImportExtraCatalogs.isBandcamp(host))return ImportExtraCatalogs.bandcamp(url);
        if(ImportExtraCatalogs.isTidal(host))return ImportExtraCatalogs.tidal(url);
        if(ImportExtraCatalogs.isPlaylistFileUrl(url))return ImportExtraCatalogs.remotePlaylistFile(url);
        throw new IOException("This link is not supported yet. Use YouTube, YouTube Music, Spotify, Apple Music, Yandex Music, SoundCloud, Deezer, VK, Bandcamp, Tidal, or a playlist file.");
    }
    private static URL resolveShort(URL url)throws Exception {
        for(int i=0;i<5;i++){
            if(!url.getProtocol().equals("https"))throw new IOException("Use an HTTPS music link");
            String host=url.getHost().toLowerCase(Locale.ROOT);
            if(!Arrays.asList("spotify.link","spotify.app.link","link.tospotify.com","open.spotify.com","deezer.page.link","dzr.page.link","link.deezer.com","deezer.com","www.deezer.com","on.soundcloud.com","soundcloud.app.goo.gl","soundcloud.com","m.soundcloud.com").contains(host))throw new IOException("Music link redirects to an unsupported site");
            HttpURLConnection c=(HttpURLConnection)url.openConnection();c.setConnectTimeout(8000);c.setReadTimeout(8000);c.setInstanceFollowRedirects(false);c.setRequestProperty("User-Agent","anAMP/3.8");
            try{int status=c.getResponseCode();if(status>=300&&status<400){String next=c.getHeaderField("Location");if(next==null)throw new IOException("Music link redirect is incomplete");url=new URL(url,next);}else return url;}finally{c.disconnect();}
        }
        throw new IOException("Music link redirects too many times");
    }
    private static Plan deezer(URL url)throws Exception {
        Matcher m=Pattern.compile("/(album|playlist|track)/(\\d+)").matcher(url.getPath());if(!m.find())throw new IOException("Choose a Deezer album, playlist or track link");
        String type=m.group(1),id=m.group(2);JSONObject root=new JSONObject(get("https://api.deezer.com/"+type+"/"+id));if(root.has("error"))throw new IOException("Deezer could not provide this public tracklist");
        Plan plan=new Plan();plan.source="https://www.deezer.com/"+type+"/"+id;plan.title=root.optString("title","Imported playlist");
        if(type.equals("track")){plan.tracks.add(deezerTrack(root,root.optJSONObject("album")));return plan;}
        JSONObject page=root.optJSONObject("tracks");if(page==null)throw new IOException("This tracklist is empty or private");
        Set<String> pages=new HashSet<>();
        while(page!=null){
            JSONArray rows=page.optJSONArray("data");if(rows!=null)for(int i=0;i<rows.length();i++){ImportTrack t=deezerTrack(rows.getJSONObject(i),type.equals("album")?root:null);t.ordinal=plan.tracks.size();plan.tracks.add(t);limit(plan);}
            String next=page.optString("next","");if(next.isEmpty())break;
            URL nextUrl=new URL(next);if(!nextUrl.getHost().equals("api.deezer.com")||!pages.add(next)||pages.size()>100)throw new IOException("Tracklist pagination could not be verified");
            page=new JSONObject(get("https://api.deezer.com"+nextUrl.getFile()));if(page.has("error"))throw new IOException("The remaining tracks could not be loaded. Try a CSV export.");
        }
        int expected=root.optInt("nb_tracks",root.optInt("tracks_count",plan.tracks.size()));
        if(plan.tracks.size()<expected)plan.note="Public listing contains "+plan.tracks.size()+" of "+expected+" songs. Import a CSV export for the full list.";
        if(plan.tracks.isEmpty())throw new IOException("No public songs found in this tracklist");return plan;
    }
    private static ImportTrack deezerTrack(JSONObject row,JSONObject album){
        JSONObject artist=row.optJSONObject("artist");ImportTrack t=new ImportTrack(row.optString("title",row.optString("title_short","")),artist==null?"":artist.optString("name"),row.optLong("duration")*1000);
        if(album==null)album=row.optJSONObject("album");if(album!=null)t.album=album.optString("title","");t.isrc=row.optString("isrc","");t.sourceId="deezer:"+row.optString("id");t.disc=row.optInt("disk_number");t.number=row.optInt("track_position");return t;
    }
    private static Plan spotify(URL url)throws Exception {
        Matcher m=Pattern.compile("/(album|playlist|track)/([A-Za-z0-9]+)").matcher(url.getPath());if(!m.find())throw new IOException("Choose a Spotify album, playlist or track link");
        String type=m.group(1),id=m.group(2);String html=get("https://open.spotify.com/embed/"+type+"/"+id);
        Matcher data=Pattern.compile("<script[^>]+id=[\"']__NEXT_DATA__[\"'][^>]*>(.*?)</script>",Pattern.DOTALL).matcher(html);
        if(!data.find())throw new IOException("Spotify's public listing is unavailable. Import its CSV tracklist instead.");
        JSONObject entity=new JSONObject(data.group(1)).getJSONObject("props").getJSONObject("pageProps").getJSONObject("state").getJSONObject("data").getJSONObject("entity");
        Plan plan=new Plan();plan.source="https://open.spotify.com/"+type+"/"+id;plan.title=entity.optString("title",entity.optString("name","Imported playlist"));
        JSONArray rows=entity.optJSONArray("trackList");if(rows==null&&type.equals("track"))rows=new JSONArray().put(entity);
        if(rows==null||rows.length()==0)throw new IOException("This tracklist is private or unavailable. Use a CSV export.");
        for(int i=0;i<rows.length();i++){
            JSONObject row=rows.getJSONObject(i);ImportTrack t=new ImportTrack(row.optString("title"),row.optString("subtitle"),row.optLong("duration"));
            if(type.equals("album")){t.album=plan.title;t.number=i+1;}t.sourceId=row.optString("uri");t.ordinal=i;if(!t.title.isEmpty())plan.tracks.add(t);limit(plan);
        }
        plan.note="Imported from the public listing. Spotify can limit the songs it exposes; check the count or import a CSV export for a complete playlist.";
        return plan;
    }
    public static Plan file(String name,String text)throws Exception {
        Plan plan=new Plan();plan.title=ImportText.baseName(name);plan.source="File: "+name;
        String clean=text.trim().replaceFirst("^\uFEFF","");
        if(clean.startsWith("[")||clean.startsWith("{")){
            int depth=0;boolean quoted=false,escape=false;for(int i=0;i<clean.length();i++){char c=clean.charAt(i);if(escape){escape=false;continue;}if(quoted&&c=='\\'){escape=true;continue;}if(c=='"'){quoted=!quoted;continue;}if(!quoted){if(c=='['||c=='{')depth++;if(c==']'||c=='}')depth--;if(depth>32)throw new IOException("Playlist JSON is nested too deeply");}}
            JSONArray rows;
            if(clean.startsWith("["))rows=new JSONArray(clean);else{JSONObject root=new JSONObject(clean);plan.title=root.optString("name",plan.title);if(root.optJSONObject("response")!=null)root=root.getJSONObject("response");rows=root.optJSONArray("tracks");if(rows==null)rows=root.optJSONArray("queue");if(rows==null)rows=root.optJSONArray("items");if(rows==null&&root.optJSONObject("tracks")!=null)rows=root.getJSONObject("tracks").optJSONArray("items");if(rows==null)throw new IOException("JSON needs a tracks, queue or items array");}
            if(rows.length()>ImportText.MAX_TRACKS)throw new IOException("Playlist has more than 10,000 songs");
            for(int i=0;i<rows.length();i++){JSONObject row=rows.getJSONObject(i);if(row.optJSONObject("track")!=null)row=row.getJSONObject("track");String artist=row.optString("artist",row.optString("performer",""));if(row.optJSONObject("artist")!=null)artist=row.getJSONObject("artist").optString("name");JSONArray artists=row.optJSONArray("artists");if(artists!=null&&artists.length()>0){StringBuilder names=new StringBuilder();for(int n=0;n<artists.length();n++){if(n>0)names.append("; ");Object a=artists.get(n);names.append(a instanceof JSONObject?((JSONObject)a).optString("name"):a);}artist=names.toString();}ImportTrack t=new ImportTrack(row.optString("title",row.optString("name","")),artist,row.optLong("duration_ms",row.optLong("duration")*1000));t.album=row.optJSONObject("album")==null?row.optString("album",""):row.getJSONObject("album").optString("title",row.getJSONObject("album").optString("name"));t.isrc=row.optString("isrc","");t.sourceId=row.optString("source",row.optString("uri",""));String uri=row.optString("uri","");if(ImportText.isLocalUri(uri))t.uri=uri;t.number=row.optInt("track");t.disc=row.optInt("disc");t.ordinal=plan.tracks.size();if(!t.title.isEmpty())plan.tracks.add(t);}
        }else if(name.toLowerCase(Locale.ROOT).endsWith(".xspf")||clean.startsWith("<?xml")||clean.startsWith("<playlist"))plan.tracks.addAll(ImportXspf.read(clean));
        else if(name.toLowerCase(Locale.ROOT).endsWith(".pls")||clean.toLowerCase(Locale.ROOT).startsWith("[playlist]"))plan.tracks.addAll(ImportText.pls(clean));
        else if(name.toLowerCase(Locale.ROOT).endsWith(".cue")||(clean.contains("\nTRACK ")&&clean.toUpperCase(Locale.ROOT).contains("AUDIO")))plan.tracks.addAll(ImportText.cue(clean));
        else if(name.toLowerCase(Locale.ROOT).endsWith(".txt"))plan.tracks.addAll(ImportText.plain(clean,ImportText.MAX_TRACKS));
        else if(name.toLowerCase(Locale.ROOT).endsWith(".m3u")||name.toLowerCase(Locale.ROOT).endsWith(".m3u8")||clean.startsWith("#EXTM3U"))plan.tracks.addAll(ImportText.m3u(clean));
        else plan.tracks.addAll(ImportText.csv(text));
        if(plan.tracks.isEmpty())throw new IOException("No songs found in this playlist file");return plan;
    }
    private static void limit(Plan plan)throws IOException {if(plan.tracks.size()>ImportText.MAX_TRACKS)throw new IOException("Playlist has more than 10,000 songs");}
    public static String read(InputStream in)throws IOException {
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();byte[] buffer=new byte[8192];int count;
        while((count=in.read(buffer))!=-1){if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();if(bytes.size()+count>ImportText.MAX_BYTES)throw new IOException("Tracklist exceeds the 4 MB limit");bytes.write(buffer,0,count);}
        return new String(bytes.toByteArray(),StandardCharsets.UTF_8);
    }
    static String get(String address)throws IOException {
        URL u=new URL(address);
        HttpURLConnection c=(HttpURLConnection)u.openConnection();c.setConnectTimeout(10000);c.setReadTimeout(12000);c.setRequestProperty("User-Agent","Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/124.0.0.0 Safari/537.36");c.setRequestProperty("Accept","application/json,text/html");c.setRequestProperty("Accept-Language","en-US,en;q=0.9,ru;q=0.8");
        String host=u.getHost()==null?"":u.getHost().toLowerCase(Locale.ROOT);
        if(host.contains("youtube.com"))c.setRequestProperty("Cookie","CONSENT=YES+cb; SOCS=CAI");
        try{int status=c.getResponseCode();if(status!=200)throw new IOException(status==429?"This service is busy. Try again later or import a CSV file.":"The public tracklist could not be loaded ("+status+")");try(InputStream in=c.getInputStream()){return read(in);}}finally{c.disconnect();}
    }
}
