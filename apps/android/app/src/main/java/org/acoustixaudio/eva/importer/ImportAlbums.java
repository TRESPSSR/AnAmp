package org.acoustixaudio.eva.importer;

import org.json.*;
import java.io.*;
import java.util.*;
import java.util.function.Consumer;

/** Bounded, read-only album suggestions. The user chooses albums before their tracklists are added. */
public final class ImportAlbums {
    private static final int MAX_ALBUMS=20,MAX_FIELD=180,MAX_LOOKUPS=40,MAX_REQUESTS=80;
    private static final long CACHE_AGE=60*60*1000L;
    private static final Map<String,Cached> CACHE=new LinkedHashMap<String,Cached>(128,0.75f,true){@Override protected boolean removeEldestEntry(Map.Entry<String,Cached> entry){return size()>128;}};
    private static final class Cached {final Album album;final long time=System.currentTimeMillis();Cached(Album album){this.album=album;}}
    public static final class Album {public String id,title,artist;public int songs;public String label(){return (artist.isEmpty()?"":artist+" — ")+title+(songs>0?" · "+songs+" tracks":"");}}
    public static final class Resolution {
        public final Map<String,Album> matches=new LinkedHashMap<>();
        public final List<Album> albums=new ArrayList<>();
        public int checked,unresolved,truncated;
        public String warning="";
    }
    /** Injectable read-only metadata transport for deterministic offline checks. */
    public interface CatalogReader {String read(String address)throws Exception;}
    private static final class Budget {
        int requests;final CatalogReader reader;Budget(CatalogReader reader){this.reader=reader;}
        JSONObject read(String address)throws Exception {
            checkInterrupted();if(requests>=MAX_REQUESTS)throw new LookupLimit();requests++;
            JSONObject result;try{result=new JSONObject(reader.read(address));}catch(JSONException error){throw new IOException("The public album catalog returned unreadable metadata",error);}
            checkInterrupted();if(result.has("error"))throw new IOException("The public album catalog is unavailable. Try again later or use an album link.");return result;
        }
    }
    private static final class LookupLimit extends IOException {}

