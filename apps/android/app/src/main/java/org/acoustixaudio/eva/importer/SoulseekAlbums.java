package org.acoustixaudio.eva.importer;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Album hints come from peer directories, without a separate metadata service. */
public final class SoulseekAlbums {
    private static final int MAX_GROUPS=80, MAX_FILES=500, MAX_INPUT=40000;
    private static final long MAX_FILE_BYTES=512L*1024*1024;
    private static final Pattern DISC=Pattern.compile("(?i)^(?:cd|disc|disk)\\s*0*(\\d{1,3})(?:\\s+(?:of)\\s+\\d{1,3})?(?:\\s+(?:bonus|bonus disc|bonus tracks))?$");
    private static final Pattern DISC_PREFIX=Pattern.compile("^(?:cd|disc|disk)\\s*0*(\\d{1,3})(?:\\s+(.+))?$");
    private static final Pattern BRACKETS=Pattern.compile("\\([^()]*\\)|\\[[^\\[\\]]*\\]|\\{[^{}]*\\}");
    private static final Set<String> GENERIC=new HashSet<>(Arrays.asList("music","my music","audio","downloads","download","soulseek","slsk","shares","shared","shared music","albums","album","singles","songs","tracks","collection","library","misc","miscellaneous","unknown","unknown album","various artists","музыка","альбомы","загрузки","разное","неизвестный альбом"));
    private static final Set<String> AUDIO=new HashSet<>(Arrays.asList("mp3","flac","m4a","ogg","opus","wav","aiff","aif","alac","aac","wma"));
    private static final Set<String> QUALITY=new HashSet<>(Arrays.asList("flac","mp3","m4a","ogg","opus","wav","aiff","aif","alac","aac","wma","lossless","lossy","web","cd","rip","cdrip","vinyl","digital","hi","res","hires","hd","hq","v0","v2","cbr","vbr","bit","bits","khz","hz","kbps"));
    private SoulseekAlbums() {}

    /** Mutable so the caller can accept an explicitly entered artist/album name. */
    public static final class Hint {
        public String artist="",album="",root="",user="",query="",warning="";
        public int disc;
        /** Original peer offer; paths inside it retain their original spelling. */
        public JSONObject seed;
    }

    /** An uncertain directory remains a hint with a warning and an empty album. */
    public static Hint infer(ImportTrack track,String remotePath) {
        if(remotePath==null||remotePath.endsWith("/")||remotePath.endsWith("\\"))return null;String path=cleanPath(remotePath);if(path.isEmpty())return null;
        int slash=path.lastIndexOf('/');if(slash<0||slash==path.length()-1)return null;
        Hint hint=new Hint();hint.artist=track==null?"":TrackMatcher.primaryArtist(track.artist);String parent=path.substring(0,slash);
        for(int depth=0;depth<24&&!parent.isEmpty();depth++){
            int split=parent.lastIndexOf('/');String leaf=parent.substring(split+1);
            if(!technical(leaf))break;int disc=disc(leaf);if(hint.disc==0&&disc>0)hint.disc=disc;parent=split<0?"":parent.substring(0,split);
        }
        if(parent.isEmpty())return null;hint.root=parent;String leaf=parent.substring(parent.lastIndexOf('/')+1);
        String album=albumName(leaf,hint.artist),normalized=TrackMatcher.normalize(album),artist=TrackMatcher.normalize(hint.artist);
        if(album.isEmpty()||generic(album)||normalized.equals(artist)){
            // A repeated artist directory can be a self-titled release, but it
            // cannot prove that without the user confirming its name.
            hint.warning="Folder does not clearly identify an album; enter or confirm its name";
        }else{
            hint.album=album;hint.query=query(hint.artist,album);
            if(hint.artist.isEmpty())hint.warning="Artist name is not known; confirm the release folder";
            else if(!TrackMatcher.remoteArtist(track,path))hint.warning="Artist name is not confirmed by this folder";
        }
        return hint;
    }

