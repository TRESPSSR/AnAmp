package org.acoustixaudio.eva.importer;

import android.content.*;
import android.database.Cursor;
import android.database.sqlite.*;
import java.io.File;
import java.util.*;
import org.json.*;

/** Lazy, transactional storage shared with the isolated worker. No queue JSON is mutated by that process. */
public final class ImportStore extends SQLiteOpenHelper {
    public static final String DB="music-imports.db";
    public static final class Collection {
        public String id,title,source,note,playlist,status,message,phase;public long revision;public boolean published;
        public int total,ready,review,failed,queued,searching,downloading,step,steps,ordinal;
    }
    /** A chosen peer release is a transfer job, never a player playlist or catalog. */
    public static final class AlbumJob {
        public String id,parent,anchor,artist,album,peer,folder,variant,status,message;
        public int total,ready,failed,queued,downloading;
        public long bytes,size,created;
    }
    private final Context appContext;
    public ImportStore(Context context){
        super(context,DB,null,5);
        this.appContext=context.getApplicationContext()!=null?context.getApplicationContext():context;
        setWriteAheadLoggingEnabled(true);
    }
    @Override public SQLiteDatabase getWritableDatabase(){
        try{return super.getWritableDatabase();}
        catch(SQLiteException e){resetCorruptDb();return super.getWritableDatabase();}
    }
    @Override public SQLiteDatabase getReadableDatabase(){
        try{return super.getReadableDatabase();}
        catch(SQLiteException e){resetCorruptDb();return super.getReadableDatabase();}
    }
    private void resetCorruptDb(){
        if(appContext==null)return;
        File db=appContext.getDatabasePath(DB);
        if(db!=null){
            SQLiteDatabase.deleteDatabase(db);
            new File(db.getPath()+"-wal").delete();
            new File(db.getPath()+"-shm").delete();
            new File(db.getPath()+"-journal").delete();
        }
    }
    @Override public void onConfigure(SQLiteDatabase db){db.setForeignKeyConstraintsEnabled(true);try(Cursor busy=db.rawQuery("PRAGMA busy_timeout=5000",null)){busy.moveToFirst();}}
    @Override public void onCreate(SQLiteDatabase db){
        db.execSQL("CREATE TABLE collections(id TEXT PRIMARY KEY,title TEXT NOT NULL,source TEXT,note TEXT,playlist TEXT NOT NULL,revision INTEGER NOT NULL DEFAULT 1,published INTEGER NOT NULL DEFAULT 0,created INTEGER,status TEXT DEFAULT 'idle',message TEXT DEFAULT '',phase TEXT DEFAULT '',step INTEGER DEFAULT 0,steps INTEGER DEFAULT 0,ordinal INTEGER NOT NULL DEFAULT 0)");
        db.execSQL("CREATE TABLE tracks(id TEXT PRIMARY KEY,collection TEXT NOT NULL REFERENCES collections(id) ON DELETE CASCADE,ordinal INTEGER,title TEXT,artist TEXT,album TEXT,duration INTEGER,isrc TEXT,source_id TEXT,disc INTEGER,number INTEGER,uri TEXT DEFAULT '',state TEXT DEFAULT 'missing',peer TEXT DEFAULT '',path TEXT DEFAULT '',size INTEGER DEFAULT 0,bytes INTEGER DEFAULT 0,speed INTEGER DEFAULT 0,queue INTEGER DEFAULT -1,error TEXT DEFAULT '',candidates TEXT DEFAULT '[]',quality_badge TEXT DEFAULT '')");
        db.execSQL("CREATE INDEX track_order ON tracks(collection,ordinal)");
        db.execSQL("CREATE TABLE library(uri TEXT PRIMARY KEY,title TEXT,artist TEXT,album TEXT,duration INTEGER,size INTEGER,modified INTEGER,root TEXT,scan TEXT)");
        db.execSQL("CREATE TABLE settings(key TEXT PRIMARY KEY,value TEXT)");
        createAlbumTables(db);
    }
    @Override public void onUpgrade(SQLiteDatabase db,int old,int next){
        if(old<2){db.execSQL("ALTER TABLE tracks ADD COLUMN speed INTEGER DEFAULT 0");db.execSQL("ALTER TABLE tracks ADD COLUMN queue INTEGER DEFAULT -1");db.execSQL("ALTER TABLE collections ADD COLUMN phase TEXT DEFAULT ''");db.execSQL("ALTER TABLE collections ADD COLUMN step INTEGER DEFAULT 0");db.execSQL("ALTER TABLE collections ADD COLUMN steps INTEGER DEFAULT 0");}
        if(old<3&&next>=3)createAlbumTables(db);
        if(old<4&&next>=4){
            try{db.execSQL("ALTER TABLE tracks ADD COLUMN quality_badge TEXT DEFAULT ''");}catch(SQLiteException ignored){}
            try{db.execSQL("ALTER TABLE album_files ADD COLUMN quality_badge TEXT DEFAULT ''");}catch(SQLiteException ignored){}
        }
        if(old<5&&next>=5){
            try{db.execSQL("ALTER TABLE collections ADD COLUMN ordinal INTEGER NOT NULL DEFAULT 0");}catch(SQLiteException ignored){}
            try(Cursor c=db.rawQuery("SELECT id FROM collections ORDER BY created DESC",null)){
                int idx=0;
                while(c.moveToNext()){
                    ContentValues v=new ContentValues();v.put("ordinal",idx++);
                    db.update("collections",v,"id=?",new String[]{c.getString(0)});
                }
            }
        }
    }
    private static void createAlbumTables(SQLiteDatabase db){
        db.execSQL("CREATE TABLE album_jobs(id TEXT PRIMARY KEY,parent TEXT NOT NULL REFERENCES collections(id) ON DELETE CASCADE,anchor TEXT,artist TEXT,album TEXT,peer TEXT NOT NULL,folder TEXT NOT NULL,selection TEXT NOT NULL,variant TEXT DEFAULT '',status TEXT NOT NULL DEFAULT 'queued',message TEXT DEFAULT '',created INTEGER,UNIQUE(parent,peer,folder,selection))");
        db.execSQL("CREATE TABLE album_files(id TEXT PRIMARY KEY,job TEXT NOT NULL REFERENCES album_jobs(id) ON DELETE CASCADE,ordinal INTEGER,title TEXT,artist TEXT,album TEXT,duration INTEGER,isrc TEXT,source_id TEXT,disc INTEGER,number INTEGER,uri TEXT DEFAULT '',state TEXT DEFAULT 'queued',peer TEXT DEFAULT '',path TEXT DEFAULT '',size INTEGER DEFAULT 0,bytes INTEGER DEFAULT 0,speed INTEGER DEFAULT 0,queue INTEGER DEFAULT -1,error TEXT DEFAULT '',candidates TEXT DEFAULT '[]',quality_badge TEXT DEFAULT '',UNIQUE(job,path))");
        db.execSQL("CREATE INDEX album_file_order ON album_files(job,ordinal)");
        db.execSQL("CREATE INDEX album_job_parent ON album_jobs(parent,created)");
    }
    public String create(ImportCatalog.Plan plan){
        if(plan.title.length()>160)plan.title=plan.title.substring(0,160);for(ImportTrack t:plan.tracks){t.title=trim(t.title,512);t.artist=trim(t.artist,256);t.album=trim(t.album,512);t.sourceId=trim(t.sourceId,2048);}
        if(plan.tracks.size()>10000)throw new IllegalArgumentException("Playlist size is invalid");SQLiteDatabase db=getWritableDatabase();db.beginTransaction();
        try{
            String key=identity(plan),existing=setting(key,"");if(!existing.isEmpty())try(Cursor found=db.rawQuery("SELECT id FROM collections WHERE id=?",new String[]{existing})){if(found.moveToFirst()){db.setTransactionSuccessful();return existing;}}
            try(Cursor count=db.rawQuery("SELECT count(*) FROM collections",null)){count.moveToFirst();if(count.getInt(0)>=50)throw new IllegalStateException("Your import collection can hold 50 playlists. Remove an older import first.");}
            int nextOrd=0;try(Cursor ordC=db.rawQuery("SELECT COALESCE(MAX(ordinal),-1)+1 FROM collections",null)){if(ordC.moveToFirst())nextOrd=ordC.getInt(0);}
            String id=UUID.randomUUID().toString();ContentValues c=new ContentValues();c.put("id",id);c.put("title",plan.title);c.put("source",plan.source);c.put("note",plan.note);c.put("playlist",UUID.randomUUID().toString());c.put("created",System.currentTimeMillis());c.put("ordinal",nextOrd);db.insertOrThrow("collections",null,c);
            for(int i=0;i<plan.tracks.size();i++){ImportTrack t=plan.tracks.get(i);if(t.id.isEmpty())t.id=UUID.randomUUID().toString();t.ordinal=i;ContentValues row=values(t);row.put("collection",id);db.insertOrThrow("tracks",null,row);}
            putSetting(key,id);db.setTransactionSuccessful();return id;
        }finally{db.endTransaction();}
    }
    private static String trim(String value,int limit){return value.substring(0,Math.min(limit,value.length()));}
    private static String identity(ImportCatalog.Plan plan){try{java.security.MessageDigest digest=java.security.MessageDigest.getInstance("SHA-256");digest.update(plan.source.getBytes(java.nio.charset.StandardCharsets.UTF_8));for(ImportTrack t:plan.tracks)digest.update(("\0"+t.title+"\0"+t.artist+"\0"+t.album+"\0"+t.duration+"\0"+t.sourceId+"\0"+t.uri).getBytes(java.nio.charset.StandardCharsets.UTF_8));StringBuilder hex=new StringBuilder("seen.");for(byte b:digest.digest())hex.append(String.format(java.util.Locale.ROOT,"%02x",b&255));return hex.toString();}catch(java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}}
    private static ContentValues values(ImportTrack t){ContentValues v=new ContentValues();v.put("id",t.id);v.put("ordinal",t.ordinal);v.put("title",t.title);v.put("artist",t.artist);v.put("album",t.album);v.put("duration",t.duration);v.put("isrc",t.isrc);v.put("source_id",t.sourceId);v.put("disc",t.disc);v.put("number",t.number);v.put("uri",t.uri);v.put("state",t.state);v.put("peer",t.peer);v.put("path",t.path);v.put("size",t.size);v.put("bytes",t.bytes);v.put("speed",t.speed);v.put("queue",t.queue);v.put("error",t.error);v.put("candidates",t.candidates);v.put("quality_badge",t.qualityBadge==null?"":t.qualityBadge);return v;}
    public List<Collection> collections(boolean published){
        List<Collection> result=new ArrayList<>();try(Cursor c=getReadableDatabase().query("collections",null,published?"published=1":null,null,null,null,"ordinal ASC, created DESC")){while(c.moveToNext())result.add(collection(c));}return result;
    }
    public void moveCollection(int fromIndex,int toIndex){
        if(fromIndex==toIndex)return;
        List<Collection> all=collections(false);
        if(fromIndex<0||toIndex<0||fromIndex>=all.size()||toIndex>=all.size())return;
        Collection moved=all.remove(fromIndex);
        all.add(toIndex,moved);
        List<String> ids=new ArrayList<>(all.size());
        for(Collection item:all)ids.add(item.id);
        reorderCollections(ids);
    }
    public void reorderCollections(List<String> orderedIds){
        if(orderedIds==null||orderedIds.isEmpty())return;
        SQLiteDatabase db=getWritableDatabase();db.beginTransaction();try{
            for(int i=0;i<orderedIds.size();i++){
                ContentValues v=new ContentValues();v.put("ordinal",i);
                db.update("collections",v,"id=?",new String[]{orderedIds.get(i)});
            }
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }
    public Collection collectionByPlaylist(String playlistId){
        if(playlistId==null||playlistId.isEmpty())return null;
        try(Cursor c=getReadableDatabase().query("collections",new String[]{"id"},"playlist=?",new String[]{playlistId},null,null,null,"1")){
            return c.moveToFirst()?collection(c.getString(0)):null;
        }
    }
    /** Ensures a player playlist exists and matches the live player's tracks while preserving pending staging requests. */
    public String syncFromPlayerPlaylist(String playlistId,String title,List<ImportTrack> playerTracks){
        if(playlistId==null||!playlistId.matches("[a-f0-9-]{36}"))return "";
        String cleanTitle=trim(title==null||title.trim().isEmpty()?"Playlist":title.trim(),160);
        SQLiteDatabase db=getWritableDatabase();db.beginTransaction();try{
            String existingId="";String status="idle";
            try(Cursor c=db.query("collections",new String[]{"id","status"},"playlist=?",new String[]{playlistId},null,null,null,"1")){
                if(c.moveToFirst()){existingId=c.getString(0);status=c.getString(1);}
            }
            if(existingId.isEmpty()){
                try(Cursor count=db.rawQuery("SELECT count(*) FROM collections",null)){count.moveToFirst();if(count.getInt(0)>=50)return "";}
                int nextOrd=0;try(Cursor ordC=db.rawQuery("SELECT COALESCE(MAX(ordinal),-1)+1 FROM collections",null)){if(ordC.moveToFirst())nextOrd=ordC.getInt(0);}
                String id=UUID.randomUUID().toString();
                ContentValues col=new ContentValues();
                col.put("id",id);col.put("title",cleanTitle);col.put("source","Player playlist");col.put("note","");
                col.put("playlist",playlistId);col.put("revision",1);col.put("published",1);col.put("created",System.currentTimeMillis());col.put("ordinal",nextOrd);
                db.insertOrThrow("collections",null,col);
                for(int i=0;i<playerTracks.size();i++){
                    ImportTrack t=playerTracks.get(i);
                    if(t.id.isEmpty())t.id=UUID.randomUUID().toString();
                    t.ordinal=i;t.title=trim(t.title,512);t.artist=trim(t.artist,256);t.album=trim(t.album,512);
                    ContentValues row=values(t);row.put("collection",id);db.insertOrThrow("tracks",null,row);
                }
                db.setTransactionSuccessful();return id;
            }
            ContentValues colUp=new ContentValues();colUp.put("title",cleanTitle);colUp.put("published",1);
            db.update("collections",colUp,"id=?",new String[]{existingId});
            if(!"running".equals(status)){
                List<ImportTrack> current=tracks(existingId);
                Map<String,ImportTrack> bySourceId=new HashMap<>(),byUri=new HashMap<>();
                List<ImportTrack> stagingPending=new ArrayList<>();
                boolean changed=false;
                for(ImportTrack old:current){
                    if(old.ready()){
                        if(!old.sourceId.isEmpty())bySourceId.putIfAbsent(old.sourceId,old);
                        if(!old.uri.isEmpty())byUri.putIfAbsent(old.uri,old);
                    }else{
                        stagingPending.add(old);
                    }
                }
                Set<String> keptIds=new HashSet<>();
                List<ImportTrack> ordered=new ArrayList<>(playerTracks.size()+stagingPending.size());
                for(ImportTrack incoming:playerTracks){
                    ImportTrack match=(!incoming.sourceId.isEmpty()?bySourceId.get(incoming.sourceId):null);
                    if(match==null&&!incoming.uri.isEmpty())match=byUri.get(incoming.uri);
                    if(match==null&&incoming.id!=null&&!incoming.id.isEmpty()){
                        for(ImportTrack old:current)if(old.id.equals(incoming.id)&&old.ready()){match=old;break;}
                    }
                    if(match!=null&&keptIds.add(match.id)){
                        match.ordinal=ordered.size();
                        ordered.add(match);
                    }else{
                        ImportTrack fresh=new ImportTrack(trim(incoming.title,512),trim(incoming.artist,256),incoming.duration);
                        fresh.id=incoming.id!=null&&incoming.id.matches("[a-f0-9-]{36}")&&!keptIds.contains(incoming.id)?incoming.id:UUID.randomUUID().toString();
                        fresh.album=trim(incoming.album,512);fresh.sourceId=trim(incoming.sourceId,2048);
                        fresh.disc=incoming.disc;fresh.number=incoming.number;fresh.uri=incoming.uri;fresh.state="local";
                        fresh.ordinal=ordered.size();keptIds.add(fresh.id);
                        ContentValues row=values(fresh);row.put("collection",existingId);db.insertOrThrow("tracks",null,row);
                        ordered.add(fresh);
                        changed=true;
                    }
                }
                for(ImportTrack old:current){
                    if(old.ready()&&!keptIds.contains(old.id)){
                        db.delete("tracks","id=? AND collection=?",new String[]{old.id,existingId});
                        changed=true;
                    }
                }
                for(ImportTrack pending:stagingPending){
                    pending.ordinal=ordered.size();
                    ordered.add(pending);
                }
                for(int i=0;i<ordered.size();i++){
                    ImportTrack t=ordered.get(i);
                    ContentValues v=new ContentValues();v.put("ordinal",i);
                    int updated=db.update("tracks",v,"id=? AND collection=? AND ordinal<>?",new String[]{t.id,existingId,Integer.toString(i)});
                    if(updated>0)changed=true;
                }
                if(changed)db.execSQL("UPDATE collections SET revision=revision+1 WHERE id=?",new Object[]{existingId});
            }
            db.setTransactionSuccessful();return existingId;
        }finally{db.endTransaction();}
    }
    public void removeByPlaylist(String playlistId){
        if(playlistId==null||playlistId.isEmpty())return;
        SQLiteDatabase db=getWritableDatabase();db.beginTransaction();try{
            db.delete("collections","playlist=? AND status<>'running'",new String[]{playlistId});
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }
    public Collection collection(String id){try(Cursor c=getReadableDatabase().query("collections",null,"id=?",new String[]{id},null,null,null)){if(!c.moveToFirst())return null;Collection item=collection(c);try(Cursor n=getReadableDatabase().rawQuery("SELECT count(*),sum(CASE WHEN state IN ('local','done') AND uri<>'' THEN 1 ELSE 0 END),sum(CASE WHEN state='review' THEN 1 ELSE 0 END),sum(CASE WHEN state='failed' AND path='' THEN 1 ELSE 0 END),sum(CASE WHEN state IN ('queued','paused','failed') AND path<>'' AND uri='' THEN 1 ELSE 0 END),sum(CASE WHEN state='searching' THEN 1 ELSE 0 END),sum(CASE WHEN state='downloading' THEN 1 ELSE 0 END) FROM tracks WHERE collection=?",new String[]{id})){n.moveToFirst();item.total=n.getInt(0);item.ready=n.getInt(1);item.review=n.getInt(2);item.failed=n.getInt(3);item.queued=n.getInt(4);item.searching=n.getInt(5);item.downloading=n.getInt(6);}return item;}}
    private static Collection collection(Cursor c){Collection v=new Collection();v.id=s(c,"id");v.title=s(c,"title");v.source=s(c,"source");v.note=s(c,"note");v.playlist=s(c,"playlist");v.revision=l(c,"revision");v.published=l(c,"published")==1;v.status=s(c,"status");v.message=s(c,"message");v.phase=s(c,"phase");v.step=(int)l(c,"step");v.steps=(int)l(c,"steps");int oi=c.getColumnIndex("ordinal");v.ordinal=oi>=0?(int)c.getLong(oi):0;return v;}
    public List<ImportTrack> tracks(String id){List<ImportTrack> result=new ArrayList<>();try(Cursor c=trackCursor(id)){while(c.moveToNext())result.add(track(c));}return result;}
    public Cursor trackCursor(String id){return getReadableDatabase().query("tracks",null,"collection=?",new String[]{id},null,null,"ordinal");}
    public ImportTrack trackById(String id){try(Cursor c=getReadableDatabase().query("tracks",null,"id=?",new String[]{id},null,null,null)){return c.moveToFirst()?track(c):null;}}
    public static ImportTrack track(Cursor c){ImportTrack t=new ImportTrack();t.id=s(c,"id");t.ordinal=(int)l(c,"ordinal");t.title=s(c,"title");t.artist=s(c,"artist");t.album=s(c,"album");t.duration=l(c,"duration");t.isrc=s(c,"isrc");t.sourceId=s(c,"source_id");t.disc=(int)l(c,"disc");t.number=(int)l(c,"number");t.uri=s(c,"uri");t.state=s(c,"state");t.peer=s(c,"peer");t.path=s(c,"path");t.size=l(c,"size");t.bytes=l(c,"bytes");t.speed=l(c,"speed");t.queue=(int)l(c,"queue");t.error=s(c,"error");t.candidates=s(c,"candidates");int qi=c.getColumnIndex("quality_badge");if(qi>=0){String qb=c.getString(qi);t.qualityBadge=qb==null?"":qb;}return t;}
    public void update(String collection,ImportTrack t){SQLiteDatabase db=getWritableDatabase();db.beginTransaction();try{db.update("tracks",values(t),"id=? AND collection=?",new String[]{t.id,collection});if(t.ready())db.execSQL("UPDATE collections SET revision=revision+1 WHERE id=?",new Object[]{collection});db.setTransactionSuccessful();}finally{db.endTransaction();}}
    /** Fill metadata without writing an old snapshot over a selected file or transfer progress. */
    public boolean fillAlbum(String collection,String id,String title,String artist,String album){
        String name=trim(album,512);if(name.isEmpty())return false;SQLiteDatabase db=getWritableDatabase();db.beginTransaction();try{
            ContentValues value=new ContentValues();value.put("album",name);
            int changed=db.update("tracks",value,"collection=? AND id=? AND title=? AND artist=? AND trim(album)=''",new String[]{collection,id,title,artist});
            if(changed>0)db.execSQL("UPDATE collections SET revision=revision+1 WHERE id=?",new Object[]{collection});db.setTransactionSuccessful();return changed>0;
        }finally{db.endTransaction();}
    }
    public void progress(String id,long bytes,long size){progress(id,bytes,size,0,-1);}
    public void progress(String id,long bytes,long size,long speed,int queue){ContentValues v=new ContentValues();v.put("bytes",bytes);v.put("size",size);v.put("speed",speed);v.put("queue",queue);getWritableDatabase().update("tracks",v,"id=?",new String[]{id});}
    /** Seed the complete, verified release once. No search requests or playlists are created. */
    public String createAlbumJob(String parent,String anchor,String artist,String album,String peer,String folder,JSONArray files)throws JSONException {
        if(peer==null||peer.trim().isEmpty()||peer.length()>256||peer.chars().anyMatch(c->c<32||c==127))throw new IllegalArgumentException("Invalid peer");
        String root=albumPath(folder);if(root.isEmpty()||root.length()>4096)throw new IllegalArgumentException("Invalid album folder");
        if(files==null||files.length()==0||files.length()>500)throw new IllegalArgumentException("An album must contain 1 to 500 audio files");
        List<ImportTrack> seeds=new ArrayList<>();Set<String> paths=new HashSet<>(),formats=new TreeSet<>();long total=0;
        for(int i=0;i<files.length();i++){
            JSONObject file=files.getJSONObject(i);String user=file.optString("user"),path=file.optString("path"),normalized=albumPath(path);long size=file.optLong("size");
            if(!peer.equals(user)||!albumFileInFolder(root,normalized)||!albumAudio(normalized)||size<=0||size>512L*1024*1024)throw new IllegalArgumentException("The release contains a file outside its selected audio folder");
            if(!paths.add(normalized))throw new IllegalArgumentException("The release contains duplicate files");
            formats.add(normalized.substring(normalized.lastIndexOf('.')+1).toUpperCase(Locale.ROOT));
            total+=size;if(total>8L*1024*1024*1024)throw new IllegalArgumentException("The release is larger than 8 GB");
            ImportTrack t=new ImportTrack();t.id=UUID.randomUUID().toString();t.ordinal=seeds.size();t.peer=peer;t.path=path;t.size=size;t.state="queued";
            t.title=trim(file.optString("title",ImportText.baseName(path).replaceFirst("^\\d{1,3}[ ._-]+","")),512);t.artist=trim(artist==null?"":artist,256);t.album=trim(album==null?"":album,512);t.duration=Math.max(0,file.optLong("duration"));t.number=file.optInt("number",t.ordinal+1);t.disc=file.optInt("disc",0);seeds.add(t);
        }
        String selection=albumSelection(seeds),variant=String.join(" / ",formats);SQLiteDatabase db=getWritableDatabase();db.beginTransaction();try{
            if(collection(parent)==null)throw new IllegalArgumentException("This import was removed");
            if(anchor!=null&&!anchor.isEmpty())try(Cursor c=db.rawQuery("SELECT 1 FROM tracks WHERE id=? AND collection=?",new String[]{anchor,parent})){if(!c.moveToFirst())throw new IllegalArgumentException("The original song was removed");}
            try(Cursor c=db.rawQuery("SELECT id FROM album_jobs WHERE parent=? AND peer=? AND folder=? AND selection=?",new String[]{parent,peer,root,selection})){if(c.moveToFirst()){db.setTransactionSuccessful();return c.getString(0);}}
            try(Cursor c=db.rawQuery("SELECT count(*) FROM album_jobs WHERE parent=?",new String[]{parent})){c.moveToFirst();if(c.getInt(0)>=100)throw new IllegalStateException("This import already has 100 album downloads");}
            String id=UUID.randomUUID().toString();ContentValues v=new ContentValues();v.put("id",id);v.put("parent",parent);v.put("anchor",anchor==null?"":anchor);v.put("artist",trim(artist==null?"":artist,256));v.put("album",trim(album==null?"":album,512));v.put("peer",peer);v.put("folder",root);v.put("selection",selection);v.put("variant",variant);v.put("status","queued");v.put("message",seeds.size()+" album files selected");v.put("created",System.currentTimeMillis());db.insertOrThrow("album_jobs",null,v);
            for(ImportTrack t:seeds){ContentValues row=values(t);row.put("job",id);db.insertOrThrow("album_files",null,row);}db.setTransactionSuccessful();return id;
        }finally{db.endTransaction();}
    }
    private static String albumSelection(List<ImportTrack> files){try{java.security.MessageDigest digest=java.security.MessageDigest.getInstance("SHA-256");List<String> keys=new ArrayList<>();for(ImportTrack t:files)keys.add(albumPath(t.path)+"\n"+t.size);Collections.sort(keys);for(String key:keys)digest.update((key+"\0").getBytes(java.nio.charset.StandardCharsets.UTF_8));StringBuilder hex=new StringBuilder();for(byte b:digest.digest())hex.append(String.format(Locale.ROOT,"%02x",b&255));return hex.toString();}catch(java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}}
    private static String albumPath(String path){
        if(path==null||path.isEmpty()||path.length()>4096||path.chars().anyMatch(c->c<32||c==127))return "";String value=path.replace('\\','/');while(value.endsWith("/"))value=value.substring(0,value.length()-1);
        String body=value.replaceFirst("^/+","");if(body.isEmpty()||body.contains("//"))return "";for(String part:body.split("/"))if(part.isEmpty()||part.equals(".")||part.equals(".."))return "";return value;
    }
    private static boolean albumAudio(String path){return path.toLowerCase(Locale.ROOT).matches(".*\\.(?:mp3|flac|ogg|opus|m4a|wav|aiff|aif|aac|alac|wma)$");}
    private static boolean albumFileInFolder(String root,String path){
        return SoulseekAlbums.contains(root,path);
    }
    public List<AlbumJob> albumJobs(String parent){List<AlbumJob> jobs=new ArrayList<>();try(Cursor c=getReadableDatabase().query("album_jobs",new String[]{"id"},"parent=?",new String[]{parent},null,null,"created DESC")){while(c.moveToNext()){AlbumJob job=albumJob(c.getString(0));if(job!=null)jobs.add(job);}}return jobs;}
    public AlbumJob albumJob(String id){try(Cursor c=getReadableDatabase().query("album_jobs",null,"id=?",new String[]{id},null,null,null)){if(!c.moveToFirst())return null;AlbumJob j=new AlbumJob();j.id=s(c,"id");j.parent=s(c,"parent");j.anchor=s(c,"anchor");j.artist=s(c,"artist");j.album=s(c,"album");j.peer=s(c,"peer");j.folder=s(c,"folder");j.variant=s(c,"variant");j.status=s(c,"status");j.message=s(c,"message");j.created=l(c,"created");
        try(Cursor n=getReadableDatabase().rawQuery("SELECT count(*),sum(CASE WHEN state='done' AND uri<>'' THEN 1 ELSE 0 END),sum(CASE WHEN state='failed' THEN 1 ELSE 0 END),sum(CASE WHEN state IN ('queued','paused') THEN 1 ELSE 0 END),sum(CASE WHEN state='downloading' THEN 1 ELSE 0 END),sum(bytes),sum(size) FROM album_files WHERE job=?",new String[]{id})){n.moveToFirst();j.total=n.getInt(0);j.ready=n.getInt(1);j.failed=n.getInt(2);j.queued=n.getInt(3);j.downloading=n.getInt(4);j.bytes=n.getLong(5);j.size=n.getLong(6);}return j;}}
    public List<ImportTrack> albumFiles(String id){List<ImportTrack> result=new ArrayList<>();try(Cursor c=getReadableDatabase().query("album_files",null,"job=?",new String[]{id},null,null,"ordinal")){while(c.moveToNext())result.add(track(c));}return result;}
    public ImportTrack albumFileById(String id){try(Cursor c=getReadableDatabase().query("album_files",null,"id=?",new String[]{id},null,null,null)){return c.moveToFirst()?track(c):null;}}
    public void updateAlbumFile(String job,ImportTrack file){getWritableDatabase().update("album_files",values(file),"id=? AND job=?",new String[]{file.id,job});}
    public void albumFileProgress(String id,long bytes,long size,long speed,int queue){ContentValues v=new ContentValues();v.put("bytes",bytes);v.put("size",size);v.put("speed",speed);v.put("queue",queue);getWritableDatabase().update("album_files",v,"id=?",new String[]{id});}
    public void albumJobState(String id,String state,String message){ContentValues v=new ContentValues();v.put("status",state);v.put("message",message);getWritableDatabase().update("album_jobs",v,"id=?",new String[]{id});}
    public void pauseAlbumJob(String id){getWritableDatabase().execSQL("UPDATE album_files SET state='paused',speed=0 WHERE job=? AND state IN ('downloading','queued')",new Object[]{id});albumJobState(id,"paused","Paused. The chosen release and partial files are saved.");}
    public void recoverAlbumJob(String id){getWritableDatabase().execSQL("UPDATE album_files SET state='queued',speed=0,queue=-1 WHERE job=? AND state IN ('downloading','paused','failed') AND uri=''",new Object[]{id});}
    /** Fresh conditional updates protect existing requests, choices, ordering and playlist identities. */
    public List<String> linkAlbumFile(String jobId,ImportTrack file){
        List<String> linked=new ArrayList<>();if(!file.ready())return linked;SQLiteDatabase db=getWritableDatabase();db.beginTransaction();try{
            AlbumJob job=albumJob(jobId);if(job==null)return linked;
            for(ImportTrack wanted:tracks(job.parent)){
                if(wanted.ready()||(!wanted.path.isEmpty()&&(!wanted.path.equals(file.path)||!wanted.peer.equals(file.peer))))continue;
                if(!TrackMatcher.exactRemoteTitle(wanted,file.path)||!TrackMatcher.remoteVersions(wanted,file.path)||!TrackMatcher.remoteDuration(wanted,file.duration)||!TrackMatcher.remoteArtist(wanted,file.path))continue;
                String wantedArtist=TrackMatcher.normalize(TrackMatcher.primaryArtist(wanted.artist)),foundArtist=TrackMatcher.normalize(TrackMatcher.primaryArtist(file.artist));
                if(wantedArtist.isEmpty()||!wantedArtist.equals(foundArtist))continue;
                ContentValues v=new ContentValues();v.put("uri",file.uri);v.put("state","done");v.put("peer",file.peer);v.put("path",file.path);v.put("size",file.size);v.put("bytes",file.size);v.put("speed",0);v.put("queue",-1);v.put("error","");v.put("quality_badge",file.qualityBadge==null?"":file.qualityBadge);if(wanted.album.trim().isEmpty())v.put("album",file.album);if(wanted.duration<=0)v.put("duration",file.duration);
                int updated=db.update("tracks",v,"id=? AND collection=? AND uri=? AND peer=? AND path=?",new String[]{wanted.id,job.parent,wanted.uri,wanted.peer,wanted.path});if(updated>0)linked.add(wanted.id);
            }
            if(!linked.isEmpty())db.execSQL("UPDATE collections SET revision=revision+1 WHERE id=?",new Object[]{job.parent});db.setTransactionSuccessful();return linked;
        }finally{db.endTransaction();}
    }
    public void job(String id,String state,String message){ContentValues v=new ContentValues();v.put("status",state);v.put("message",message);getWritableDatabase().update("collections",v,"id=?",new String[]{id});}
    public void stage(String id,String phase,int step,int steps){ContentValues v=new ContentValues();v.put("phase",phase);v.put("step",step);v.put("steps",steps);getWritableDatabase().update("collections",v,"id=?",new String[]{id});}
    public void recover(String id){getWritableDatabase().execSQL("UPDATE tracks SET state=CASE WHEN path<>'' THEN 'queued' ELSE 'missing' END WHERE collection=? AND state IN ('searching','downloading','paused')",new Object[]{id});}
    public void pause(String id){getWritableDatabase().execSQL("UPDATE tracks SET state='paused' WHERE collection=? AND state IN ('searching','downloading','queued')",new Object[]{id});job(id,"paused","Paused. Your files and progress are saved.");}
    public void publish(String id){getWritableDatabase().execSQL("UPDATE collections SET published=1,revision=revision+1 WHERE id=?",new Object[]{id});}
    /** Append search requests without replacing existing identities or downloaded files. */
    public void append(String collection,List<ImportTrack> additions){
        SQLiteDatabase db=getWritableDatabase();db.beginTransaction();try{
            Collection item=collection(collection);if(item==null)throw new IllegalArgumentException("This import was removed");
            if(item.status.equals("running"))throw new IllegalStateException("Pause this import before adding songs");
            if(item.total+additions.size()>10000)throw new IllegalArgumentException("Playlist has more than 10,000 songs");
            int ordinal=item.total;for(ImportTrack t:additions){t.id=UUID.randomUUID().toString();t.ordinal=ordinal++;t.title=trim(t.title,512);t.artist=trim(t.artist,256);t.album=trim(t.album,512);ContentValues row=values(t);row.put("collection",collection);db.insertOrThrow("tracks",null,row);}
            db.execSQL("UPDATE collections SET revision=revision+1,message='' WHERE id=?",new Object[]{collection});db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }
    public void removeTrack(String collection,String track){
        SQLiteDatabase db=getWritableDatabase();db.beginTransaction();try{
            Collection item=collection(collection);if(item==null)return;if(item.status.equals("running"))throw new IllegalStateException("Pause this import before editing it");
            ImportTrack old=trackById(track);if(old==null)return;db.delete("tracks","id=? AND collection=?",new String[]{track,collection});
            db.execSQL("UPDATE tracks SET ordinal=ordinal-1 WHERE collection=? AND ordinal>?",new Object[]{collection,old.ordinal});db.execSQL("UPDATE collections SET revision=revision+1 WHERE id=?",new Object[]{collection});db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }
    /** Moves a staging track row to another position without changing track IDs or download state. */
    public void moveTrack(String collection,int fromOrdinal,int toOrdinal){
        if(fromOrdinal==toOrdinal)return;
        SQLiteDatabase db=getWritableDatabase();db.beginTransaction();try{
            Collection item=collection(collection);if(item==null)return;
            if(item.status.equals("running"))throw new IllegalStateException("Pause this import before reordering tracks");
            List<ImportTrack> rows=tracks(collection);
            if(fromOrdinal<0||toOrdinal<0||fromOrdinal>=rows.size()||toOrdinal>=rows.size())return;
            ImportTrack moved=rows.remove(fromOrdinal);
            rows.add(toOrdinal,moved);
            for(int i=0;i<rows.size();i++){
                if(rows.get(i).ordinal!=i){
                    ContentValues v=new ContentValues();v.put("ordinal",i);
                    db.update("tracks",v,"id=? AND collection=?",new String[]{rows.get(i).id,collection});
                }
            }
            db.execSQL("UPDATE collections SET revision=revision+1 WHERE id=?",new Object[]{collection});
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }
    /** Removes all selected track IDs in one transaction and compacts remaining ordinals. */
    public void removeTracks(String collection,Set<String> ids){
        if(ids==null||ids.isEmpty())return;
        SQLiteDatabase db=getWritableDatabase();db.beginTransaction();try{
            Collection item=collection(collection);if(item==null)return;
            if(item.status.equals("running"))throw new IllegalStateException("Pause this import before editing it");
            for(String id:ids)db.delete("tracks","id=? AND collection=?",new String[]{id,collection});
            List<ImportTrack> remaining=tracks(collection);
            for(int i=0;i<remaining.size();i++){
                if(remaining.get(i).ordinal!=i){
                    ContentValues v=new ContentValues();v.put("ordinal",i);
                    db.update("tracks",v,"id=? AND collection=?",new String[]{remaining.get(i).id,collection});
                }
            }
            db.execSQL("UPDATE collections SET revision=revision+1 WHERE id=?",new Object[]{collection});db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }
    /** Clears all songs from a staging playlist so the user can rebuild from scratch. */
    public void clearTracks(String collection){
        SQLiteDatabase db=getWritableDatabase();db.beginTransaction();try{
            Collection item=collection(collection);if(item==null)return;
            if(item.status.equals("running"))throw new IllegalStateException("Pause this import before clearing it");
            db.delete("tracks","collection=?",new String[]{collection});
            db.execSQL("UPDATE collections SET revision=revision+1,message='',phase='',step=0,steps=0 WHERE id=?",new Object[]{collection});
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }
    /** Applies an arbitrary order of track IDs (used for sort, reverse, and shuffle). */
    public void reorderAll(String collection,List<String> orderedIds){
        SQLiteDatabase db=getWritableDatabase();db.beginTransaction();try{
            Collection item=collection(collection);if(item==null)return;
            if(item.status.equals("running"))throw new IllegalStateException("Pause this import before reordering tracks");
            for(int i=0;i<orderedIds.size();i++){
                ContentValues v=new ContentValues();v.put("ordinal",i);
                db.update("tracks",v,"id=? AND collection=?",new String[]{orderedIds.get(i),collection});
            }
            db.execSQL("UPDATE collections SET revision=revision+1 WHERE id=?",new Object[]{collection});
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }
    public void rename(String id,String title){ContentValues v=new ContentValues();v.put("title",trim(title,160));getWritableDatabase().update("collections",v,"id=?",new String[]{id});}
    public void connection(String state,String message,String user){SQLiteDatabase db=getWritableDatabase();db.beginTransaction();try{putSetting("network.state",state);putSetting("network.message",message);putSetting("network.user",user);db.setTransactionSuccessful();}finally{db.endTransaction();}}
    public void unpublish(String playlist){getWritableDatabase().execSQL("UPDATE collections SET published=0 WHERE playlist=?",new Object[]{playlist});}
    public void remove(String id){SQLiteDatabase db=getWritableDatabase();db.beginTransaction();try{db.delete("collections","id=?",new String[]{id});db.delete("settings","key LIKE 'seen.%' AND value=?",new String[]{id});db.setTransactionSuccessful();}finally{db.endTransaction();}}
    public String setting(String key,String fallback){try(Cursor c=getReadableDatabase().query("settings",new String[]{"value"},"key=?",new String[]{key},null,null,null)){return c.moveToFirst()?c.getString(0):fallback;}}
    public void putSetting(String key,String value){ContentValues v=new ContentValues();v.put("key",key);v.put("value",value);getWritableDatabase().insertWithOnConflict("settings",null,v,SQLiteDatabase.CONFLICT_REPLACE);}
    public List<ImportTrack> library(){List<ImportTrack> files=new ArrayList<>();try(Cursor c=getReadableDatabase().query("library",null,null,null,null,null,null)){while(c.moveToNext()){ImportTrack t=new ImportTrack(s(c,"title"),s(c,"artist"),l(c,"duration"));t.album=s(c,"album");t.uri=s(c,"uri");files.add(t);}}return files;}
    public boolean cached(String uri,long size,long modified){try(Cursor c=getReadableDatabase().rawQuery("SELECT 1 FROM library WHERE uri=? AND size=? AND modified=?",new String[]{uri,Long.toString(size),Long.toString(modified)})){return c.moveToFirst();}}
    public void scanned(String uri,String token){ContentValues v=new ContentValues();v.put("scan",token);getWritableDatabase().update("library",v,"uri=?",new String[]{uri});}
    public void cache(ImportTrack t,String root,long size,long modified,String scan){ContentValues v=new ContentValues();v.put("uri",t.uri);v.put("title",t.title);v.put("artist",t.artist);v.put("album",t.album);v.put("duration",t.duration);v.put("root",root);v.put("size",size);v.put("modified",modified);v.put("scan",scan);getWritableDatabase().insertWithOnConflict("library",null,v,SQLiteDatabase.CONFLICT_REPLACE);}
    public void finishScan(String root,String scan){getWritableDatabase().delete("library","root=? AND scan<>?",new String[]{root,scan});}
    static String s(Cursor c,String name){int i=c.getColumnIndexOrThrow(name);String s=c.getString(i);return s==null?"":s;}
    static long l(Cursor c,String name){return c.getLong(c.getColumnIndexOrThrow(name));}
}
