package org.acoustixaudio.eva.importer;

import android.content.Context;
import android.database.Cursor;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.provider.DocumentsContract;
import java.io.*;
import java.util.*;
import java.util.function.Consumer;

/** Scan only a user-selected SAF tree; cached tags avoid decoding metadata again on every import. */
public final class LocalMusicIndex {
    private static final Set<String> AUDIO=new HashSet<>(Arrays.asList("mp3","flac","m4a","aac","ogg","opus","webm","wav","aiff","alac","wma"));
    public static void scan(Context context,ImportStore store,Uri root,Consumer<String> status)throws Exception {
        String scan=UUID.randomUUID().toString();ArrayDeque<String> pending=new ArrayDeque<>();Set<String> seen=new HashSet<>();pending.add(DocumentsContract.getTreeDocumentId(root));int files=0,folders=0;long last=0;
        while(!pending.isEmpty()){
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();String id=pending.removeFirst();if(!seen.add(id))continue;if(++folders>2000)throw new IOException("Folder contains more than 2,000 subfolders");
            Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(root,id);String[] fields={DocumentsContract.Document.COLUMN_DOCUMENT_ID,DocumentsContract.Document.COLUMN_DISPLAY_NAME,DocumentsContract.Document.COLUMN_MIME_TYPE,DocumentsContract.Document.COLUMN_SIZE,DocumentsContract.Document.COLUMN_LAST_MODIFIED};
            try(Cursor c=context.getContentResolver().query(children,fields,null,null,null)){
                if(c==null)continue;
                while(c.moveToNext()){
                    String child=c.getString(0),name=c.getString(1),mime=c.getString(2);if(DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)){pending.add(child);continue;}
                    if(!audio(name,mime))continue;if(++files>10000)throw new IOException("Choose a smaller folder (10,000-song scan limit)");Uri uri=DocumentsContract.buildDocumentUriUsingTree(root,child);long size=c.getLong(3),modified=c.getLong(4);
                    if(modified>0&&store.cached(uri.toString(),size,modified))store.scanned(uri.toString(),scan);
                    else{ImportTrack t=metadata(context,uri,name);store.cache(t,root.toString(),size,modified,scan);}
                    if(System.currentTimeMillis()-last>750){status.accept("Indexed "+files+" songs");last=System.currentTimeMillis();}
                }
            }
        }
        store.finishScan(root.toString(),scan);store.putSetting("library.tree",root.toString());status.accept("Indexed "+files+" songs");
    }
    static boolean audio(String name,String mime){String extension=name==null?"":name.substring(name.lastIndexOf('.')+1).toLowerCase(Locale.ROOT);return (mime!=null&&mime.startsWith("audio/"))||AUDIO.contains(extension);}
    public static ImportTrack metadata(Context context,Uri uri,String name){
        ImportTrack t=new ImportTrack(ImportText.baseName(name),"",0);t.uri=uri.toString();t.state="local";
        try(MediaMetadataRetriever r=new MediaMetadataRetriever()){
            r.setDataSource(context,uri);String title=r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE);if(title!=null&&!title.trim().isEmpty())t.title=title.trim();String artist=r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST);if(artist!=null)t.artist=artist;String album=r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM);if(album!=null)t.album=album;String duration=r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);if(duration!=null)t.duration=Long.parseLong(duration);
        }catch(Exception ignored){}
        if(t.artist.isEmpty()){int split=t.title.indexOf(" - ");if(split>0){t.artist=t.title.substring(0,split);t.title=t.title.substring(split+3);}}
        t.title=t.title.replaceFirst("^\\d{1,3}[ ._-]+","");return t;
    }
    public static int match(Context context,ImportStore store,String collection)throws Exception {
        List<ImportTrack> files=store.library();Map<String,List<ImportTrack>> byTitle=new HashMap<>();
        for(ImportTrack file:files)byTitle.computeIfAbsent(TrackMatcher.normalize(file.title),k->new ArrayList<>()).add(file);
        int matches=0;
        android.database.sqlite.SQLiteDatabase db=store.getWritableDatabase();db.beginTransaction();try{
        for(ImportTrack t:store.tracks(collection)){
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();if(t.ready()||!t.path.isEmpty())continue;
            if(!t.uri.isEmpty()&&readable(context,t.uri)){t.state="local";t.error="";store.update(collection,t);matches++;continue;}
            ImportTrack local=TrackMatcher.bestLocal(t,byTitle.getOrDefault(TrackMatcher.normalize(t.title),Collections.emptyList()));
            if(local!=null&&readable(context,local.uri)){t.uri=local.uri;t.state="local";t.error="";t.duration=t.duration>0?t.duration:local.duration;store.update(collection,t);matches++;}
        }
        db.setTransactionSuccessful();return matches;
        }finally{db.endTransaction();}
    }
    /** Fast fuzzy match across library using inverted token index + typo-tolerant scoring. */
    public static int smartMatch(Context context,ImportStore store,String collection)throws Exception {
        List<ImportTrack> files=store.library();if(files.isEmpty())return 0;
        Map<String,List<ImportTrack>> byTitle=new HashMap<>(),byToken=new HashMap<>();
        for(ImportTrack f:files){
            byTitle.computeIfAbsent(TrackMatcher.normalize(f.title),k->new ArrayList<>()).add(f);
            for(String tok:(TrackMatcher.normalize(TrackMatcher.canonicalTitle(f.title))+" "+TrackMatcher.normalize(TrackMatcher.primaryArtist(f.artist))).split(" ")){
                if(tok.length()>=2)byToken.computeIfAbsent(tok,k->new ArrayList<>()).add(f);
            }
        }
        int matches=0;
        android.database.sqlite.SQLiteDatabase db=store.getWritableDatabase();db.beginTransaction();try{
            for(ImportTrack t:store.tracks(collection)){
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();if(t.ready()||!t.path.isEmpty())continue;
                if(!t.uri.isEmpty()&&readable(context,t.uri)){t.state="local";t.error="";store.update(collection,t);matches++;continue;}
                ImportTrack local=TrackMatcher.bestLocal(t,byTitle.getOrDefault(TrackMatcher.normalize(t.title),Collections.emptyList()));
                if(local==null){
                    LinkedHashSet<ImportTrack> candidates=new LinkedHashSet<>();
                    for(String tok:TrackMatcher.normalize(TrackMatcher.canonicalTitle(t.title)).split(" ")){
                        if(tok.length()>=2){List<ImportTrack> list=byToken.get(tok);if(list!=null)candidates.addAll(list);}
                    }
                    if(candidates.isEmpty()&&files.size()<=400)candidates.addAll(files);
                    int bestScore=0;boolean tie=false;ImportTrack best=null;
                    for(ImportTrack cand:candidates){
                        int s=TrackMatcher.smartLocalScore(t,cand);
                        if(s>bestScore){bestScore=s;best=cand;tie=false;}
                        else if(s==bestScore&&s>=82&&best!=null&&!best.uri.equals(cand.uri)&&!TrackMatcher.normalize(best.album).equals(TrackMatcher.normalize(cand.album)))tie=true;
                    }
                    if(bestScore>=82&&!tie)local=best;
                }
                if(local!=null&&readable(context,local.uri)){t.uri=local.uri;t.state="local";t.error="";t.duration=t.duration>0?t.duration:local.duration;store.update(collection,t);matches++;}
            }
            db.setTransactionSuccessful();return matches;
        }finally{db.endTransaction();}
    }
    /** Collects audio tracks recursively from any user-picked SAF folder in sorted path order. */
    public static List<ImportTrack> collectFolderTracks(Context context,ImportStore store,Uri root,Consumer<String> status)throws Exception {
        ArrayDeque<String[]> pending=new ArrayDeque<>();Set<String> seen=new HashSet<>();
        pending.add(new String[]{DocumentsContract.getTreeDocumentId(root),""});
        List<Map.Entry<String,ImportTrack>> collected=new ArrayList<>();
        Map<String,ImportTrack> cachedMap=new HashMap<>();for(ImportTrack f:store.library())if(!f.uri.isEmpty())cachedMap.put(f.uri,f);
        int folders=0;long last=0;
        while(!pending.isEmpty()){
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
            String[] item=pending.removeFirst();String id=item[0],rel=item[1];if(!seen.add(id))continue;if(++folders>500)throw new IOException("Folder contains more than 500 subfolders");
            Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(root,id);
            String[] fields={DocumentsContract.Document.COLUMN_DOCUMENT_ID,DocumentsContract.Document.COLUMN_DISPLAY_NAME,DocumentsContract.Document.COLUMN_MIME_TYPE,DocumentsContract.Document.COLUMN_SIZE,DocumentsContract.Document.COLUMN_LAST_MODIFIED};
            try(Cursor c=context.getContentResolver().query(children,fields,null,null,null)){
                if(c==null)continue;
                while(c.moveToNext()){
                    String child=c.getString(0),name=c.getString(1),mime=c.getString(2);
                    String pathKey=rel.isEmpty()?(name==null?"":name):(rel+"/"+name);
                    if(DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)){pending.add(new String[]{child,pathKey});continue;}
                    if(!audio(name,mime))continue;if(collected.size()>=5000)throw new IOException("Folder exceeds 5,000-track playlist limit");
                    Uri uri=DocumentsContract.buildDocumentUriUsingTree(root,child);long size=c.getLong(3),modified=c.getLong(4);
                    ImportTrack t=(modified>0&&store.cached(uri.toString(),size,modified))?cachedMap.get(uri.toString()):null;
                    if(t==null){t=metadata(context,uri,name);store.cache(t,root.toString(),size,modified,"folder-import");}
                    t.state="local";
                    collected.add(new AbstractMap.SimpleEntry<>(pathKey.toLowerCase(Locale.ROOT),t));
                    if(System.currentTimeMillis()-last>500){status.accept("Found "+collected.size()+" songs");last=System.currentTimeMillis();}
                }
            }
        }
        collected.sort(Map.Entry.comparingByKey());
        List<ImportTrack> out=new ArrayList<>(collected.size());for(Map.Entry<String,ImportTrack> e:collected)out.add(e.getValue());
        return out;
    }
    public static boolean readable(Context context,String address){try(android.content.res.AssetFileDescriptor fd=context.getContentResolver().openAssetFileDescriptor(Uri.parse(address),"r")){return fd!=null;}catch(Exception ignored){return false;}}
}