    /** Keep source order: choosing a song source also chooses its release first. */
    public static List<Hint> hints(ImportTrack track,JSONArray candidates)throws JSONException {
        List<Hint> result=new ArrayList<>();Set<String> seen=new HashSet<>();if(candidates==null)return result;
        for(int i=0;i<candidates.length()&&i<400&&result.size()<MAX_GROUPS;i++){
            JSONObject file=candidates.optJSONObject(i);if(file==null||!validAudio(file))continue;Hint hint=infer(track,file.optString("path"));
            if(hint==null)continue;hint.user=file.optString("user");if(!seen.add(hint.user+"\n"+hint.root))continue;hint.seed=new JSONObject(file.toString());result.add(hint);
        }
        return result;
    }

    /**
     * Search replies are samples, not proof of a complete album. All audio in
     * each release is included, even when it was absent from the input playlist.
     * Separate encodings remain separate choices rather than duplicate downloads.
     */
    public static List<JSONObject> groups(Hint wanted,JSONArray rawFiles)throws JSONException {
        List<JSONObject> result=new ArrayList<>();if(wanted==null||rawFiles==null)return result;
        Map<String,JSONObject> groups=new LinkedHashMap<>();Map<String,Set<String>> seen=new HashMap<>();boolean groupLimit=false;
        ImportTrack track=new ImportTrack("",wanted.artist,0);String identity=albumIdentity(wanted.album);
        for(int i=0;i<rawFiles.length()&&i<MAX_INPUT;i++){
            JSONObject source=rawFiles.optJSONObject(i);if(source==null||!validAudio(source))continue;String user=source.optString("user"),path=source.optString("path");Hint found=infer(track,path);if(found==null)continue;
            boolean sourceRoot=user.equals(wanted.user)&&contains(wanted.root,path);
            if(!sourceRoot&&(identity.isEmpty()||!identity.equals(albumIdentity(found.album))))continue;
            String root=sourceRoot?wanted.root:found.root,format=extension(path).toUpperCase(Locale.ROOT),key=user+"\n"+root+"\n"+format;
            JSONObject group=groups.get(key);if(group==null){
                if(groups.size()>=MAX_GROUPS){groupLimit=true;continue;}
                String warning=found.warning;group=new JSONObject().put("user",user).put("folder",root).put("album",wanted.album.isEmpty()?found.album:wanted.album).put("artist",wanted.artist).put("format",format).put("count",0).put("size",0).put("slots",source.optInt("slots")).put("speed",source.optLong("speed")).put("files",new JSONArray()).put("verified",false).put("truncated",false).put("source",sourceRoot).put("warning",warning);
                groups.put(key,group);seen.put(key,new HashSet<>());
            }
            if(!seen.get(key).add(cleanPath(path)))continue;JSONArray files=group.getJSONArray("files");
            if(files.length()>=MAX_FILES){group.put("truncated",true);continue;}
            JSONObject file=new JSONObject(source.toString());if(!file.has("disc")&&found.disc>0)file.put("disc",found.disc);files.put(file);group.put("count",files.length()).put("size",group.optLong("size")+source.optLong("size"));
        }
        String seedFormat=wanted.seed==null?"":extension(wanted.seed.optString("path")).toUpperCase(Locale.ROOT);
        for(JSONObject group:groups.values()){
            if(groupLimit||rawFiles.length()>MAX_INPUT)group.put("truncated",true);
            group.put("label",group.optInt("count")+" files found"+(group.optBoolean("truncated")?" (limit reached)":""));result.add(group);
        }
        result.sort((a,b)->{int source=Boolean.compare(b.optBoolean("source"),a.optBoolean("source"));if(source!=0)return source;return Boolean.compare(b.optString("format").equals(seedFormat),a.optString("format").equals(seedFormat));});return result;
    }

    /** Exact directory boundaries; only CD and format subdirectories are included. */
    public static boolean contains(String root,String remotePath) {
        root=cleanPath(root);String path=cleanPath(remotePath);if(root.isEmpty()||path.isEmpty()||!path.startsWith(root+"/"))return false;
        String relative=path.substring(root.length()+1);int slash=relative.lastIndexOf('/');if(slash<0)return !relative.isEmpty();
        for(String part:relative.substring(0,slash).split("/",-1))if(part.isEmpty()||!technical(part))return false;return slash<relative.length()-1;
    }

