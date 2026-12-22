package org.acoustixaudio.eva.importer;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.media.MediaMetadataRetriever;
import android.net.*;
import android.net.wifi.WifiManager;
import android.os.*;
import android.provider.MediaStore;
import android.provider.DocumentsContract;
import android.database.Cursor;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;
import org.json.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** One network session and one disk-buffered transfer in the isolated :imports process. */
public final class ImportService extends Service {
    public static final String RUN="org.acoustixaudio.eva.import.RUN",SEARCH="org.acoustixaudio.eva.import.SEARCH",PAUSE="org.acoustixaudio.eva.import.PAUSE",CHANGED="org.acoustixaudio.eva.import.CHANGED";
    public static final String ALBUM="org.acoustixaudio.eva.import.ALBUM";
    public static final String LOOKUP="org.acoustixaudio.eva.import.LOOKUP";
    public static final String CONNECT="org.acoustixaudio.eva.import.CONNECT",DISCONNECT="org.acoustixaudio.eva.import.DISCONNECT",UI_ON="org.acoustixaudio.eva.import.UI_ON",UI_OFF="org.acoustixaudio.eva.import.UI_OFF";
    private static final String CHANNEL="music-imports";private static final int NOTICE=28;
    private final AtomicBoolean cancel=new AtomicBoolean();private final ExecutorService io=Executors.newSingleThreadExecutor();private final Handler main=new Handler(Looper.getMainLooper());
    private ImportStore store;private volatile String current="",currentTrack="",currentAlbum="",notifTrackTitle="",notifQuality="";private volatile boolean running,connecting,connected,closing,visible;private boolean downloadMode;private long lastNotice,lastConnectionCheck;private String lastText="";
    private volatile int notifStep=0,notifTotal=0;private volatile long notifBytes=0L,notifSize=0L,notifSpeed=0L;
    private PowerManager.WakeLock wakeLock;private WifiManager.WifiLock wifiLock;
    private final ConcurrentLinkedQueue<Intent> pendingJobs=new ConcurrentLinkedQueue<>();
    private final Map<String,Uri> albumDirectories=new LinkedHashMap<String,Uri>(32,.75f,true){@Override protected boolean removeEldestEntry(Map.Entry<String,Uri> eldest){return size()>32;}};
    private final Runnable idleClose=()->{if(!running&&!connecting&&!visible)disconnect("Disconnected to save resources. Tap Connect to search again.");};
    private final Runnable heartbeat=new Runnable(){public void run(){if(closing)return;if(connected&&!running&&!connecting)io.execute(()->{try{if(!SoulseekNative.call(new JSONObject().put("op","connection")).optBoolean("connected")){try{SoulseekNative.call(new JSONObject().put("op","disconnect"));}catch(Exception ignored){}if(visible&&ImportCredentials.exists(ImportService.this)){try{connectAccount();return;}catch(Throwable ignored){}}disconnect("Soulseek idle — tap Connect to search.");}}catch(Exception ignored){}});main.postDelayed(this,10000);}};
    public static boolean isRunning(Context c){ActivityManager manager=c.getSystemService(ActivityManager.class);for(ActivityManager.RunningServiceInfo service:manager.getRunningServices(20))if(service.service.getClassName().equals(ImportService.class.getName()))return true;return false;}
    public static void start(Context c,String id){start(c,id,false);}
    public static void start(Context c,String id,boolean searchOnly){ContextCompat.startForegroundService(c,new Intent(c,ImportService.class).setAction(searchOnly?SEARCH:RUN).putExtra("collection",id));}
    public static void startSearch(Context c,String id,String trackId){ContextCompat.startForegroundService(c,new Intent(c,ImportService.class).setAction(SEARCH).putExtra("collection",id).putExtra("track",trackId));}
    public static void startAlbumSearch(Context c,String id){ContextCompat.startForegroundService(c,new Intent(c,ImportService.class).setAction(SEARCH).putExtra("collection",id).putExtra("albumFolders",true));}
    public static void startAlbumDownload(Context c,String jobId){ContextCompat.startForegroundService(c,new Intent(c,ImportService.class).setAction(ALBUM).putExtra("albumjob",jobId));}
    public static void lookup(Context c,JSONObject request,ResultReceiver receiver){ContextCompat.startForegroundService(c,new Intent(c,ImportService.class).setAction(LOOKUP).putExtra("request",request.toString()).putExtra("reply",receiver));}
    public static void connect(Context c){ContextCompat.startForegroundService(c,new Intent(c,ImportService.class).setAction(CONNECT));}
    public static void disconnect(Context c){if(isRunning(c))c.startService(new Intent(c,ImportService.class).setAction(DISCONNECT));}
    public static void pause(Context c){if(isRunning(c))c.startService(new Intent(c,ImportService.class).setAction(PAUSE));}
    public static void ui(Context c,boolean shown){if(isRunning(c))c.startService(new Intent(c,ImportService.class).setAction(shown?UI_ON:UI_OFF));}
    @Override public void onCreate(){super.onCreate();store=new ImportStore(this);getSystemService(NotificationManager.class).createNotificationChannel(new NotificationChannel(CHANNEL,"Music imports",NotificationManager.IMPORTANCE_LOW));main.postDelayed(heartbeat,10000);}
    @Override public int onStartCommand(Intent intent,int flags,int startId){
        if(intent==null){stopSelf();return START_NOT_STICKY;}String action=intent.getAction();
        if(DISCONNECT.equals(action)){disconnect("Disconnected. Connect your account before searching.");return START_NOT_STICKY;}
        if(UI_ON.equals(action)||UI_OFF.equals(action)){visible=UI_ON.equals(action);main.removeCallbacks(idleClose);if(!visible)main.postDelayed(idleClose,30000);return START_NOT_STICKY;}
        if(PAUSE.equals(action)){pendingJobs.clear();cancel.set(true);if(!current.isEmpty()){store.job(current,"running","Pausing import… Your partial files will be saved.");if(!currentAlbum.isEmpty())store.albumJobState(currentAlbum,"running","Pausing album… Your partial files will be saved.");clearProgressState();notice("Pausing import…",true);changed();}return START_NOT_STICKY;}
        if(closing)return START_NOT_STICKY;
        if(CONNECT.equals(action)){
            if(connected){visible=true;main.removeCallbacks(idleClose);changed();return START_NOT_STICKY;}if(connecting||running)return START_NOT_STICKY;
            visible=true;connecting=true;cancel.set(false);clearProgressState();enterForeground(notification("Connecting to Soulseek…"));store.connection("connecting","Authenticating your Soulseek account…",store.setting("network.user",""));changed();
            io.execute(()->{try{connectAccount();notice("Soulseek connected · ready to search",true);}catch(Throwable e){store.connection("error",loginError(e),store.setting("network.user",""));changed();}finally{connecting=false;drainOrFinish();}});return START_NOT_STICKY;
        }
        if(LOOKUP.equals(action)){
            ResultReceiver reply=intent.getParcelableExtra("reply");String request=intent.getStringExtra("request");if(reply==null)return START_NOT_STICKY;
            if(running||connecting||!connected){lookupError(reply,running?"Pause the current import first.":"Connect your Soulseek account first.");if(!connected&&!connecting&&!running)stopSelf();return START_NOT_STICKY;}
            running=true;visible=true;cancel.set(false);current=currentTrack=currentAlbum="";clearProgressState();enterForeground(notification("Finding Soulseek album releases…"));io.execute(()->lookup(request,reply));return START_NOT_STICKY;
        }
        if(ALBUM.equals(action)||RUN.equals(action)||SEARCH.equals(action)){
            synchronized(this){
                if(running||connecting){
                    pendingJobs.add(new Intent(intent));
                    return START_STICKY;
                }
                return startJobIntent(intent);
            }
        }
        if(!connected)stopSelf();
        return START_NOT_STICKY;
    }
    private int startJobIntent(Intent intent){
        String action=intent.getAction();
        clearProgressState();
        if(ALBUM.equals(action)){
            String jobId=intent.getStringExtra("albumjob");ImportStore.AlbumJob job=jobId!=null&&jobId.matches("[a-f0-9-]{36}")?store.albumJob(jobId):null;
            if(job==null){if(!connected)stopSelf();return START_NOT_STICKY;}
            current=job.parent;currentAlbum=job.id;currentTrack="";cancel.set(false);running=true;visible=true;acquireLocks();enterForeground(notification("Preparing album download…"));io.execute(()->runAlbum(job.id));return START_STICKY;
        }
        String id=intent.getStringExtra("collection");if(id==null||!id.matches("[a-f0-9-]{36}")){if(!connected)stopSelf();return START_NOT_STICKY;}
        String requested=intent.getStringExtra("track");String onlyTrack=requested!=null&&requested.matches("[a-f0-9-]{36}")?requested:"";
        boolean albumFolders=SEARCH.equals(action)&&intent.getBooleanExtra("albumFolders",false);
        current=id;currentAlbum="";cancel.set(false);running=true;visible=true;acquireLocks();enterForeground(notification("Preparing import…"));io.execute(()->run(id,SEARCH.equals(action),onlyTrack,albumFolders));return START_STICKY;
    }
    private void drainOrFinish(){
        clearProgressState();
        currentTrack="";
        currentAlbum="";
        synchronized(this){
            running=false;
            if(!closing&&!cancel.get()){
                Intent next=pendingJobs.poll();
                if(next!=null){
                    if(startJobIntent(next)==START_STICKY){changed();return;}
                }
            }else{
                pendingJobs.clear();
            }
        }
        cancel.set(false);
        releaseLocks();
        changed();
        if(connected&&!closing){notice("Soulseek connected · ready to search",true);if(!visible)main.postDelayed(idleClose,30000);}
        else{main.post(()->{stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();});}
    }
    private void acquireLocks(){
        try{
            if(wakeLock==null){
                PowerManager pm=getSystemService(PowerManager.class);
                if(pm!=null){wakeLock=pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"anAMP:ImportDownload");wakeLock.setReferenceCounted(false);}
            }
            if(wakeLock!=null&&!wakeLock.isHeld())wakeLock.acquire(55*60_000L);
            if(wifiLock==null){
                WifiManager wm=getApplicationContext().getSystemService(WifiManager.class);
                if(wm!=null){
                    int mode=Build.VERSION.SDK_INT>=29?WifiManager.WIFI_MODE_FULL_LOW_LATENCY:WifiManager.WIFI_MODE_FULL_HIGH_PERF;
                    wifiLock=wm.createWifiLock(mode,"anAMP:ImportWifi");wifiLock.setReferenceCounted(false);
                }
            }
            if(wifiLock!=null&&!wifiLock.isHeld())wifiLock.acquire();
        }catch(Throwable ignored){}
    }
    private void releaseLocks(){
        try{if(wakeLock!=null&&wakeLock.isHeld())wakeLock.release();}catch(Throwable ignored){}
        try{if(wifiLock!=null&&wifiLock.isHeld())wifiLock.release();}catch(Throwable ignored){}
    }
    private void lookupError(ResultReceiver reply,String error){Bundle result=new Bundle();result.putString("error",error);reply.send(1,result);}
    private void lookup(String raw,ResultReceiver reply){
        downloadMode=false;try{JSONObject request=new JSONObject(raw);String op=request.optString("op");JSONObject result;
            if(op.equals("folder")){check();result=SoulseekNative.call(new JSONObject().put("op","folder").put("user",request.getString("user")).put("folder",request.getString("folder")));}
            else if(op.equals("search")){
                long token=SoulseekNative.call(new JSONObject().put("op","search_begin").put("query",request.getString("query"))).getLong("token"),begin=SystemClock.elapsedRealtime();JSONArray files=new JSONArray();long first=-1,deadline=request.optBoolean("deep")?12000:5000;
                try{while(SystemClock.elapsedRealtime()-begin<deadline){check();files=SoulseekNative.call(new JSONObject().put("op","search_poll").put("token",token)).getJSONArray("files");long now=SystemClock.elapsedRealtime();if(files.length()>0&&first<0)first=now;if(files.length()>=12&&now-begin>=1500&&now-first>=400)break;Thread.sleep(250);}result=SoulseekNative.call(new JSONObject().put("op","search_end").put("token",token));}
                finally{try{SoulseekNative.call(new JSONObject().put("op","search_end").put("token",token));}catch(Exception ignored){}}
            }else throw new IOException("Unknown lookup operation");
            byte[] bytes=result.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);if(bytes.length>4*1024*1024)throw new IOException("The peer reply is too large");File root=new File(getCacheDir(),"album-lookups");if(!root.isDirectory()&&!root.mkdirs())throw new IOException("Cannot save album results");File[] previous=root.listFiles();if(previous!=null)for(File file:previous)if(file.isFile())file.delete();
            File file=new File(root,UUID.randomUUID()+".json");try(OutputStream out=new FileOutputStream(file)){out.write(bytes);}Bundle bundle=new Bundle();bundle.putString("file",file.getName());reply.send(0,bundle);
        }catch(Throwable error){lookupError(reply,message(error));}
        finally{drainOrFinish();}
    }
    private void connectAccount()throws Exception {
        checkNetwork(false);if(!ImportCredentials.exists(this))throw new IOException("Enter your Soulseek username and password first.");
        JSONObject account=ImportCredentials.read(this);String user=account.optString("user");store.connection("connecting","Authenticating your Soulseek account…",user);changed();
        try{SoulseekNative.call(account.put("op","connect"));}finally{account.remove("password");}
        if(closing||cancel.get())throw new InterruptedIOException();connected=true;lastConnectionCheck=SystemClock.elapsedRealtime();store.connection("connected","Authentication successful. You can search and download.",user);changed();
    }
    /** A release selection downloads its verified folder as one job, with no per-song searches. */
    private void runAlbum(String jobId){
        downloadMode=true;String parent=current;
        try{
            ImportStore.AlbumJob job=store.albumJob(jobId);if(job==null)return;
            if(!connected)throw new IOException("Disconnected. Tap Connect and confirm authentication before downloading the album.");
            requireMusicWrite();
            store.recoverAlbumJob(jobId);List<ImportTrack> files=store.albumFiles(jobId);store.albumJobState(jobId,"running","Downloading the selected peer release…");
            store.stage(parent,"album_download",job.ready,job.total);store.job(parent,"running","Downloading album · "+job.artist+" — "+job.album);changed();long begin=SystemClock.elapsedRealtime();
            int step=0;boolean failed=false;
            for(ImportTrack file:files){
                step++;if(file.ready())continue;check();if(SystemClock.elapsedRealtime()-begin>50*60*1000L)throw new InterruptedIOException("Paused after a long download. Resume this album to continue.");
                ImportTrack fresh=store.albumFileById(file.id);if(fresh==null)throw new InterruptedIOException("The album download was removed.");if(fresh.ready())continue;file=fresh;
                store.stage(parent,"album_download",step,files.size());String text="Album "+step+" / "+files.size()+" · "+file.title;store.albumJobState(jobId,"running",text);store.job(parent,"running",text);notice(text,true);currentTrack="";changed();
                try{download(parent,file,step,files.size());for(String original:store.linkAlbumFile(jobId,file)){currentTrack=original;changed();}currentTrack="";changed();}
                catch(InterruptedIOException pause){try{SoulseekNative.call(new JSONObject().put("op","pause").put("user",file.peer).put("path",file.path));}catch(Exception ignored){}throw pause;}
                catch(Exception error){failed=true;file.state="failed";file.speed=0;file.queue=-1;file.error=message(error);store.updateAlbumFile(jobId,file);try{SoulseekNative.call(new JSONObject().put("op","remove").put("user",file.peer).put("path",file.path));}catch(Exception ignored){}changed();}
            }
            ImportStore.AlbumJob result=store.albumJob(jobId);if(result==null)return;String text=result.ready+" / "+result.total+" album files saved"+(failed?" · Resume to retry unavailable files":"");store.albumJobState(jobId,result.ready==result.total?"done":"paused",text);store.job(parent,"idle",text);
            // An explicit album-by-name request builds its playlist from the
            // downloaded release, without searching its songs separately.
            if(result.anchor.isEmpty()&&result.ready>0)ImportPlaylist.merge(store,parent,ImportPlaylist.albumDownloaded(store,jobId,false));notice(text,true);
        }catch(InterruptedIOException pause){store.pauseAlbumJob(jobId);String text=pause.getMessage()==null?"Album paused. Your partial files are saved.":pause.getMessage();store.albumJobState(jobId,"paused",text);store.job(parent,"paused",text);}
        catch(Throwable error){store.pauseAlbumJob(jobId);store.albumJobState(jobId,"paused",message(error));store.job(parent,"paused",message(error));}
        finally{drainOrFinish();}
    }
    private void run(String id,boolean searchOnly,String onlyTrack,boolean albumFolders){
        downloadMode=!searchOnly;
        try{
            ImportStore.Collection collection=store.collection(id);if(collection==null)return;
            store.recover(id);store.stage(id,"matching",0,0);store.job(id,"running","Matching local music…");notice("Matching local music…",true);changed();LocalMusicIndex.match(this,store,id);if(cancel.get())throw new InterruptedIOException();
            List<ImportTrack> tracks=store.tracks(id);Map<String,List<ImportTrack>> available=new HashMap<>();for(ImportTrack t:tracks)if(t.ready())available.computeIfAbsent(TrackMatcher.normalize(t.title),key->new ArrayList<>()).add(t);
            if(searchOnly&&!albumFolders){runFastSearch(id,tracks,onlyTrack);return;}
            List<ImportTrack> pending=pendingTracks(tracks,searchOnly,onlyTrack,albumFolders);
            // Album responses are reused for sibling songs and released when this job finishes.
            Map<String,JSONArray> albumCache=new LinkedHashMap<String,JSONArray>(16,.75f,true){@Override protected boolean removeEldestEntry(Map.Entry<String,JSONArray> eldest){return size()>16;}};
            Set<String> albums=new HashSet<>();for(ImportTrack t:tracks)if(!TrackMatcher.albumKey(t).isEmpty())albums.add(TrackMatcher.albumKey(t));
            boolean wholeAlbum=albumFolders||onlyTrack.isEmpty()&&albums.size()==1&&tracks.size()>1;
            if(pending.isEmpty()){store.job(id,"idle",albumFolders?"No unselected songs with album metadata to search. Existing file choices are preserved.":searchOnly?"No missing songs to search. Review your matches or download selected songs.":"All available songs are ready. Search missing songs or review their matches.");return;}
            if(!connected)throw new IOException("Disconnected. Tap Connect and confirm authentication before searching or downloading.");
            if(!searchOnly)requireMusicWrite();
            long start=SystemClock.elapsedRealtime();int step=0;
            for(ImportTrack t:pending){
                check();if(SystemClock.elapsedRealtime()-start>50*60*1000L)throw new InterruptedIOException("Paused after a long import. Resume to continue.");
                step++;store.stage(id,searchOnly?"search":"download",step,pending.size());currentTrack=t.id;ImportTrack fresh=store.trackById(t.id);if(fresh==null||!pendingTrack(fresh,searchOnly,onlyTrack,albumFolders))continue;t=fresh;
                String oldState=t.state,oldError=t.error;long oldSpeed=t.speed;int oldQueue=t.queue;
                try{
                    ImportTrack reuse=TrackMatcher.bestLocal(t,available.getOrDefault(TrackMatcher.normalize(t.title),Collections.emptyList()));if(reuse!=null){t.uri=reuse.uri;t.state="local";t.error="";store.update(id,t);changed();continue;}
                    if(searchOnly){
                        t.state="searching";t.error="";t.speed=0;t.queue=-1;if(albumFolders){if(!saveAlbumTrack(id,t))continue;}else store.update(id,t);String text="Searching "+step+" / "+pending.size()+" · "+t.artist+" — "+t.title;notice(text,true);store.job(id,"running",text);changed();
                        List<JSONObject> ranked=searchCandidates(id,t,step,pending.size(),wholeAlbum,albumCache);
                        if(albumFolders){if(!reviewAlbumResults(t,ranked,store.setting("quality","lossless"))){t.state=oldState;t.error=oldError;t.speed=oldSpeed;t.queue=oldQueue;}}
                        else reviewResults(t,ImportCandidates.reviewChoices(ranked));
                        if(albumFolders)saveAlbumTrack(id,t);else store.update(id,t);changed();
                    }else{String text="Downloading "+step+" / "+pending.size()+" · "+t.title;store.job(id,"running",text);setProgressState(step,pending.size(),formatTrackTitle(t),t.bytes,t.size,0L,t.qualityBadge);notice(text,true);download(id,t,step,pending.size());available.computeIfAbsent(TrackMatcher.normalize(t.title),key->new ArrayList<>()).add(t);changed();}
                }catch(InterruptedIOException e){if(albumFolders){t.state=oldState;t.error=oldError;t.speed=oldSpeed;t.queue=oldQueue;saveAlbumTrack(id,t);}if(!t.path.isEmpty()&&!"soundcloud".equals(t.peer))try{SoulseekNative.call(new JSONObject().put("op","pause").put("user",t.peer).put("path",t.path));}catch(Exception ignored){}throw e;}catch(Exception e){android.util.Log.w("ImportService", e.getClass().getSimpleName());if(!t.path.isEmpty()&&!"soundcloud".equals(t.peer))try{SoulseekNative.call(new JSONObject().put("op","remove").put("user",t.peer).put("path",t.path));}catch(Exception ignored){}if(albumFolders){t.state=oldState;t.error=oldError;t.speed=oldSpeed;t.queue=oldQueue;saveAlbumTrack(id,t);}else{if("soundcloud".equals(t.peer)){t.peer="";t.path="";}t.state="failed";t.speed=0;t.error=message(e);store.update(id,t);}changed();}
            }
            ImportStore.Collection result=store.collection(id);store.job(id,"idle",result.ready+" ready · "+result.queued+" selected for download · "+result.review+" to review"+(result.failed>0?" · "+result.failed+" unavailable":""));
        }catch(InterruptedIOException e){store.pause(id);if(e.getMessage()!=null)store.job(id,"paused",e.getMessage());}
        catch(Throwable e){store.pause(id);store.job(id,"paused",message(e));}
        finally{drainOrFinish();}
    }
    private FastSearch.Options searchOptions(String onlyTrack){FastSearch.Options options=new FastSearch.Options();options.quality=store.setting("quality","lossless");options.fallback=store.setting("quality.fallback","true").equals("true");options.freeOnly=store.setting("quality.freeOnly","false").equals("true");try{options.minBitrate=Integer.parseInt(store.setting("quality.minBitrate","0"));options.maxBytes=Long.parseLong(store.setting("quality.maxMB","0"))*1024*1024;}catch(NumberFormatException ignored){}if(!onlyTrack.isEmpty())options.deadline=12000;return options;}
    private void runFastSearch(String id,List<ImportTrack> all,String onlyTrack)throws Exception {
        if(!connected)throw new IOException("Connect your Soulseek account first.");FastSearch.Options options=searchOptions(onlyTrack);List<ImportTrack> pending=new ArrayList<>();
        for(ImportTrack t:all){if(t.ready()||!t.path.isEmpty()||!onlyTrack.isEmpty()&&!t.id.equals(onlyTrack))continue;
            if(t.state.equals("review")&&!t.candidates.equals("[]")){List<JSONObject> cached=ImportCandidates.rank(t,new JSONArray(t.candidates),options.quality);JSONObject choice=ImportCandidates.autoChoice(t,cached,options.quality,options.fallback,options.minBitrate,options.maxBytes,options.freeOnly);if(choice!=null){saveSearchResult(id,t,cached,choice,"");continue;}if(onlyTrack.isEmpty())continue;}pending.add(t);
        }
        FastSearch.run(pending,new FastSearch.Backend(){public long begin(String query)throws Exception{check();return SoulseekNative.call(new JSONObject().put("op","search_begin").put("query",query)).getLong("token");}public JSONArray poll(long token)throws Exception{return SoulseekNative.call(new JSONObject().put("op","search_poll").put("token",token)).getJSONArray("files");}public JSONArray end(long token)throws Exception{return SoulseekNative.call(new JSONObject().put("op","search_end").put("token",token)).getJSONArray("files");}},new FastSearch.Clock(){public long now(){return SystemClock.elapsedRealtime();}public void waitFor(long ms)throws Exception{Thread.sleep(ms);}},options,new FastSearch.Listener(){
            public void check()throws Exception{ImportService.this.check();}
            public void started(ImportTrack t,int active,int done,int total){ImportTrack fresh=store.trackById(t.id);if(fresh!=null&&!fresh.ready()&&fresh.path.isEmpty()){fresh.state="searching";fresh.error="";store.update(id,fresh);currentTrack=t.id;store.stage(id,"search",done,total);String text="Searching "+active+" songs · "+done+" / "+total+" complete";store.job(id,"running",text);notice(text,false);changed();}}
            public void finished(ImportTrack t,List<JSONObject> files,JSONObject choice,String error,int done,int total)throws Exception{saveSearchResult(id,t,files,choice,error);currentTrack=t.id;store.stage(id,"search",done,total);store.job(id,"running",done+" / "+total+" searched · sources selected automatically");changed();}
        });ImportStore.Collection result=store.collection(id);store.job(id,"idle",result.ready+" on phone · "+result.queued+" selected"+(result.review>0?" · "+result.review+" alternatives":"")+(result.failed>0?" · "+result.failed+" not found":"")+". Tap a song to change its source; Download selected saves the files.");
    }
    private void saveSearchResult(String id,ImportTrack wanted,List<JSONObject> ranked,JSONObject selected,String error)throws Exception {
        android.database.sqlite.SQLiteDatabase db=store.getWritableDatabase();db.beginTransaction();try{ImportTrack fresh=store.trackById(wanted.id);if(fresh==null||fresh.ready()||!fresh.path.isEmpty()||!fresh.title.equals(wanted.title)||!fresh.artist.equals(wanted.artist)||!fresh.album.equals(wanted.album)||fresh.duration!=wanted.duration||!fresh.sourceId.equals(wanted.sourceId))return;
            List<JSONObject> visible=new ArrayList<>();if(selected!=null)visible.add(selected);for(JSONObject file:ranked)if(selected==null||!file.optString("user").equals(selected.optString("user"))||!file.optString("path").equals(selected.optString("path")))visible.add(file);
            fresh.candidates=ImportCandidates.reviewChoices(visible).toString();if(selected!=null)choose(fresh,selected);else{reviewResults(fresh,new JSONArray(fresh.candidates));if(error!=null&&!error.isEmpty())fresh.error=error;}store.update(id,fresh);db.setTransactionSuccessful();}finally{db.endTransaction();}
    }
    private boolean saveAlbumTrack(String id,ImportTrack update){
        android.database.sqlite.SQLiteDatabase db=store.getWritableDatabase();db.beginTransaction();try{ImportTrack current=store.trackById(update.id);if(current==null||current.ready()||!current.path.isEmpty())return false;store.update(id,update);db.setTransactionSuccessful();return true;}finally{db.endTransaction();}
    }
    public static boolean pendingTrack(ImportTrack track,boolean searchOnly,String onlyTrack,boolean albumFolders){
        if((!onlyTrack.isEmpty()&&!track.id.equals(onlyTrack))||track.ready())return false;
        if(searchOnly&&albumFolders)return track.path.isEmpty()&&!track.album.trim().isEmpty();
        return !track.state.equals("review")&&(searchOnly?track.path.isEmpty():!track.path.isEmpty());
    }
    public static List<ImportTrack> pendingTracks(List<ImportTrack> tracks,boolean searchOnly,String onlyTrack,boolean albumFolders){
        List<ImportTrack> pending=new ArrayList<>();for(ImportTrack track:tracks)if(pendingTrack(track,searchOnly,onlyTrack,albumFolders))pending.add(track);
        if(searchOnly&&albumFolders)pending.sort(Comparator.comparing((ImportTrack track)->TrackMatcher.albumKey(track)).thenComparingInt(track->track.ordinal));return pending;
    }
    /** Album discovery enriches existing offers and never chooses or downloads a source. */
    public static boolean reviewAlbumResults(ImportTrack track,List<JSONObject> offers,String preference)throws JSONException {
        if(track.ready()||!track.path.isEmpty()||offers.isEmpty())return false;
        List<JSONObject> previous=ImportCandidates.rank(track,new JSONArray(track.candidates),preference);
        Map<String,JSONObject> union=new LinkedHashMap<>();for(JSONObject file:previous)union.put(file.optString("user")+"\n"+file.optString("path"),file);
        for(JSONObject file:offers){String key=file.optString("user")+"\n"+file.optString("path");if(union.containsKey(key)||union.size()<400)union.put(key,file);}JSONArray combined=new JSONArray();for(JSONObject file:union.values())combined.put(file);
        List<JSONObject> merged=ImportCandidates.rank(track,combined,preference);
        if(merged.isEmpty())return false;reviewResults(track,ImportCandidates.reviewChoices(merged));return true;
    }
    private List<JSONObject> searchCandidates(String id,ImportTrack t,int step,int total,boolean wholeAlbum,Map<String,JSONArray> cache)throws Exception {
        String preference=store.setting("quality","lossless"),albumQuery=TrackMatcher.albumQuery(t);List<JSONObject> album=Collections.emptyList();String key=TrackMatcher.albumKey(t);
        if(wholeAlbum&&!albumQuery.isEmpty())album=ImportCandidates.rank(t,albumFiles(id,t,step,total,albumQuery,key,cache),preference,true);
        // A broad album query often supplies every track from the same peers in one request.
        if(compatibleChoices(album)>=8)return album;
        String query=TrackMatcher.trackQuery(t);JSONArray files=search(id,t,step,total,query,false);List<JSONObject> primary=ImportCandidates.rank(t,files,preference);
        if(!albumQuery.isEmpty()&&(compatibleChoices(primary)<8||cache.containsKey(key)))album=ImportCandidates.rank(t,albumFiles(id,t,step,total,albumQuery,key,cache),preference,true);
        if(primary.isEmpty()&&album.isEmpty()){String broad=TrackMatcher.titleQuery(t);if(!broad.isEmpty()&&!broad.equals(query))primary=ImportCandidates.rank(t,search(id,t,step,total,broad,false),preference);}
        return ImportCandidates.rank(t,ImportCandidates.merge(primary,album),preference);
    }
    private static int compatibleChoices(List<JSONObject> files){int count=0;for(JSONObject file:files)if(file.optInt("strictScore")>=70&&file.optBoolean("exactTitle"))count++;return count;}
    private JSONArray albumFiles(String id,ImportTrack t,int step,int total,String query,String key,Map<String,JSONArray> cache)throws Exception {
        JSONArray cached=cache.get(key);if(cached!=null)return cached;JSONArray result=search(id,t,step,total,query,true);cache.put(key,result);return result;
    }
    private JSONArray search(String id,ImportTrack t,int step,int total,String query,boolean album)throws Exception {
        check();if(query.isEmpty())return new JSONArray();String text="Searching "+step+" / "+total+" · "+(album?"album: ":"song: ")+query;
        store.job(id,"running",text);notice(text,true);changed();JSONArray result=SoulseekNative.call(new JSONObject().put("op","search").put("query",query)).getJSONArray("files");check();return result;
    }
    /** Search is a list of offers; only choose() grants a file permission to enter the queue. */
    public static void reviewResults(ImportTrack t,JSONArray choices){
        if(t.ready()||!t.path.isEmpty())return;t.candidates=choices.toString();t.state=choices.length()>0?"review":"failed";
        t.error=choices.length()>0?choices.length()+" peer files found · tap to choose a download":"No matching peer found. Check artist/title, add an album name, or retry later.";
    }
    public static void choose(ImportTrack t,JSONObject candidate)throws JSONException {t.peer=candidate.getString("user");t.path=candidate.getString("path");t.size=candidate.getLong("size");t.bytes=t.speed=0;t.queue=-1;t.state="queued";t.error="";t.qualityBadge=QualityBadge.fromSoulseekCandidate(candidate);}
    private boolean tryAdvanceSoulseekCandidate(ImportTrack t){
        try{
            if(t.candidates==null||t.candidates.equals("[]"))return false;
            List<JSONObject> ranked=ImportCandidates.rank(t,new JSONArray(t.candidates),store.setting("quality","lossless"));
            for(JSONObject cand:ranked){
                String u=cand.optString("user",""),p=cand.optString("path","");
                if(u.isEmpty()||p.isEmpty())continue;
                if(u.equals(t.peer)&&p.equals(t.path))continue;
                choose(t,cand);
                return true;
            }
        }catch(Exception ignored){}
        return false;
    }
    private void download(String id,ImportTrack t,int step,int totalTracks)throws Exception {
        try{
            downloadOnce(id,t,step,totalTracks);
        }catch(InterruptedIOException pause){
            throw pause;
        }catch(Exception err){
            if(!cancel.get()&&t.bytes<65536L&&currentAlbum.isEmpty()&&tryAdvanceSoulseekCandidate(t)){
                try{SoulseekNative.call(new JSONObject().put("op","remove").put("user",t.peer).put("path",t.path));}catch(Exception ignored){}
                saveDownload(id,t);
                changed();
                downloadOnce(id,t,step,totalTracks);
                return;
            }
            throw err;
        }
    }
    private void downloadOnce(String id,ImportTrack t,int step,int totalTracks)throws Exception {
        checkCancelAndNetwork(downloadMode);requireMusicWrite();
        File root=new File(getExternalFilesDir(null),"Imports/"+id+"/"+t.id);if(!root.exists()&&!root.mkdirs())throw new IOException("Storage is unavailable");
        if(t.qualityBadge==null||t.qualityBadge.isEmpty()){
            String ext=ImportCandidates.extension(t.path).toUpperCase(Locale.ROOT);
            if(!ext.isEmpty())t.qualityBadge="SLSK · "+ext;
        }
        String fileName=t.path.replace('\\','/').substring(t.path.replace('\\','/').lastIndexOf('/')+1);
        File completed=new File(root,fileName),partial=new File(completed.getAbsolutePath()+".part");
        boolean alreadyCompleted=completed.isFile()&&(t.size<=0||completed.length()==t.size);
        if(!alreadyCompleted){
            if(root.getUsableSpace()<Math.max(0L,t.size-t.bytes)*2L)throw new IOException("There is not enough free space to import this song.");
            prepareSource(root,t.peer+"\n"+t.path+"\n"+t.size);
            long diskBytes=partial.isFile()?partial.length():0L;
            long shownBytes=Math.max(Math.max(0L,t.bytes),t.size>0?Math.min(t.size,diskBytes):diskBytes);
            t.bytes=shownBytes;
            t.state="downloading";saveDownload(id,t);
            setProgressState(step,totalTracks,formatTrackTitle(t),t.bytes,t.size,0L,t.qualityBadge);changed();
            check();
            JSONObject request=new JSONObject().put("op","download").put("user",t.peer).put("path",t.path).put("size",t.size).put("directory",root.getAbsolutePath());
            SoulseekNative.call(request);
            long progressAt=SystemClock.elapsedRealtime(),begin=progressAt,last=t.bytes,lastSample=progressAt;long smoothedRate=0L;
            while(true){
                checkCancelAndNetwork(downloadMode);
                Thread.sleep(1000);
                if(completed.isFile()&&(t.size<=0||completed.length()==t.size)){
                    t.bytes=completed.length();t.size=t.bytes;break;
                }
                JSONObject status;
                try{
                    status=SoulseekNative.call(new JSONObject().put("op","status").put("user",t.peer).put("path",t.path));
                }catch(Exception stErr){
                    if(completed.isFile()&&(t.size<=0||completed.length()==t.size)){t.bytes=completed.length();t.size=t.bytes;break;}
                    throw stErr;
                }
                String state=status.getString("state");
                long partialLen=completed.isFile()?completed.length():(partial.isFile()?partial.length():0L);
                long rawBytes=status.optLong("bytes");
                long bytes=Math.max(rawBytes,t.size>0?Math.min(t.size,partialLen):partialLen);
                long now=SystemClock.elapsedRealtime();
                long instRate=bytes>=last?(bytes-last)*1000/Math.max(1,now-lastSample):0;
                if(bytes>last){progressAt=now;smoothedRate=smoothedRate==0L?instRate:(smoothedRate*3L+instRate*2L)/5L;}
                last=bytes;lastSample=now;
                int queue=status.optInt("queue",-1);
                if(currentAlbum.isEmpty())store.progress(t.id,bytes,t.size,smoothedRate,queue);else store.albumFileProgress(t.id,bytes,t.size,smoothedRate,queue);
                t.bytes=bytes;t.speed=smoothedRate;t.queue=queue;
                setProgressState(step,totalTracks,formatTrackTitle(t),bytes,t.size,smoothedRate,t.qualityBadge);
                notice(queue>0?(t.title+" · Queue #"+queue):buildProgressLine(bytes,t.size,smoothedRate,step,totalTracks,t.qualityBadge),false);changed();
                if(state.equals("done"))break;
                if(state.equals("failed")){
                    if(completed.isFile()&&t.size>0&&completed.length()==t.size)break;
                    throw new IOException(status.optString("error","Peer could not send this song"));
                }
                long stallLimit=queue>0?180000L:75000L;
                if(SystemClock.elapsedRealtime()-progressAt>stallLimit||SystemClock.elapsedRealtime()-begin>25*60*1000L){
                    if(completed.isFile()&&t.size>0&&completed.length()==t.size)break;
                    throw new IOException("Peer stopped responding. Retry to resume this file.");
                }
            }
        }
        checkCancelAndNetwork(downloadMode);
        if(!completed.isFile()||(t.size>0&&completed.length()!=t.size))throw new IOException("Incomplete song. Retry to resume it.");
        File marker=new File(root,"source.txt");
        // Validate that a complete transfer is decodable audio before publishing it.
        try(MediaMetadataRetriever reader=new MediaMetadataRetriever()){reader.setDataSource(completed.getAbsolutePath());String duration=reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);if(duration==null||Long.parseLong(duration)<=0)throw new IOException("The peer's file is not playable audio");if(t.duration<=0||!currentAlbum.isEmpty())t.duration=Long.parseLong(duration);if(!currentAlbum.isEmpty()){String title=reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE),artist=reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST),album=reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM);if(title!=null&&!title.trim().isEmpty())t.title=title;if(artist!=null&&!artist.trim().isEmpty())t.artist=artist;if(album!=null&&!album.trim().isEmpty())t.album=album;}}
        t.size=completed.length();t.bytes=t.size;
        t.qualityBadge=QualityBadge.inspectAudioFile(completed,"SLSK",t.duration);
        t.uri=publishFile(id,t,completed).toString();t.state="done";t.speed=0;t.queue=-1;t.error="";saveDownload(id,t);store.cache(t,"download",t.size,System.currentTimeMillis(),"download");
        try{SoulseekNative.call(new JSONObject().put("op","remove").put("user",t.peer).put("path",t.path));}catch(Exception ignored){}if(Build.VERSION.SDK_INT>=29){completed.delete();marker.delete();root.delete();}
    }
    private void saveDownload(String collection,ImportTrack file){if(currentAlbum.isEmpty())store.update(collection,file);else store.updateAlbumFile(currentAlbum,file);}
    /** Both partial and complete unpublished files belong to one exact peer/file source. */
    public static void prepareSource(File root,String key)throws IOException {
        File marker=new File(root,"source.txt");if(Files.isSymbolicLink(marker.toPath()))throw new IOException("Temporary source marker is invalid");
        String previous="";if(marker.exists())try(InputStream in=new FileInputStream(marker)){previous=ImportCatalog.read(in);}if(previous.equals(key))return;
        File directory=root.getCanonicalFile();File[] old=root.listFiles();if(old==null)throw new IOException("Cannot inspect temporary download storage");
        for(File file:old){if(file.getName().equals("source.txt"))continue;
            if(Files.isSymbolicLink(file.toPath()))throw new IOException("Temporary download contains a linked file");
            if(Files.isRegularFile(file.toPath(),LinkOption.NOFOLLOW_LINKS)){if(!directory.equals(file.getCanonicalFile().getParentFile())||!file.delete())throw new IOException("Cannot clear the previous download source. Retry before choosing another file.");}
        }
        try(OutputStream out=new FileOutputStream(marker)){out.write(key.getBytes(java.nio.charset.StandardCharsets.UTF_8));}
    }
    private Uri publishFile(String id,ImportTrack t,File source)throws Exception {
        String extension=source.getName().substring(source.getName().lastIndexOf('.')+1).toLowerCase(Locale.ROOT);String mime=extension.equals("flac")?"audio/flac":extension.equals("mp3")?"audio/mpeg":extension.equals("m4a")?"audio/mp4":extension.equals("webm")?"audio/webm":extension.equals("wav")?"audio/wav":extension.equals("aac")?"audio/aac":extension.equals("aiff")||extension.equals("aif")?"audio/aiff":"audio/ogg";
        String name=String.format(Locale.ROOT,"%03d - %s - %s",t.ordinal+1,t.artist,t.title).replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]","_");if(name.length()>140)name=name.substring(0,140);
        String relative="Music/anAMP/"+id.substring(0,8),display=name+"."+extension;
        if(!currentAlbum.isEmpty()){ImportStore.AlbumJob job=store.albumJob(currentAlbum);if(job==null)throw new IOException("The album download was removed");relative="Music/anAMP/"+albumComponent(job.artist,"Unknown artist")+"/"+albumComponent(job.album,"Album");String path=t.path.replace('\\','/'),within=path.substring(job.folder.length()+1),sub=within.lastIndexOf('/')<0?"":within.substring(0,within.lastIndexOf('/'));if(!sub.isEmpty())for(String part:sub.split("/"))relative+="/"+albumComponent(part,"Disc");display=source.getName().replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]","_");}
        String tree=store.setting("library.tree","");if(!tree.isEmpty()){
            String artist=t.artist,album=t.album,sub="";if(!currentAlbum.isEmpty()){ImportStore.AlbumJob job=store.albumJob(currentAlbum);if(job==null)throw new IOException("The album download was removed");artist=job.artist;album=job.album;String within=t.path.replace('\\','/').substring(job.folder.length()+1);int slash=within.lastIndexOf('/');if(slash>=0)sub=within.substring(0,slash);}
            return publishToTree(Uri.parse(tree),artist,album,sub,display,mime,source);
        }
        if(Build.VERSION.SDK_INT<29)return Uri.fromFile(source);
        ContentValues v=new ContentValues();v.put(MediaStore.Audio.Media.DISPLAY_NAME,display);v.put(MediaStore.Audio.Media.MIME_TYPE,mime);v.put(MediaStore.Audio.Media.TITLE,t.title);v.put(MediaStore.Audio.Media.ARTIST,t.artist);v.put(MediaStore.Audio.Media.ALBUM,t.album);v.put(MediaStore.Audio.Media.RELATIVE_PATH,relative);v.put(MediaStore.Audio.Media.IS_PENDING,1);Uri uri=getContentResolver().insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,v);if(uri==null)throw new IOException("Could not save the song to Music");
        try(InputStream in=new FileInputStream(source);OutputStream out=getContentResolver().openOutputStream(uri)){
            if(out==null)throw new IOException("Could not open Music storage");byte[] buffer=new byte[8192];int n;while((n=in.read(buffer))!=-1){checkCancelAndNetwork(downloadMode);out.write(buffer,0,n);}out.flush();v.clear();v.put(MediaStore.Audio.Media.IS_PENDING,0);getContentResolver().update(uri,v,null,null);return uri;
        }catch(Exception e){getContentResolver().delete(uri,null,null);throw e;}
    }
    private static String albumComponent(String value,String fallback){String safe=value.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]","_").replaceAll("^[. ]+|[. ]+$","");if(safe.isEmpty())safe=fallback;return safe.substring(0,Math.min(100,safe.length()));}
    /** Downloads and local indexing use the same user-selected Music folder. */
    private Uri publishToTree(Uri tree,String artist,String album,String sub,String name,String mime,File source)throws Exception {
        requireMusicWrite();
        Uri parent=DocumentsContract.buildDocumentUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree));parent=albumDirectory(tree,parent,albumComponent(artist,"Unknown artist"));parent=albumDirectory(tree,parent,albumComponent(album,"Imported tracks"));if(!sub.isEmpty())for(String part:sub.split("/"))parent=albumDirectory(tree,parent,albumComponent(part,"Disc"));
        Map<String,DocumentEntry> children=albumChildren(tree,parent);String selected=uniqueDocumentName(name,children.keySet());Uri target=DocumentsContract.createDocument(getContentResolver(),parent,mime,selected);if(target==null)throw new IOException("The Music folder could not create an audio file");
        String targetId=DocumentsContract.getDocumentId(target);for(DocumentEntry existing:children.values())if(existing.id.equals(targetId))throw new IOException("The Music folder returned an existing file. Choose another folder before retrying.");
        try{
            try(InputStream in=new FileInputStream(source);OutputStream out=getContentResolver().openOutputStream(target,"w")){
                if(out==null)throw new IOException("The Music folder is not writable");byte[] buffer=new byte[32768];int n;long checked=0;while((n=in.read(buffer))!=-1){if(cancel.get()||closing)throw new InterruptedIOException("Paused. Your partial file is saved.");long now=SystemClock.elapsedRealtime();if(now-checked>=750){checkCancelAndNetwork(downloadMode);checked=now;}out.write(buffer,0,n);}out.flush();
            }
            try(Cursor size=getContentResolver().query(target,new String[]{DocumentsContract.Document.COLUMN_SIZE},null,null,null)){if(size!=null&&size.moveToFirst()&&!size.isNull(0)&&size.getLong(0)>=0&&size.getLong(0)!=source.length())throw new IOException("The Music folder saved an incomplete file. Retry the download.");}return target;
        }catch(Exception failure){try{DocumentsContract.deleteDocument(getContentResolver(),target);}catch(Exception ignored){}throw failure;}
    }
    private void requireMusicWrite()throws IOException {
        String saved=store.setting("library.tree","");if(saved.isEmpty())return;Uri tree=Uri.parse(saved);for(UriPermission permission:getContentResolver().getPersistedUriPermissions())if(permission.getUri().equals(tree)&&permission.isReadPermission()&&permission.isWritePermission())return;
        throw new IOException("Choose Music folder again to allow saving downloads to it.");
    }
    private static final class DocumentEntry {String id,mime;DocumentEntry(String id,String mime){this.id=id;this.mime=mime;}}
    private Map<String,DocumentEntry> albumChildren(Uri tree,Uri parent)throws IOException {
        Map<String,DocumentEntry> entries=new HashMap<>();Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,DocumentsContract.getDocumentId(parent));String[] columns={DocumentsContract.Document.COLUMN_DOCUMENT_ID,DocumentsContract.Document.COLUMN_DISPLAY_NAME,DocumentsContract.Document.COLUMN_MIME_TYPE};
        try(Cursor cursor=getContentResolver().query(children,columns,null,null,null)){if(cursor==null)throw new IOException("The Music folder is unavailable");int count=0;while(cursor.moveToNext()){if(++count>10000)throw new IOException("Choose a Music folder with fewer than 10,000 items per directory");entries.put(cursor.getString(1),new DocumentEntry(cursor.getString(0),cursor.getString(2)));}}return entries;
    }
    private Uri albumDirectory(Uri tree,Uri parent,String name)throws IOException {
        String key=parent.toString()+"\n"+name;Uri cached=albumDirectories.get(key);if(cached!=null)return cached;Map<String,DocumentEntry> entries=albumChildren(tree,parent);DocumentEntry found=entries.get(name);Uri result;
        if(found!=null&&DocumentsContract.Document.MIME_TYPE_DIR.equals(found.mime))result=DocumentsContract.buildDocumentUriUsingTree(tree,found.id);
        else {String chosen=found==null?name:uniqueDocumentName(name,entries.keySet());try{result=DocumentsContract.createDocument(getContentResolver(),parent,DocumentsContract.Document.MIME_TYPE_DIR,chosen);}catch(java.io.FileNotFoundException e){throw new IOException("Cannot create the album folder",e);}if(result==null)throw new IOException("Cannot create the album folder");String id=DocumentsContract.getDocumentId(result);for(DocumentEntry existing:entries.values())if(existing.id.equals(id))throw new IOException("The Music folder returned an existing document");}
        albumDirectories.put(key,result);return result;
    }
    private static String uniqueDocumentName(String name,Set<String> names)throws IOException {
        if(!names.contains(name))return name;int dot=name.lastIndexOf('.');String stem=dot>0?name.substring(0,dot):name,extension=dot>0?name.substring(dot):"";for(int i=2;i<=1000;i++){String chosen=stem+" ("+i+")"+extension;if(!names.contains(chosen))return chosen;}throw new IOException("There are too many files with this name in the album folder");
    }
    private void checkCancelAndNetwork(boolean download)throws InterruptedIOException {
        checkNetwork(download);
    }
    private void check()throws Exception {
        checkNetwork(downloadMode);
        if(SystemClock.elapsedRealtime()-lastConnectionCheck>10000){
            lastConnectionCheck=SystemClock.elapsedRealtime();
            if(!SoulseekNative.call(new JSONObject().put("op","connection")).optBoolean("connected")){
                try{SoulseekNative.call(new JSONObject().put("op","disconnect"));}catch(Exception ignored){}
                if(ImportCredentials.exists(this)){
                    try{connectAccount();return;}catch(Exception ignored){}
                }
                connected=false;store.connection("error","Connection lost. Tap Connect to try again.",store.setting("network.user",""));throw new InterruptedIOException("Connection lost. Reconnect before resuming.");
            }
        }
    }
    private void checkNetwork(boolean download)throws InterruptedIOException {
        if(closing||cancel.get()||Thread.currentThread().isInterrupted())throw new InterruptedIOException("Paused. Your partial files are saved.");
        ConnectivityManager manager=getSystemService(ConnectivityManager.class);NetworkCapabilities caps=manager.getNetworkCapabilities(manager.getActiveNetwork());if(caps==null||!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET))throw new InterruptedIOException("The phone is offline. Connect to a network and try again.");
        if(download&&store.setting("wifi","true").equals("true")&&!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)&&!caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))throw new InterruptedIOException("Wi-Fi only is selected. Connect to Wi-Fi or change Downloads to Any network.");
    }
    private void disconnect(String reason){if(closing)return;closing=true;connected=false;cancel.set(true);pendingJobs.clear();clearProgressState();releaseLocks();if(!current.isEmpty()&&running)pauseCurrent();io.execute(()->{try{SoulseekNative.call(new JSONObject().put("op","disconnect"));}catch(Exception ignored){}});store.connection("disconnected",reason,store.setting("network.user",""));changed();main.post(()->{stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();});}
    private void pauseCurrent(){if(currentAlbum.isEmpty())store.pause(current);else{store.pauseAlbumJob(currentAlbum);store.job(current,"paused","Album paused. Your partial files are saved.");}}
    private static String loginError(Throwable e){String text=message(e);if(text.toLowerCase(Locale.ROOT).contains("authentication")||text.toLowerCase(Locale.ROOT).contains("sign-in"))return "Authentication failed. Check the username and password and reconnect.";return "Could not connect: "+text;}
    private static String message(Throwable e){String text=e.getMessage();return text==null?"The import could not finish. Retry to continue.":text.substring(0,Math.min(220,text.length()));}
    private String lang(){
        String l=org.acoustixaudio.eva.LocaleHelper.getLanguage(this);
        if(l==null||l.isEmpty())l=Locale.getDefault().getLanguage();
        return l==null?"en":l;
    }
    private static String formatTrackTitle(ImportTrack t){
        if(t==null)return "";
        return (t.artist!=null&&!t.artist.isEmpty())?(t.artist+" — "+t.title):t.title;
    }
    private void setProgressState(int step,int total,String title,long bytes,long size,long speed,String quality){
        notifStep=step;notifTotal=total;notifTrackTitle=title==null?"":title;notifQuality=quality==null?"":quality;notifBytes=Math.max(0L,bytes);notifSize=Math.max(0L,size);notifSpeed=Math.max(0L,speed);
    }
    private void clearProgressState(){
        notifStep=0;notifTotal=0;notifTrackTitle="";notifQuality="";notifBytes=0L;notifSize=0L;notifSpeed=0L;
    }
    private String buildProgressLine(long bytes,long size,long speed,int step,int total,String quality){
        String l=lang();
        boolean ru="ru".equals(l),es="es".equals(l);
        String dlLabel=ru?"Скачано: ":es?"Descargado: ":"Downloaded: ";
        String leftLabel=ru?"Осталось: ":es?"Restante: ":"Left: ";
        String speedUnit=ru?"/с":"/s";
        StringBuilder sb=new StringBuilder();
        if(quality!=null&&!quality.isEmpty())sb.append("[").append(quality).append("] ");
        sb.append(dlLabel).append(ImportCandidates.bytes(bytes));
        if(size>bytes){
            long rem=size-bytes;
            int pct=(int)Math.min(100L,bytes*100L/size);
            sb.append(" · ").append(leftLabel).append(ImportCandidates.bytes(rem)).append(" (").append(pct).append("%)");
        }
        sb.append(" · ").append(ImportCandidates.bytes(speed)).append(speedUnit);
        if(total>step&&step>0){
            int remTracks=total-step;
            sb.append(ru?" · осталось треков: ":es?" · pistas rest.: ":" · tracks left: ").append(remTracks);
        }
        return sb.toString();
    }
    private Notification notification(String text){
        String l=lang();
        boolean ru="ru".equals(l),es="es".equals(l);
        PendingIntent open=PendingIntent.getActivity(this,0,new Intent(this,ImportActivity.class).putExtra("collection",current),PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        PendingIntent pause=PendingIntent.getService(this,1,new Intent(this,ImportService.class).setAction(running?PAUSE:DISCONNECT),PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        String title="anAMP · "+(running&&!notifTrackTitle.isEmpty()?((notifTotal>1?"["+notifStep+"/"+notifTotal+"] ":"")+notifTrackTitle):(running?(ru?"Загрузка музыки":es?"Descarga de música":"Music import"):"Soulseek"));
        String body=text;
        if(running&&notifBytes>0L){
            body=buildProgressLine(notifBytes,notifSize,notifSpeed,notifStep,notifTotal,notifQuality);
        }
        NotificationCompat.Builder b=new NotificationCompat.Builder(this,CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(new NotificationCompat.BigTextStyle().bigText(body))
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(0,running?(ru?"Пауза":es?"Pausar":"Pause"):(ru?"Откл.":es?"Desconectar":"Disconnect"),pause);
        if(running){
            if(notifSize>0L){
                b.setProgress(1000,(int)Math.min(1000L,notifBytes*1000L/notifSize),false);
            }else{
                b.setProgress(1000,0,true);
            }
        }
        return b.build();
    }
    private void enterForeground(Notification n){try{if(Build.VERSION.SDK_INT>=29)startForeground(NOTICE,n,ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);else startForeground(NOTICE,n);}catch(RuntimeException ignored){}}
    private void notice(String text,boolean force){lastText=text;if(force||SystemClock.elapsedRealtime()-lastNotice>=1500){lastNotice=SystemClock.elapsedRealtime();try{getSystemService(NotificationManager.class).notify(NOTICE,notification(text));}catch(SecurityException ignored){}}}
    private void changed(){
        Intent i=new Intent(CHANGED).setPackage(getPackageName()).putExtra("collection",current).putExtra("message",lastText).putExtra("track",currentTrack).putExtra("albumjob",currentAlbum);
        sendBroadcast(i);
    }
    @Override public IBinder onBind(Intent intent){return null;}
    @Override public void onTimeout(int startId,int type){cancel.set(true);if(!current.isEmpty())pauseCurrent();disconnect("Connection time limit reached. Connect again to resume.");}
    @Override public void onDestroy(){closing=true;connected=false;cancel.set(true);pendingJobs.clear();releaseLocks();main.removeCallbacksAndMessages(null);io.shutdownNow();try{if(running&&!currentAlbum.isEmpty())pauseCurrent();if(store.setting("network.state","").equals("connected")||store.setting("network.state","").equals("connecting"))store.connection("disconnected","Disconnected. Tap Connect to search again.",store.setting("network.user",""));}catch(Exception ignored){}super.onDestroy();
        // This is only the disposable import process; the player service is untouched.
        new Handler(Looper.getMainLooper()).postDelayed(()->android.os.Process.killProcess(android.os.Process.myPid()),400);
    }
}
