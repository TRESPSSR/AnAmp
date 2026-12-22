package org.acoustixaudio.eva.importer;

import org.json.*;
import java.util.*;

/** Shared, bounded result ranking and readable transfer labels. No network or UI state. */
public final class ImportCandidates {
    public static boolean lossless(String path){String ext=extension(path);return Arrays.asList("flac","wav","aiff","aif","alac").contains(ext);}
    public static String extension(String path){int n=path.lastIndexOf('.');return n<0?"":path.substring(n+1).toLowerCase(Locale.ROOT);}
    public static List<JSONObject> rank(ImportTrack t,JSONArray files,String preference)throws JSONException {
        return rank(t,files,preference,false);
    }
    /** Individual query offers are visible for review; album replies still need a related title. */
    public static List<JSONObject> rank(ImportTrack t,JSONArray files,String preference,boolean fromAlbum)throws JSONException {
        List<JSONObject> ranked=new ArrayList<>();Set<String> seen=new HashSet<>();for(int i=0;i<files.length()&&i<400;i++){
            JSONObject source=files.getJSONObject(i);String user=source.optString("user"),path=source.optString("path");
            if(user.isEmpty()||path.isEmpty()||source.optLong("size")<=0||!Arrays.asList("mp3","flac","m4a","ogg","opus","webm","wav","aiff","aif","alac","aac","wma").contains(extension(path))||!seen.add(user+"\n"+path))continue;
            boolean related=TrackMatcher.relatedRemoteTitle(t,path);if(fromAlbum&&!related)continue;
            boolean exact=TrackMatcher.exactRemoteTitle(t,path),version=TrackMatcher.remoteVersions(t,path),duration=TrackMatcher.remoteDuration(t,source.optLong("duration")),artist=TrackMatcher.remoteArtist(t,path);
            int strict=TrackMatcher.remote(t,path,source.optLong("duration")),score=strict;
            if(score==0)score=Math.max(1,(related?(exact?70:55)+(artist?20:0):10)-(version?0:35)-(duration?0:25));
            List<String> warnings=new ArrayList<>();if(!artist)warnings.add("Artist name is not confirmed");if(!version)warnings.add("Recording version differs");if(!duration)warnings.add("Duration differs: wanted "+duration(t.duration)+", file "+duration(source.optLong("duration")));if(!exact)warnings.add("Title is not exact — compare the filename");
            // Cached album responses are shared across songs: never mutate their original JSON.
            JSONObject f=new JSONObject(source.toString());boolean album=TrackMatcher.albumInPath(t,path);String folder=folder(path);
            f.put("score",score);f.put("strictScore",strict);f.put("exactTitle",exact);f.put("compatibleRecording",version&&duration);f.put("warning",String.join(" · ",warnings));f.put("folder",folder);f.put("albumMatch",album);f.put("group",user+"\n"+folder);
            int quality=preference.equals("lossless")?(lossless(path)?20:0):preference.equals("mp3")?(extension(path).equals("mp3")?20:0):preference.equals("small")?(!lossless(path)?20:0):0;
            f.put("rank",score*100+(album?40:0)+(TrackMatcher.sameMastering(t,path)?25:0)+quality+(f.optInt("slots")>0?5:0));ranked.add(f);
        }
        ranked.sort((a,b)->{int score=Integer.compare(b.optInt("rank"),a.optInt("rank"));if(score!=0)return score;return preference.equals("small")?Long.compare(a.optLong("size"),b.optLong("size")):Integer.compare(b.optInt("bitrate"),a.optInt("bitrate"));});return ranked;
    }
    /** Keep leading matches plus alternate formats and peers, without storing all 400 replies. */
    public static JSONArray reviewChoices(List<JSONObject> ranked){
        Set<Integer> kept=new TreeSet<>();Set<String> formats=new HashSet<>(),peers=new HashSet<>();
        for(int i=0;i<Math.min(48,ranked.size());i++){kept.add(i);formats.add(extension(ranked.get(i).optString("path")));peers.add(ranked.get(i).optString("user"));}
        for(int i=48;i<ranked.size()&&kept.size()<60;i++){JSONObject file=ranked.get(i);if(formats.add(extension(file.optString("path")))){kept.add(i);peers.add(file.optString("user"));}}
        for(int i=48;i<ranked.size()&&kept.size()<60;i++){JSONObject file=ranked.get(i);if(peers.add(file.optString("user")))kept.add(i);}
        for(int i=48;i<ranked.size()&&kept.size()<60;i++)kept.add(i);JSONArray result=new JSONArray();for(int index:kept)result.put(ranked.get(index));return result;
    }
    public static String folder(String path){String clean=path.replace('\\','/');int n=clean.lastIndexOf('/');return n<0?"":clean.substring(0,n);}
    /** Automatic choices require a matching recording; manual cards retain all alternatives. */
    public static JSONObject autoChoice(ImportTrack track,List<JSONObject> ranked,String preference,boolean fallback,int minBitrate,long maxBytes,boolean freeOnly){
        JSONObject best=null;long bestRank=Long.MIN_VALUE;
        for(JSONObject file:ranked){String path=file.optString("path");
            if(!TrackMatcher.exactRemoteTitle(track,path)||!confirmedArtist(track,path)||!TrackMatcher.remoteVersions(track,path)||!TrackMatcher.remoteDuration(track,file.optLong("duration")))continue;
            if(file.optLong("size")<=0||file.optLong("size")>512L*1024*1024||maxBytes>0&&file.optLong("size")>maxBytes||freeOnly&&file.optInt("slots")<=0)continue;
            boolean preferred=preferred(file,preference);if(!fallback&&!preferred)continue;
            // Missing bitrate is not evidence of low quality; keep it available as a fallback.
            if(!lossless(path)&&minBitrate>0&&file.optInt("bitrate")>0&&file.optInt("bitrate")<minBitrate)continue;
            long score=(preferred?1_000_000L:0)+file.optInt("strictScore")*1000L+(file.optInt("slots")>0?300:0)+Math.min(320,file.optInt("bitrate"));
            if(preference.equals("small"))score-=Math.min(250,file.optLong("size")/(1024*1024));
            if(score>bestRank){best=file;bestRank=score;}
        }return best;
    }
    public static boolean preferred(JSONObject file,String preference){String path=file.optString("path");return preference.equals("lossless")?lossless(path):preference.equals("mp3")?extension(path).equals("mp3"):preference.equals("small")?!lossless(path):true;}
    private static boolean confirmedArtist(ImportTrack track,String path){String artist=TrackMatcher.normalize(TrackMatcher.primaryArtist(track.artist));if(artist.isEmpty())return true;for(String part:path.replace('\\','/').split("/")){String name=TrackMatcher.normalize(part).replaceFirst("^\\d{4} ","").replaceFirst("^\\d{1,3} ","");if(name.equals(artist)||name.startsWith(artist+" "))return true;}return false;}
    /** Merge only already matched results; raw native responses remain bounded to 400 files. */
    public static JSONArray merge(List<JSONObject> first,List<JSONObject> extra){JSONArray result=new JSONArray();Set<String> seen=new HashSet<>();for(List<JSONObject> part:Arrays.asList(first,extra))for(JSONObject f:part){if(result.length()>=400)return result;if(seen.add(f.optString("user")+"\n"+f.optString("path")))result.put(f);}return result;}
    /** A folder choice contains only explicit matches, never guesses for missing album tracks. */
    public static JSONArray albumGroups(List<ImportTrack> tracks)throws JSONException {
        Map<String,JSONObject> groups=new LinkedHashMap<>();Map<String,Set<String>> members=new HashMap<>();Map<String,Integer> totals=new HashMap<>();
        for(ImportTrack t:tracks){String album=TrackMatcher.albumKey(t);if(!album.isEmpty()&&!t.ready())totals.put(album,totals.getOrDefault(album,0)+1);}
        for(ImportTrack t:tracks){String album=TrackMatcher.albumKey(t);if(album.isEmpty()||t.ready()||t.id.isEmpty())continue;JSONArray options=new JSONArray(t.candidates);
            for(int i=0;i<options.length()&&i<60;i++){JSONObject candidate=options.getJSONObject(i);String user=candidate.optString("user"),folder=folder(candidate.optString("path"));if(user.isEmpty()||folder.isEmpty()||candidate.optInt("score")<70)continue;
                boolean exact=candidate.has("exactTitle")?candidate.optBoolean("exactTitle"):TrackMatcher.exactRemoteTitle(t,candidate.optString("path"));if(!exact)continue;
                if(!TrackMatcher.remoteVersions(t,candidate.optString("path"))||!TrackMatcher.remoteDuration(t,candidate.optLong("duration")))continue;
                String key=album+"\n"+user+"\n"+folder;JSONObject group=groups.get(key);
                if(group==null){if(groups.size()>=400)continue;group=new JSONObject().put("user",user).put("folder",folder).put("album",t.album).put("artist",TrackMatcher.primaryArtist(t.artist)).put("count",0).put("total",totals.getOrDefault(album,0)).put("size",0).put("slots",candidate.optInt("slots")).put("format",extension(candidate.optString("path")).toUpperCase(Locale.ROOT)).put("tracks",new JSONArray());groups.put(key,group);members.put(key,new HashSet<>());}
                if(group.getJSONArray("tracks").length()>=500||!members.get(key).add(t.id))continue;group.getJSONArray("tracks").put(new JSONObject().put("id",t.id).put("candidate",candidate));group.put("count",group.optInt("count")+1);group.put("size",group.optLong("size")+candidate.optLong("size"));
                if(!group.optString("format").equals(extension(candidate.optString("path")).toUpperCase(Locale.ROOT)))group.put("format","Mixed formats");
            }
        }
        List<JSONObject> sorted=new ArrayList<>();for(JSONObject group:groups.values())if(group.optInt("count")>=2)sorted.add(group);
        sorted.sort((a,b)->{int n=Integer.compare(b.optInt("count"),a.optInt("count"));if(n!=0)return n;return Integer.compare(b.optInt("slots"),a.optInt("slots"));});JSONArray result=new JSONArray();for(int i=0;i<Math.min(80,sorted.size());i++)result.put(sorted.get(i));return result;
    }
    public static String bytes(long size){if(size<1024)return size+" B";if(size<1048576)return String.format(Locale.ROOT,"%.0f KB",size/1024f);return String.format(Locale.ROOT,"%.1f MB",size/1048576f);}
    public static String duration(long ms){long s=ms/1000;return String.format(Locale.ROOT,"%d:%02d",s/60,s%60);}
    public static String label(JSONObject f){String path=f.optString("path").replace('\\','/');int split=path.lastIndexOf('/');String name=path.substring(split+1);String folder=split<0?"":path.substring(0,split);String warning=f.optString("warning");return name+"\n"+f.optString("user")+" · "+extension(path).toUpperCase(Locale.ROOT)+" · "+bytes(f.optLong("size"))+(f.optLong("duration")>0?" · "+duration(f.optLong("duration")):"")+(f.optInt("bitrate")>0?" · "+f.optInt("bitrate")+" kbps":"")+"\n"+(f.optInt("slots")>0?"Free slot":"Peer queue")+(f.optLong("speed")>0?" · "+bytes(f.optLong("speed"))+"/s":"")+(folder.isEmpty()?"":" · "+folder)+(warning.isEmpty()?"":"\n⚠ "+warning);}
}