    /** Search text preserves Unicode spelling while dropping peer punctuation. */
    public static String query(String artist,String album) {
        if(album==null||album.trim().isEmpty())return "";String value=TrackMatcher.primaryArtist(artist==null?"":artist)+" "+TrackMatcher.canonicalAlbum(album);
        value=Normalizer.normalize(value,Normalizer.Form.NFKC).toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}\\p{M}]+"," ").trim();return value.length()>120?value.substring(0,120).trim():value;
    }

    private static String cleanPath(String path) {
        if(path==null||path.isEmpty()||path.length()>=4096||path.indexOf('\0')>=0)return "";String clean=path.replace('\\','/');
        for(String part:clean.split("/",-1))if(part.equals(".")||part.equals(".."))return "";while(clean.endsWith("/"))clean=clean.substring(0,clean.length()-1);return clean;
    }
    private static String extension(String path){int dot=path.lastIndexOf('.');return dot<0?"":path.substring(dot+1).toLowerCase(Locale.ROOT);}
    private static boolean validAudio(JSONObject file){String path=file.optString("path"),user=file.optString("user");long size=file.optLong("size");return !user.isEmpty()&&user.length()<256&&!cleanPath(path).isEmpty()&&AUDIO.contains(extension(path))&&size>0&&size<=MAX_FILE_BYTES;}
    private static int disc(String folder){String clean=TrackMatcher.normalize(folder);Matcher matcher=DISC.matcher(clean);if(!matcher.matches()){matcher=DISC_PREFIX.matcher(clean);if(!matcher.matches()||(matcher.group(2)!=null&&!technical(matcher.group(2))))return 0;}try{return Integer.parseInt(matcher.group(1));}catch(NumberFormatException ignored){return 0;}}
    private static boolean technical(String folder) {
        String clean=TrackMatcher.normalize(folder);if(clean.isEmpty())return false;if(DISC.matcher(clean).matches())return true;
        Matcher numbered=DISC_PREFIX.matcher(clean);if(numbered.matches()&&numbered.group(2)!=null)return technical(numbered.group(2));
        for(String token:clean.split(" "))if(!QUALITY.contains(token)&&!token.matches("(?:0|1|2|16|24|32|44|48|64|88|96|128|160|176|192|224|256|320)(?:bit|bits|khz|hz|kbps)?"))return false;return true;
    }
    private static boolean generic(String album){String clean=TrackMatcher.normalize(album);return GENERIC.contains(clean)||clean.matches("[a-z]")||album.startsWith("@@")||technical(album);}
    private static String albumIdentity(String album){return TrackMatcher.normalize(TrackMatcher.canonicalAlbum(album==null?"":album));}
    private static String albumName(String folder,String artist) {
        String clean=folder.trim();
        for(int pass=0;pass<3;pass++){
            Matcher brackets=BRACKETS.matcher(clean);StringBuffer out=new StringBuffer();while(brackets.find()){
                String inner=brackets.group().substring(1,brackets.group().length()-1).trim();boolean metadata=technical(inner)||inner.matches("(?:18|19|20)\\d{2}");brackets.appendReplacement(out,Matcher.quoteReplacement(metadata?" ":brackets.group()));
            }brackets.appendTail(out);clean=out.toString().replaceAll("\\s+"," ").trim();
            clean=clean.replaceFirst("^(?:18|19|20)\\d{2}(?:\\s*[-–—_.]\\s*|\\s+)","").trim();
            if(!artist.isEmpty())clean=clean.replaceFirst("(?iu)^"+Pattern.quote(artist)+"(?:\\s*[-–—_:]+\\s*|\\s+)","").trim();
            clean=clean.replaceFirst("(?:\\s*[-–—_.]\\s*|\\s+)(?:18|19|20)\\d{2}$","").trim();
            // Only technical suffixes are removed; Live/Remix/Deluxe stay visible.
            int separator=clean.lastIndexOf(" - ");if(separator>0&&technical(clean.substring(separator+3)))clean=clean.substring(0,separator).trim();
            String[] words=clean.split(" ");for(int n=1;n<words.length;n++){String suffix=String.join(" ",Arrays.copyOfRange(words,n,words.length));if(technical(suffix)&&suffix.matches("(?i).*\\b(?:flac|mp3|m4a|wav|aiff|alac|aac|ogg|opus|wma|lossless|vbr|cbr|\\d+(?:bit|kbps|khz))\\b.*")){clean=String.join(" ",Arrays.copyOfRange(words,0,n));break;}}
        }
        return clean.replaceAll("^[\\s\\-–—_:]+|[\\s\\-–—_:]+$","").trim();
    }
}
