package org.acoustixaudio.eva.importer;

import android.database.sqlite.SQLiteDatabase;
import java.util.*;

/** Playlist building changes one existing catalog and preserves every prior file choice. */
public final class ImportPlaylist {
    private ImportPlaylist(){}

    /** Returns newly appended songs plus existing missing requests filled with local audio. */
    public static int merge(ImportStore store,String collection,ImportCatalog.Plan incoming){
        if(incoming==null||incoming.tracks.size()>10000)throw new IllegalArgumentException("Playlist size is invalid");
        SQLiteDatabase db=store.getWritableDatabase();db.beginTransaction();try{
            ImportStore.Collection parent=store.collection(collection);if(parent==null)throw new IllegalArgumentException("This playlist was removed");
            if(parent.status.equals("running"))throw new IllegalStateException("Pause this import before adding songs");
            List<ImportTrack> existing=store.tracks(collection),additions=new ArrayList<>();Map<String,ImportTrack> sources=new HashMap<>(),uris=new HashMap<>(),metadata=new HashMap<>();Map<String,List<ImportTrack>> titles=new HashMap<>();
            Set<ImportTrack> originalRows=Collections.newSetFromMap(new IdentityHashMap<>());originalRows.addAll(existing);for(ImportTrack track:existing)index(track,sources,uris,metadata,titles);
            int filled=0;
            for(ImportTrack original:incoming.tracks){
                ImportTrack track=copy(original);if(track.title.trim().isEmpty())continue;
                ImportTrack duplicate=null;
                if(!track.sourceId.isEmpty())duplicate=sources.get(track.sourceId);
                if(duplicate==null&&!track.uri.isEmpty())duplicate=uris.get(track.uri);
                if(duplicate==null)duplicate=metadata.get(metadataKey(track));
                if(duplicate==null&&track.ready())duplicate=localRequest(track,titles.getOrDefault(titleKey(track),Collections.emptyList()));
                if(duplicate!=null){
                    // Explicit local audio may complete a request, but never replace a chosen release.
                    if(track.ready()&&!duplicate.ready()&&duplicate.path.isEmpty()&&TrackMatcher.local(duplicate,track)>=90){
                        duplicate.uri=track.uri;duplicate.state="local";duplicate.error="";duplicate.speed=0;duplicate.queue=-1;duplicate.bytes=track.bytes;duplicate.size=track.size;duplicate.qualityBadge=track.qualityBadge;
                        if(duplicate.album.trim().isEmpty())duplicate.album=track.album;if(duplicate.duration<=0)duplicate.duration=track.duration;if(duplicate.isrc.isEmpty())duplicate.isrc=track.isrc;
                        if(originalRows.contains(duplicate)){store.update(collection,duplicate);filled++;}
                        store.cache(duplicate,"playlist",duplicate.size,System.currentTimeMillis(),"playlist");
                        index(duplicate,sources,uris,metadata,titles);
                    }
                    continue;
                }
                additions.add(track);index(track,sources,uris,metadata,titles);if(track.ready())store.cache(track,"playlist",track.size,System.currentTimeMillis(),"playlist");
            }
            if(parent.total+additions.size()>10000)throw new IllegalArgumentException("Playlist has more than 10,000 songs");
            if(!additions.isEmpty())store.append(collection,additions);db.setTransactionSuccessful();return additions.size()+filled;
        }finally{db.endTransaction();}
    }
    private static void index(ImportTrack track,Map<String,ImportTrack> sources,Map<String,ImportTrack> uris,Map<String,ImportTrack> metadata,Map<String,List<ImportTrack>> titles){
        if(!track.sourceId.isEmpty())sources.putIfAbsent(track.sourceId,track);if(!track.uri.isEmpty())uris.putIfAbsent(track.uri,track);metadata.putIfAbsent(metadataKey(track),track);
        List<ImportTrack> same=titles.computeIfAbsent(titleKey(track),key->new ArrayList<>());if(!same.contains(track))same.add(track);
    }
    private static String titleKey(ImportTrack t){return TrackMatcher.normalize(t.artist)+"\0"+TrackMatcher.normalize(t.title);}
    private static String metadataKey(ImportTrack t){return titleKey(t)+"\0"+TrackMatcher.normalize(t.album)+"\0"+t.duration;}
    private static ImportTrack localRequest(ImportTrack local,List<ImportTrack> candidates){
        ImportTrack match=null;for(ImportTrack wanted:candidates){if(wanted.ready()||!wanted.path.isEmpty()||TrackMatcher.local(wanted,local)<90)continue;if(match!=null&&!metadataKey(match).equals(metadataKey(wanted)))return null;match=wanted;}return match;
    }
    /** Downloaded files can be added explicitly; this never starts a catalog lookup or search. */
    public static ImportCatalog.Plan albumDownloaded(ImportStore store,String jobId,boolean newAlbum){
        ImportStore.AlbumJob job=store.albumJob(jobId);if(job==null)throw new IllegalArgumentException("This album download was removed");
        ImportCatalog.Plan plan=new ImportCatalog.Plan();plan.title=(job.artist.isEmpty()?"":job.artist+" — ")+job.album;plan.source="Downloaded Soulseek album: "+jobId+(newAlbum?"":" · add to playlist");plan.note="Saved from "+job.peer+" · "+job.folder;
        for(ImportTrack file:store.albumFiles(jobId))if(file.ready()){ImportTrack ready=copy(file);ready.ordinal=plan.tracks.size();plan.tracks.add(ready);}
        if(plan.tracks.isEmpty())throw new IllegalStateException("No downloaded album songs are ready yet");return plan;
    }
    private static ImportTrack copy(ImportTrack original){
        ImportTrack t=new ImportTrack();t.title=original.title;t.artist=original.artist;t.album=original.album;t.duration=original.duration;t.isrc=original.isrc;t.sourceId=original.sourceId;t.disc=original.disc;t.number=original.number;t.qualityBadge=original.qualityBadge==null?"":original.qualityBadge;
        if(ImportText.isLocalUri(original.uri)){t.uri=original.uri;t.state=original.state.equals("done")?"done":"local";t.peer=original.peer;t.path=original.path;t.size=original.size;t.bytes=original.bytes;}
        return t;
    }
}
