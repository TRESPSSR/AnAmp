package org.acoustixaudio.eva.importer;

import org.json.*;
import java.io.InterruptedIOException;
import java.util.*;

/** Bounded concurrent requests share one native session, without a thread per song. */
public final class FastSearch {
    public interface Backend {long begin(String query)throws Exception;JSONArray poll(long token)throws Exception;JSONArray end(long token)throws Exception;}
    public interface Clock {long now();void waitFor(long ms)throws Exception;}
    public interface Listener {void check()throws Exception;void started(ImportTrack track,int active,int done,int total)throws Exception;void finished(ImportTrack track,List<JSONObject> files,JSONObject selected,String error,int done,int total)throws Exception;}
    public static final class Options {public String quality="lossless";public boolean fallback=true,freeOnly;public int minBitrate;public long maxBytes,deadline=5000;}
    private static final class Query {ImportTrack track;long token,start,matched=-1;String snapshot="";List<JSONObject> ranked=Collections.emptyList();JSONObject choice;Query(ImportTrack t,long id,long now){track=t;token=id;start=now;}}
    public static void run(List<ImportTrack> tracks,Backend backend,Clock clock,Options options,Listener listener)throws Exception {
        ArrayDeque<ImportTrack> waiting=new ArrayDeque<>(tracks);List<Query> active=new ArrayList<>(4);int done=0,total=tracks.size();
        try{while(!waiting.isEmpty()||!active.isEmpty()){
            listener.check();
            while(active.size()<4&&!waiting.isEmpty()){
                ImportTrack t=waiting.removeFirst();long token;try{token=backend.begin(TrackMatcher.trackQuery(t));}
                catch(InterruptedIOException e){throw e;}catch(Exception e){listener.finished(t,Collections.emptyList(),null,e.getMessage(),++done,total);continue;}
                active.add(new Query(t,token,clock.now()));listener.started(t,active.size(),done,total);
            }
            for(Iterator<Query> it=active.iterator();it.hasNext();){listener.check();Query q=it.next();boolean complete=false;String error="";List<JSONObject> ranked=Collections.emptyList();JSONObject choice=null;
                try{JSONArray files=backend.poll(q.token);String snapshot=files.toString();if(!snapshot.equals(q.snapshot)){q.snapshot=snapshot;q.ranked=ImportCandidates.rank(q.track,files,options.quality);q.choice=ImportCandidates.autoChoice(q.track,q.ranked,options.quality,options.fallback,options.minBitrate,options.maxBytes,options.freeOnly);}ranked=q.ranked;choice=q.choice;
                    long now=clock.now(),elapsed=now-q.start;if(choice!=null&&q.matched<0)q.matched=now;
                    boolean preferred=choice!=null&&ImportCandidates.preferred(choice,options.quality);
                    complete=elapsed>=options.deadline||choice!=null&&elapsed>=(preferred?1000:2000)&&now-q.matched>=400;
                    if(complete){ranked=ImportCandidates.rank(q.track,backend.end(q.token),options.quality);choice=ImportCandidates.autoChoice(q.track,ranked,options.quality,options.fallback,options.minBitrate,options.maxBytes,options.freeOnly);}
                }catch(InterruptedIOException e){throw e;}catch(Exception e){complete=true;error=e.getMessage();try{backend.end(q.token);}catch(Exception ignored){}}
                if(complete){it.remove();listener.finished(q.track,ranked,choice,error,++done,total);}
            }
            if(!waiting.isEmpty()&&active.size()<4)continue;
            if(!active.isEmpty())clock.waitFor(250);
        }}finally{for(Query q:active)try{backend.end(q.token);}catch(Exception ignored){}}
    }
    private FastSearch(){}
}