    /** Public catalog metadata only. Artist is optional; the user chooses one returned edition. */
    public static List<Album> search(String artist,String title)throws Exception {
        checkInterrupted();String albumName=field(title,"Album title"),artistName=field(artist,"Artist");
        if(albumName.isEmpty())throw new IOException("Enter an album title; the artist is optional");
        List<Album> albums=searchPage(artistName,albumName);
        String clean=TrackMatcher.canonicalAlbum(albumName);
        if(albums.isEmpty()&&!clean.isEmpty()&&!clean.equals(albumName))albums=searchPage(artistName,clean);
        final String wanted=TrackMatcher.normalize(albumName),canonical=TrackMatcher.normalize(clean);
        albums.sort(Comparator.comparingInt(a->TrackMatcher.normalize(a.title).equals(wanted)?0:TrackMatcher.normalize(TrackMatcher.canonicalAlbum(a.title)).equals(canonical)?1:2));
        return albums;
    }
    private static List<Album> searchPage(String artist,String title)throws Exception {
        checkInterrupted();String query=(artist+" "+title).trim();
        JSONObject result=new JSONObject(ImportCatalog.get("https://api.deezer.com/search/album?q="+ImportWebCatalog.encode(query)+"&limit="+MAX_ALBUMS));
        checkInterrupted();if(result.has("error"))throw new IOException("The public album catalog is unavailable. Try again or paste an album link.");
        JSONArray rows=result.optJSONArray("data");if(rows==null)throw new IOException("The public album catalog returned an incomplete listing");
        Map<String,Album> albums=new LinkedHashMap<>();
        for(int i=0;i<Math.min(rows.length(),MAX_ALBUMS);i++){
            checkInterrupted();JSONObject row=rows.optJSONObject(i);if(row==null)continue;Album album=album(row,null,"");
            if(album!=null&&!album.title.isEmpty())albums.putIfAbsent(album.id,album);
        }
        return new ArrayList<>(albums.values());
    }
    private static String field(String value,String label)throws IOException {
        String clean=value==null?"":value.replaceAll("\\s+"," ").trim();
        if(clean.length()>MAX_FIELD)throw new IOException(label+" is too long (maximum "+MAX_FIELD+" characters)");return clean;
    }
    private static void checkInterrupted()throws InterruptedIOException {if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();}
    private static Album album(JSONObject row,JSONObject fallbackArtist,String defaultArtist){
        String id=row.optString("id");if(!id.matches("[0-9]+"))return null;
        JSONObject artist=row.optJSONObject("artist");if(artist==null)artist=fallbackArtist;
        Album album=new Album();album.id=id;album.title=row.optString("title");album.artist=artist==null?defaultArtist:artist.optString("name",defaultArtist);album.songs=Math.max(0,row.optInt("nb_tracks"));return album;
    }
    public static List<Album> suggest(List<ImportTrack> tracks,Consumer<String> progress)throws Exception {return resolve(tracks,progress).albums;}
    public static Resolution resolve(List<ImportTrack> tracks,Consumer<String> progress)throws Exception {return resolve(tracks,progress,DEFAULT_READER);}
    public static Resolution resolve(List<ImportTrack> tracks,Consumer<String> progress,CatalogReader reader)throws Exception {
        Resolution result=new Resolution();Budget budget=new Budget(reader);Map<String,Album> outcomes=new HashMap<>(),albums=new LinkedHashMap<>();int lookups=0;
        for(int index=0;index<tracks.size();index++){
            checkInterrupted();ImportTrack original=tracks.get(index);List<ImportTrack> identities=identities(original);
            String key=cacheKey(original,identities);Album found=null;boolean cached=outcomes.containsKey(key);
            if(cached)found=outcomes.get(key);else if(reader==DEFAULT_READER)found=cached(key);
            // The default overload below uses the shared success cache; injected
            // transports have independent results and never pollute it.
            if(found!=null)cached=true;
            if(!cached&&(lookups>=MAX_LOOKUPS||budget.requests>=MAX_REQUESTS)){result.truncated++;continue;}
            if(progress!=null)progress.accept("Checking album "+(result.checked+1)+" of "+tracks.size()+" · "+original.artist+" — "+original.title);
            try{
                if(!cached){lookups++;found=lookup(original,identities,budget);outcomes.put(key,found);if(found!=null&&reader==DEFAULT_READER)cache(key,found);}
            }catch(InterruptedIOException interrupted){throw interrupted;}
            catch(LookupLimit limit){result.truncated+=tracks.size()-index;break;}
            catch(Exception error){
                if(result.albums.isEmpty())throw new IOException("Album lookup could not reach the public catalog. "+message(error),error);
                result.warning="Album catalog lookup stopped: "+message(error);result.truncated+=tracks.size()-index;break;
            }
            result.checked++;
            if(found==null){result.unresolved++;continue;}
            if(!original.id.isEmpty())result.matches.put(original.id,copy(found));
            if(!albums.containsKey(found.id)){albums.put(found.id,found);result.albums.add(copy(found));}
        }
        if(result.truncated>0&&result.warning.isEmpty())result.warning="Checked "+result.checked+" songs · "+result.truncated+" not checked in this batch. Run album lookup on the remaining songs.";
        return result;
    }
    private static final CatalogReader DEFAULT_READER=ImportCatalog::get;
    private static Album cached(String key){synchronized(CACHE){Cached entry=CACHE.get(key);if(entry==null)return null;if(System.currentTimeMillis()-entry.time>CACHE_AGE){CACHE.remove(key);return null;}return copy(entry.album);}}
    private static void cache(String key,Album album){synchronized(CACHE){CACHE.put(key,new Cached(copy(album)));}}
    private static Album copy(Album original){Album copy=new Album();copy.id=original.id;copy.title=original.title;copy.artist=original.artist;copy.songs=original.songs;return copy;}
    private static String message(Exception error){String text=error.getMessage();return text==null||text.isEmpty()?"Try again later or paste an album link.":text;}
    private static String cacheKey(ImportTrack source,List<ImportTrack> identities){StringBuilder key=new StringBuilder(source.sourceId);for(ImportTrack identity:identities)key.append('\n').append(TrackMatcher.normalize(identity.artist)).append('\n').append(TrackMatcher.normalize(identity.title)).append('\n').append(TrackMatcher.normalize(identity.album));return key.toString();}
    private static Album lookup(ImportTrack original,List<ImportTrack> identities,Budget budget)throws Exception {
        if(original.sourceId.matches("deezer:[0-9]+")){
            // A source track ID identifies the actual record even if the
            // imported display artist/title labels are incomplete.
            JSONObject row=budget.read("https://api.deezer.com/track/"+original.sourceId.substring(7));JSONObject data=row.optJSONObject("album");
            if(data!=null){Album found=album(data,row.optJSONObject("artist"),original.artist);if(found!=null)return found;}
        }
        ImportTrack primary=identities.get(0);
        if(!original.album.trim().isEmpty()&&!primary.artist.isEmpty()){
            JSONObject page=budget.read("https://api.deezer.com/search/album?q="+ImportWebCatalog.encode(primary.artist+" "+original.album)+"&limit="+MAX_ALBUMS);
            JSONArray rows=rows(page);for(int i=0;i<rows.length();i++){JSONObject row=rows.optJSONObject(i);if(row==null)continue;Album found=album(row,null,primary.artist);if(found!=null&&same(found.title,original.album)&&same(cleanArtist(found.artist),primary.artist))return found;}
        }
        // Quoted artist:/track: queries currently return zero rows for known
        // available records. Literal combined words work with the public API.
        String query=(primary.artist+" "+primary.title).trim();
        Album found=trackPage(query,identities,budget);if(found!=null)return found;
        if(!primary.artist.isEmpty()&&!primary.title.isEmpty())return trackPage(primary.title,identities,budget);
        return null;
    }
    private static JSONArray rows(JSONObject page)throws IOException {JSONArray rows=page.optJSONArray("data");if(rows==null)throw new IOException("The public album catalog returned an incomplete listing");return rows;}
    private static Album trackPage(String query,List<ImportTrack> identities,Budget budget)throws Exception {
        if(query.isEmpty())return null;JSONObject page=budget.read("https://api.deezer.com/search?q="+ImportWebCatalog.encode(query)+"&limit="+MAX_ALBUMS);JSONArray rows=rows(page);Album found=null;int best=Integer.MIN_VALUE;
        for(int index=0;index<Math.min(rows.length(),MAX_ALBUMS);index++){
            JSONObject row=rows.optJSONObject(index);if(row==null)continue;JSONObject artist=row.optJSONObject("artist"),album=row.optJSONObject("album");if(artist==null||album==null)continue;
            ImportTrack candidate=new ImportTrack(row.optString("title_short",row.optString("title")),artist.optString("name"),row.optLong("duration")*1000);candidate.album=album.optString("title");
            // title_short drops meaningful live/remix labels on some rows, so
            // the full catalog title must retain those version distinctions.
            String full=row.optString("title");if(!full.isEmpty())candidate.title=full;
            for(int variant=0;variant<identities.size();variant++){
                int score=albumScore(identities.get(variant),candidate);if(score<80)continue;
                int rank=score-variant*2-(compilation(candidate.album)?8:0);
                if(rank>best){Album match=album(album,artist,candidate.artist);if(match!=null){best=rank;found=match;}}
            }
        }
        return found;
    }
    private static boolean compilation(String name){String value=" "+TrackMatcher.normalize(name)+" ";for(String label:new String[]{"greatest hits","best of","essential","anthology","collection","compilation"})if(value.contains(" "+label+" "))return true;return false;}
    private static String cleanArtist(String value){return TrackMatcher.primaryArtist(value).replaceFirst("(?i)(?:\\s*[-–—]\\s*topic|\\s*(?:official)?vevo|\\s+official)$","").trim();}
    private static String cleanTitle(String value){return TrackMatcher.canonicalTitle(value).replaceFirst("^\\s*\\d{1,3}[._]\\s+","").trim();}
    private static boolean same(String a,String b){String left=TrackMatcher.normalize(a),right=TrackMatcher.normalize(b);return left.equals(right)||(left.length()>4&&left.replace(" ","").equals(right.replace(" ","")));}
    private static List<ImportTrack> identities(ImportTrack original){
        List<ImportTrack> variants=new ArrayList<>();String artist=cleanArtist(original.artist),title=cleanTitle(original.title);
        String[] split=title.split("\\s+[-–—]\\s+",2);
        if(split.length==2){if(artist.isEmpty()){artist=cleanArtist(split[0]);title=cleanTitle(split[1]);}else if(same(cleanArtist(split[0]),artist))title=cleanTitle(split[1]);else if(same(cleanArtist(split[1]),artist))title=cleanTitle(split[0]);}
        addIdentity(variants,title,artist,original);
        // Swapped CSV columns and "Song — Artist" labels are checked against
        // both exact catalog fields; neither variant permits a cover artist.
        if(!artist.isEmpty()&&!title.isEmpty())addIdentity(variants,artist,cleanArtist(title),original);
        return variants;
    }
    private static void addIdentity(List<ImportTrack> variants,String title,String artist,ImportTrack source){ImportTrack variant=new ImportTrack(title,artist,source.duration);variant.album=source.album;variants.add(variant);}
    public static int albumScore(ImportTrack wanted,ImportTrack candidate){
        if(!same(cleanTitle(wanted.title),cleanTitle(candidate.title)))return 0;
        String expected=cleanArtist(wanted.artist);if(expected.isEmpty()||!same(cleanArtist(candidate.artist),expected))return 0;
        if(!wanted.album.isEmpty()&&!same(TrackMatcher.canonicalAlbum(wanted.album),TrackMatcher.canonicalAlbum(candidate.album)))return 0;
        int penalty=wanted.duration>0&&candidate.duration>0&&Math.abs(wanted.duration-candidate.duration)>Math.max(4000,wanted.duration/50)?3:0;
        return (wanted.album.isEmpty()?85:100)-penalty;
    }
}
