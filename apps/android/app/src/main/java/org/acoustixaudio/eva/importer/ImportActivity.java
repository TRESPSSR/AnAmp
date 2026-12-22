package org.acoustixaudio.eva.importer;

import android.Manifest;
import android.content.*;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.view.*;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.materialswitch.MaterialSwitch;
import org.acoustixaudio.eva.ClassicUi;
import org.acoustixaudio.eva.LocaleHelper;
import nl.mattix.alpaca.MainActivity;
import nl.mattix.alpaca.state.OnlineMusic;
import nl.mattix.alpaca.R;
import org.json.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/** Unified playlist builder, local folder/file importer, Soulseek download queue. */
public final class ImportActivity extends AppCompatActivity {
    public static void open(Context context) {
        context.startActivity(new Intent(context, ImportActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }
    private static final int FILE=81,FOLDER=82,AUDIO=83,NOTIFY=84,VK=85,LOCAL_FILES=86,PLAYLIST_FOLDER=87;
    public static final int STATUS_ID=View.generateViewId(),PROGRESS_ID=View.generateViewId(),LIST_ID=View.generateViewId();
    private final ExecutorService io=new ThreadPoolExecutor(1,1,0,TimeUnit.MILLISECONDS,new LinkedBlockingQueue<>()){@Override protected void terminated(){if(store!=null)store.close();}};
    private final Handler main=new Handler(Looper.getMainLooper());
    private ImportStore store;
    private TextView title,summary,status,connectionLabel,filterLabel,folderLabel,createHeader;
    private ProgressBar progress;
    private MaterialButton connectionButton,searchButton,downloadButton,addButton,localButton,openButton,linkButton,folderButton,jobsButton;
    private MaterialButton homeCreateBtn,homeSearchBtn,homeFolderBtn,homeFilesBtn,homeListBtn,homeAlbumBtn;
    private MaterialButton qualFormatChip,qualFallbackChip,qualWifiChip;
    private MaterialButton selAllBtn,delSelBtn,sortBtn,resetBtn;
    private LinearLayout homeSection,playlistSection,manageBar,qualityChipRow;
    private Runnable pendingNativeAction,pendingFolderAction;private List<ImportStore.AlbumJob> albumJobs=new ArrayList<>();
    private ListView list;
    private RowAdapter adapter;
    private ClassicUi.Palette palette;
    private String collection="",selectedTrack="",pendingSource="",pendingFile="",pendingTrack="",tree="",quality="lossless",wifi="true",networkState="disconnected",networkMessage="",networkUser="",folderAction="";
    private String pendingReimportQuery="";
    private int pendingNetwork=-1,filter;
    private boolean busy,resumed,refreshQueued,setupShown,folderSkipped,accountSaved,askedNotificationsThisSession,skipNextResumeRefresh;private volatile boolean closing;
    private long refreshed;
    private final LinkedHashSet<String> changedTracks=new LinkedHashSet<>();
    private final Set<String> selectedIds=new LinkedHashSet<>();
    private String updateCollection="";private long updateGeneration;private boolean updateDirty,updateAllRows;
    private Runnable updateDispatch;
    private ImportStore.Collection detail;
    private List<ImportStore.Collection> collections=new ArrayList<>();
    private List<ImportTrack> tracks=new ArrayList<>(),visibleTracks=tracks;
    private final BroadcastReceiver changes=new BroadcastReceiver(){
        @Override public void onReceive(Context c,Intent intent){
            String id=intent.getStringExtra("collection"),track=intent.getStringExtra("track");
            requestUpdate(collection.isEmpty()||collection.equals(id)?track:"connection");
        }
    };
    @Override protected void attachBaseContext(Context newBase){super.attachBaseContext(LocaleHelper.wrap(newBase));}
    @Override protected void onCreate(Bundle saved){
        super.onCreate(saved);setVolumeControlStream(android.media.AudioManager.STREAM_MUSIC);store=new ImportStore(this);palette=ClassicUi.fromPrefs(this);
        if(saved!=null){
            collection=saved.getString("collection","");selectedTrack=saved.getString("track","");pendingSource=saved.getString("source","");pendingFile=saved.getString("file","");pendingNetwork=saved.getInt("network",-1);folderAction=saved.getString("folderAction","");filter=saved.getInt("filter");pendingTrack=saved.getString("searchTrack","");
            ArrayList<String> sel=saved.getStringArrayList("selectedIds");if(sel!=null)selectedIds.addAll(sel);
        }else{
            collection=getIntent().getStringExtra("collection");if(collection==null)collection="";
            pendingSource=getIntent().getStringExtra("source");if(pendingSource==null)pendingSource="";
            pendingReimportQuery=getIntent().getStringExtra("reimport.query");if(pendingReimportQuery==null)pendingReimportQuery="";
            Uri file=getIntent().getParcelableExtra("file");if(file!=null)pendingFile=file.toString();
        }
        build();getOnBackPressedDispatcher().addCallback(this,new OnBackPressedCallback(true){@Override public void handleOnBackPressed(){back();}});
        ImportWebCatalog.cleanYoutubeTitles=store.setting("source.clean.titles","true").equals("true");
        skipNextResumeRefresh=true;
        refresh(true,()->{
            if(!pendingSource.isEmpty()){String source=pendingSource;ensureFolder("link",()->loadLink(source));}
            else if(!pendingFile.isEmpty()){String file=pendingFile;ensureFolder("file",()->loadFile(Uri.parse(file)));}
            else if(!pendingReimportQuery.isEmpty()){String rq=pendingReimportQuery;pendingReimportQuery="";main.post(()->runTrackSearch(rq));}
            else maybeSetup();
        });
    }
    private String tr(String en,String ru,String es){
        String l=LocaleHelper.getLanguage(this);
        if("ru".equals(l)||(l.isEmpty()&&Locale.getDefault().getLanguage().equals("ru")))return ru;
        if("es".equals(l)||(l.isEmpty()&&Locale.getDefault().getLanguage().equals("es")))return es;
        return en;
    }
    private void build(){
        WindowCompat.setDecorFitsSystemWindows(getWindow(),false);
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setBackgroundColor(palette.windowBg);
        ViewCompat.setOnApplyWindowInsetsListener(root,(v,i)->{androidx.core.graphics.Insets safe=i.getInsets(WindowInsetsCompat.Type.systemBars()|WindowInsetsCompat.Type.displayCutout()|WindowInsetsCompat.Type.ime());root.setPadding(dp(8)+safe.left,safe.top,dp(8)+safe.right,safe.bottom);return i;});
        LinearLayout toolbar=new LinearLayout(this);toolbar.setBaselineAligned(false);toolbar.setGravity(Gravity.CENTER_VERTICAL);toolbar.setBackground(ClassicUi.titleBarDrawable(this,palette));toolbar.setPadding(dp(4),dp(4),dp(4),dp(4));
        MaterialButton back=button("◄",this::back);back.setTextSize(14);back.setContentDescription(getString(R.string.action_back));toolbar.addView(back,new LinearLayout.LayoutParams(dp(44),dp(36)));
        TextView label=text(getString(R.string.import_title),13,palette.titleText);label.setTypeface(Typeface.MONOSPACE,Typeface.BOLD);label.setShadowLayer(2f,1f,1f,0xff000000);label.setPadding(dp(8),0,dp(8),0);toolbar.addView(label,new LinearLayout.LayoutParams(0,dp(36),1));
        MaterialButton options=button("≡",this::settings);options.setTextSize(16);options.setContentDescription(getString(R.string.import_menu_settings));toolbar.addView(options,new LinearLayout.LayoutParams(dp(44),dp(36)));
        LinearLayout.LayoutParams tbp=new LinearLayout.LayoutParams(-1,-2);tbp.bottomMargin=dp(6);root.addView(toolbar,tbp);

        boolean wide=getResources().getConfiguration().orientation==android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        LinearLayout chrome=new LinearLayout(this);chrome.setOrientation(LinearLayout.VERTICAL);chrome.setBackground(ClassicUi.bevelPanel(this,palette,false));chrome.setPadding(dp(8),dp(8),dp(8),dp(8));

        // Single unified Music Folder bar (no duplicate tabs or extra pickers)
        LinearLayout folderRow=new LinearLayout(this);folderRow.setBaselineAligned(false);folderRow.setGravity(Gravity.CENTER_VERTICAL);
        folderButton=button(getString(R.string.import_folder_btn),()->{if(jobRunning())toast(tr("Pause downloads before changing the folder.","Поставьте загрузки на паузу перед сменой папки.","Pausa las descargas antes de cambiar la carpeta."));else pick(FOLDER);});folderButton.setIconResource(R.drawable.ic_music_folder);folderButton.setIconSize(dp(20));folderRow.addView(folderButton,new LinearLayout.LayoutParams(dp(146),dp(50)));
        folderLabel=text(getString(R.string.import_folder_unset),11,palette.textPrimary);folderLabel.setBackground(ClassicUi.bevelPanel(this,palette,true));folderLabel.setPadding(dp(8),dp(4),dp(8),dp(4));folderLabel.setMaxLines(2);folderLabel.setEllipsize(TextUtils.TruncateAt.END);folderLabel.setOnClickListener(v->folderPrompt());
        LinearLayout.LayoutParams flp=new LinearLayout.LayoutParams(0,dp(50),1);flp.leftMargin=dp(4);folderRow.addView(folderLabel,flp);chrome.addView(folderRow);

        // Soulseek account bar + quality summary
        LinearLayout connectionRow=new LinearLayout(this);connectionRow.setBaselineAligned(false);connectionRow.setGravity(Gravity.CENTER_VERTICAL);connectionRow.setPadding(0,dp(6),0,dp(2));
        connectionLabel=text(getString(R.string.import_conn_disconnected)+"\n"+getString(R.string.import_conn_sub_wait),12,palette.textMuted);connectionLabel.setBackground(ClassicUi.bevelPanel(this,palette,true));connectionLabel.setPadding(dp(8),dp(4),dp(8),dp(4));connectionLabel.setMaxLines(2);connectionLabel.setEllipsize(TextUtils.TruncateAt.END);connectionLabel.setOnClickListener(v->accountMenu());connectionRow.addView(connectionLabel,new LinearLayout.LayoutParams(0,dp(52),1));
        connectionButton=accentButton(getString(R.string.import_btn_connect),this::connectClicked);LinearLayout.LayoutParams cbp=new LinearLayout.LayoutParams(dp(112),dp(50));cbp.leftMargin=dp(4);connectionRow.addView(connectionButton,cbp);chrome.addView(connectionRow);

        // Interactive bright-green LED Quality & Network chips
        qualityChipRow=new LinearLayout(this);qualityChipRow.setOrientation(LinearLayout.HORIZONTAL);qualityChipRow.setBaselineAligned(false);qualityChipRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams qrp=new LinearLayout.LayoutParams(-1,-2);qrp.topMargin=dp(6);qrp.bottomMargin=dp(6);
        qualFormatChip=ledChipButton("",this::qualitySettings);
        qualFallbackChip=ledChipButton("",this::toggleFallbackQuick);
        qualWifiChip=ledChipButton("",this::toggleWifiQuick);
        LinearLayout.LayoutParams qf1=new LinearLayout.LayoutParams(0,dp(34),1.35f);
        LinearLayout.LayoutParams qf2=new LinearLayout.LayoutParams(0,dp(34),1.05f);qf2.leftMargin=dp(4);
        LinearLayout.LayoutParams qf3=new LinearLayout.LayoutParams(0,dp(34),0.90f);qf3.leftMargin=dp(4);
        qualityChipRow.addView(qualFormatChip,qf1);
        qualityChipRow.addView(qualFallbackChip,qf2);
        qualityChipRow.addView(qualWifiChip,qf3);
        chrome.addView(qualityChipRow,qrp);

        // LCD Status Card (preserving STATUS_ID & PROGRESS_ID with fixed heights inside chrome)
        LinearLayout card=new LinearLayout(this);card.setOrientation(LinearLayout.VERTICAL);card.setPadding(dp(12),dp(8),dp(12),dp(8));card.setBackground(ClassicUi.bevelPanel(this,palette,true));
        title=text(getString(R.string.import_queue_title),wide?18:20,palette.textHighlight);title.setTypeface(Typeface.MONOSPACE,Typeface.BOLD);title.setMaxLines(2);title.setEllipsize(TextUtils.TruncateAt.END);card.addView(title,new LinearLayout.LayoutParams(-1,dp(52)));
        summary=text("",12,palette.textPrimary);summary.setSingleLine(true);summary.setEllipsize(TextUtils.TruncateAt.END);card.addView(summary,new LinearLayout.LayoutParams(-1,dp(22)));
        status=text("",11,palette.textPrimary);status.setId(STATUS_ID);status.setMaxLines(3);status.setEllipsize(TextUtils.TruncateAt.END);card.addView(status,new LinearLayout.LayoutParams(-1,dp(54)));
        progress=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);progress.setId(PROGRESS_ID);progress.setIndeterminate(false);progress.setMax(1000);progress.setVisibility(View.INVISIBLE);progress.setProgressTintList(ColorStateList.valueOf(palette.textHighlight));progress.setProgressBackgroundTintList(ColorStateList.valueOf(palette.bevelLight));LinearLayout.LayoutParams pp=new LinearLayout.LayoutParams(-1,dp(4));pp.topMargin=dp(4);card.addView(progress,pp);chrome.addView(card);

        // Unified Home Actions (when collection is empty)
        homeSection=new LinearLayout(this);homeSection.setOrientation(LinearLayout.VERTICAL);homeSection.setPadding(0,dp(8),0,dp(2));
        createHeader=text("▸ "+getString(R.string.import_section_create),11,palette.textHighlight);createHeader.setTypeface(Typeface.MONOSPACE,Typeface.BOLD);createHeader.setPadding(dp(2),0,0,dp(6));
        homeSection.addView(createHeader);
        homeCreateBtn=accentButton(getString(R.string.import_btn_create_pl),this::createPlaylist);
        homeSearchBtn=accentButton(getString(R.string.import_btn_yt_search),this::youtubeSearchDialog);
        homeFolderBtn=button(getString(R.string.import_local_folder),()->pick(PLAYLIST_FOLDER));
        homeFilesBtn=button(getString(R.string.import_local_files),()->pick(LOCAL_FILES));
        homeListBtn=button(getString(R.string.import_btn_import_pl),this::playlistImport);
        homeAlbumBtn=button(getString(R.string.import_btn_dl_album),this::albumEntryMenu);
        pair(homeSection,homeCreateBtn,homeSearchBtn);
        pair(homeSection,homeFolderBtn,homeFilesBtn);
        pair(homeSection,homeListBtn,homeAlbumBtn);
        linkButton=button(getString(R.string.import_btn_paste_link),this::linkOrStreamDialog);linkButton.setMaxLines(2);
        LinearLayout.LayoutParams lbp=new LinearLayout.LayoutParams(-1,dp(42));lbp.bottomMargin=dp(2);homeSection.addView(linkButton,lbp);
        chrome.addView(homeSection);

        // Unified Playlist Builder Actions (when inside a staging playlist)
        playlistSection=new LinearLayout(this);playlistSection.setOrientation(LinearLayout.VERTICAL);playlistSection.setPadding(0,dp(8),0,dp(2));
        searchButton=button(getString(R.string.import_btn_search_missing),()->{if(jobRunning())ImportService.pause(this);else{pendingTrack="";begin(1);}});
        downloadButton=button(getString(R.string.import_btn_dl_selected),()->begin(2));
        openButton=accentButton(getString(R.string.import_btn_save_open_pl),this::publish);
        addButton=button(getString(R.string.import_btn_add_music),this::addToPlaylist);
        localButton=button(getString(R.string.import_btn_match_local),this::matchLocalSmart);
        pair(playlistSection,searchButton,downloadButton);
        pair(playlistSection,addButton,localButton);
        playlistSection.addView(openButton,new LinearLayout.LayoutParams(-1,dp(40)));
        jobsButton=button(getString(R.string.import_btn_album_jobs),this::showAlbumJobs);playlistSection.addView(jobsButton,new LinearLayout.LayoutParams(-1,dp(40)));jobsButton.setVisibility(View.GONE);

        // Playlist Multi-Select, Sort & Reset Bar
        manageBar=new LinearLayout(this);manageBar.setBaselineAligned(false);manageBar.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams mbp=new LinearLayout.LayoutParams(-1,-2);mbp.topMargin=dp(2);mbp.bottomMargin=dp(4);
        selAllBtn=compactButton("☑ "+tr("All","Все","Todos"),this::toggleSelectAll);
        delSelBtn=compactButton("🗑 (0)",this::deleteSelected);
        sortBtn=compactButton("⇅ "+tr("Sort","Сорт.","Orden"),this::playlistSortMenu);
        resetBtn=compactButton("↺ "+tr("Reset","Сброс","Vaciar"),this::confirmClearPlaylist);
        for(int i=0;i<4;i++){
            MaterialButton b=i==0?selAllBtn:i==1?delSelBtn:i==2?sortBtn:resetBtn;
            LinearLayout.LayoutParams blp=new LinearLayout.LayoutParams(0,dp(38),i==1?1.15f:0.95f);
            if(i>0)blp.leftMargin=dp(3);
            manageBar.addView(b,blp);
        }
        playlistSection.addView(manageBar,mbp);
        chrome.addView(playlistSection);

        filterLabel=text(getString(R.string.import_queue_title),11,palette.textHighlight);filterLabel.setTypeface(Typeface.MONOSPACE,Typeface.BOLD);filterLabel.setPadding(dp(4),dp(6),dp(4),dp(2));filterLabel.setOnClickListener(v->{if(collection.isEmpty())return;String[] optionsText={tr("All songs","Все треки","Todas las canciones"),tr("Missing / unavailable","Нет источника / ошибка","Faltantes / no disp."),tr("Choose source","Выбрать источник","Elegir fuente"),tr("Selected downloads","Выбраны к загрузке","Seleccionadas"),tr("On phone","На телефоне","En el teléfono")};ClassicUi.showSingleChoiceWindow(this,palette,tr("Show songs","Фильтр треков","Mostrar pistas"),optionsText,filter,i->{filter=i;filterTracks();render();});});chrome.addView(filterLabel,new LinearLayout.LayoutParams(-1,dp(34)));

        list=new ListView(this);list.setId(LIST_ID);list.setDivider(new android.graphics.drawable.ColorDrawable(palette.windowBg));list.setDividerHeight(dp(4));list.setClipToPadding(false);list.setPadding(0,0,0,dp(8));list.addHeaderView(chrome,null,false);adapter=new RowAdapter();list.setAdapter(adapter);
        list.setOnItemClickListener((p,v,position,id)->{int index=position-list.getHeaderViewsCount();if(index<0||index>=adapter.getCount())return;if(collection.isEmpty()){showCollection(collections.get(index).id);refresh(true,null);}else{ImportTrack t=visibleTracks.get(index);if(!t.ready()&&!t.candidates.equals("[]"))review(t,0);else if("failed".equals(t.state))showTrackFallbackDialog(t);else trackMenu(t);}});
        list.setOnItemLongClickListener((p,v,position,id)->{int index=position-list.getHeaderViewsCount();if(index<0||index>=adapter.getCount())return false;if(collection.isEmpty())collectionMenu(collections.get(index));else trackMenu(visibleTracks.get(index));return true;});
        root.addView(list,new LinearLayout.LayoutParams(-1,0,1));
        setContentView(root);WindowInsetsControllerCompat bars=WindowCompat.getInsetsController(getWindow(),root);bars.show(WindowInsetsCompat.Type.systemBars());bars.setAppearanceLightStatusBars(false);bars.setAppearanceLightNavigationBars(false);
    }
    private void pair(LinearLayout parent,MaterialButton a,MaterialButton b){LinearLayout row=new LinearLayout(this);row.setBaselineAligned(false);row.setGravity(Gravity.CENTER_VERTICAL);LinearLayout.LayoutParams left=new LinearLayout.LayoutParams(0,dp(44),1f);left.rightMargin=dp(3);row.addView(a,left);LinearLayout.LayoutParams right=new LinearLayout.LayoutParams(0,dp(44),1f);right.leftMargin=dp(3);row.addView(b,right);LinearLayout.LayoutParams rlp=new LinearLayout.LayoutParams(-1,dp(44));rlp.bottomMargin=dp(5);parent.addView(row,rlp);}
    private MaterialButton button(String label,Runnable click){return makeButton(label,false,click);}
    private MaterialButton accentButton(String label,Runnable click){return makeButton(label,true,click);}
    private MaterialButton compactButton(String label,Runnable click){MaterialButton b=makeButton(label,false,click);b.setTextSize(10);b.setPadding(dp(4),0,dp(4),0);b.setSingleLine(true);return b;}
    private MaterialButton ledChipButton(String label,Runnable click){MaterialButton b=makeButton(label,false,click);b.setTextSize(10);b.setMinHeight(dp(34));b.setPadding(dp(5),0,dp(5),0);b.setSingleLine(true);b.setEllipsize(TextUtils.TruncateAt.END);return b;}
    private void applyLedChip(MaterialButton chip,String label,boolean active){
        ClassicUi.stylizeButton(chip,palette,active);
        chip.setBackground(ClassicUi.ledChipBackground(this,palette,active));
        android.text.SpannableString span=new android.text.SpannableString((active?"● ":"○ ")+label);
        span.setSpan(new android.text.style.ForegroundColorSpan(active?palette.ledGreen:palette.textMuted),0,1,android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        chip.setText(span);
    }
    private void toggleFallbackQuick(){
        if(busy||jobRunning())return;
        boolean next=!store.setting("quality.fallback","true").equals("true");
        work("",()->{store.putSetting("quality.fallback",Boolean.toString(next));return 1;},n->refresh(false,null));
    }
    private void toggleWifiQuick(){
        if(busy||jobRunning())return;
        boolean next=!wifi.equals("true");
        work("",()->{store.putSetting("wifi",Boolean.toString(next));return 1;},n->refresh(false,null));
    }
    private MaterialButton makeButton(String label,boolean accent,Runnable click){MaterialButton b=new MaterialButton(this);b.setText(label);b.setTextSize(12);b.setGravity(Gravity.CENTER);b.setIncludeFontPadding(false);b.setMinHeight(0);b.setMinimumHeight(0);b.setMinimumWidth(0);b.setPadding(dp(6),dp(2),dp(6),dp(2));b.setMaxLines(2);ClassicUi.stylizeButton(b,palette,accent);b.setOnClickListener(v->click.run());return b;}
    private void render(){
        boolean home=collection.isEmpty();
        homeSection.setVisibility(home?View.VISIBLE:View.GONE);
        playlistSection.setVisibility(home?View.GONE:View.VISIBLE);
        title.setVisibility(home?View.GONE:View.VISIBLE);
        summary.setVisibility(home?View.GONE:View.VISIBLE);
        boolean folderReady=!tree.isEmpty()&&folderConfigured();folderLabel.setText(folderReady?getString(R.string.import_folder_ready,Uri.parse(tree).getLastPathSegment()):getString(R.string.import_folder_unset));folderLabel.setTextColor(folderReady?palette.ledGreen:0xffffaeb0);folderButton.setIconTint(ColorStateList.valueOf(folderReady?palette.ledGreen:0xffffaeb0));
        boolean connected=networkState.equals("connected"),connecting=networkState.equals("connecting");
        connectionLabel.setText((connected?getString(R.string.import_conn_connected):connecting?getString(R.string.import_conn_connecting):networkState.equals("error")?getString(R.string.import_conn_failed):getString(R.string.import_conn_disconnected))+(networkUser.isEmpty()?"":" · "+networkUser)+"\n"+(connected?getString(R.string.import_conn_sub_ready):networkMessage.isEmpty()?getString(R.string.import_conn_sub_wait):networkMessage));
        connectionLabel.setTextColor(connected?palette.ledGreen:networkState.equals("error")?0xffffaeb0:palette.textMuted);
        connectionButton.setText(getString(connected?R.string.import_btn_disconnect:connecting?R.string.import_btn_connecting:accountSaved?R.string.import_btn_connect:R.string.import_btn_signin));connectionButton.setEnabled(!busy&&!connecting);

        String shortQual=quality.equals("lossless")?"FLAC / Lossless":quality.equals("mp3")?"MP3 320":quality.equals("small")?tr("Compact","Компакт","Ligero"):tr("Any","Любой","Todo");
        boolean fallbackOn=store.setting("quality.fallback","true").equals("true");
        boolean wifiOn=wifi.equals("true");
        applyLedChip(qualFormatChip,shortQual+" ▾",true);
        applyLedChip(qualFallbackChip,fallbackOn?tr("Other fmt","Др. форматы","Otros fmt"):tr("Strict","Строго","Estricto"),fallbackOn);
        applyLedChip(qualWifiChip,wifiOn?tr("Wi-Fi","Только Wi-Fi","Solo Wi-Fi"):tr("Any net","Любая сеть","Cualquier"),wifiOn);

        if(home){
            jobsButton.setVisibility(View.GONE);
            if(!busy)status.setText(!folderConfigured()?tr("Pick one Music folder above to save downloads and find your songs automatically.","Выберите основную папку музыки выше — туда сохранятся загрузки и найдутся ваши треки.","Elige arriba tu carpeta de música para guardar descargas y detectar pistas."):getString(R.string.import_dl_notice));
            filterLabel.setText("▸ "+getString(R.string.import_section_playlists)+" · "+(collections.isEmpty()?tr("create one above","создайте выше","crea una arriba"):collections.size()>1?tr("tap open · hold menu · drag ≡","тап — открыть · удержание — меню · ≡ порядок","toca abrir · mantén menú · arrastra ≡"):tr("tap to open · hold for menu","тап — открыть · удержание — меню","toca abrir · mantén menú")));
            for(MaterialButton b:new MaterialButton[]{homeCreateBtn,homeSearchBtn,homeFolderBtn,homeFilesBtn,homeListBtn,homeAlbumBtn,linkButton})b.setEnabled(!busy);
            if(!busy)progress.setVisibility(View.INVISIBLE);
        }else if(detail!=null){
            title.setText(detail.title);jobsButton.setVisibility(albumJobs.isEmpty()?View.GONE:View.VISIBLE);jobsButton.setText(getString(R.string.import_btn_album_jobs)+" ("+albumJobs.size()+")");summary.setText(detail.total+" "+tr("songs","трек.","pistas")+" · "+detail.ready+" "+tr("on phone","готово","listas")+" · "+detail.queued+" "+tr("selected","в очереди","en cola")+(detail.failed>0?" · "+detail.failed+" "+tr("unavailable","не найдено","no disp."):""));
            if(!busy)status.setText(detail.message.isEmpty()?tr("Use ☑ checkboxes to manage, drag ≡ to reorder, download or save to player.","Выделяйте ☑, тяните ≡ для порядка, скачивайте или сохраняйте в плеер.","Usa ☑ para seleccionar, arrastra ≡ para reordenar, descarga o guarda."):detail.message);
            boolean running=jobRunning();
            if(detail.failed>0&&!running){
                searchButton.setText("★ "+tr("Soulseek","В Soulseek","A Soulseek")+" ("+detail.failed+")");
                ClassicUi.stylizeButton(searchButton,palette,true);
            }else{
                searchButton.setText(getString(running?R.string.import_btn_pause_import:connected?R.string.import_btn_search_missing:R.string.import_btn_connect_search));
                ClassicUi.stylizeButton(searchButton,palette,false);
            }
            downloadButton.setText(getString(R.string.import_btn_dl_selected)+(detail.queued>0?" ("+detail.queued+")":""));
            openButton.setText(getString(detail.published?R.string.import_btn_open_pl:R.string.import_btn_save_open_pl));
            searchButton.setEnabled(!busy);downloadButton.setEnabled(!busy&&!running&&detail.queued>0);addButton.setEnabled(!busy&&!running);localButton.setEnabled(!busy&&!running&&!tracks.isEmpty());openButton.setEnabled(!busy&&detail.ready>0);
            boolean allSel=!visibleTracks.isEmpty()&&selectedIds.size()>=visibleTracks.size();
            selAllBtn.setText((allSel?"☐ ":"☑ ")+tr(allSel?"None":"All",allSel?"Снять":"Все",allSel?"Ning.":"Todas"));
            delSelBtn.setText("🗑 ("+selectedIds.size()+")");
            selAllBtn.setEnabled(!busy&&!visibleTracks.isEmpty());
            delSelBtn.setEnabled(!busy&&!running&&!selectedIds.isEmpty());
            sortBtn.setEnabled(!busy&&!running&&tracks.size()>1);
            resetBtn.setEnabled(!busy&&!running&&!tracks.isEmpty());
            String fName=new String[]{tr("All songs","Все треки","Todas"),tr("Missing","Нет источника","Faltantes"),tr("Choose source","Выбрать источник","Elegir fuente"),tr("Queued","В очереди","En cola"),tr("On phone","На телефоне","En teléfono")}[filter];
            filterLabel.setText(fName+" · "+visibleTracks.size()+" / "+detail.total+" · "+getString(R.string.import_staging_hint));
            if(!busy){
                progress.setVisibility(running?View.VISIBLE:View.INVISIBLE);
                boolean determinate=running&&detail.steps>0;progress.setIndeterminate(!determinate);
                if(determinate){long fractional=0;if(detail.phase.equals("download"))for(ImportTrack t:tracks)if(t.state.equals("downloading")&&t.size>0){fractional=Math.min(1000,t.bytes*1000/t.size);break;}progress.setProgress((int)Math.min(1000,((Math.max(0,detail.step-1)*1000L)+fractional)/detail.steps));}
            }
        }
        adapter.notifyDataSetChanged();
    }
    private boolean jobRunning(){return detail!=null&&detail.status.equals("running");}
    private void snapshot(){
        tree=store.setting("library.tree","");folderSkipped=store.setting("library.skip","false").equals("true");quality=store.setting("quality","lossless");wifi=store.setting("wifi","true");accountSaved=ImportCredentials.exists(this);
        networkState=store.setting("network.state","disconnected");networkMessage=store.setting("network.message","");networkUser=store.setting("network.user","");
        if((networkState.equals("connected")||networkState.equals("connecting"))&&!ImportService.isRunning(this)){networkState="disconnected";networkMessage="Session ended. Tap Connect to search again.";store.connection(networkState,networkMessage,networkUser);}
    }
    private void refresh(boolean full,Runnable done){
        if(closing)return;String expected=collection;io.execute(()->{try{
            snapshot();

            List<ImportStore.AlbumJob> jobs=expected.isEmpty()?Collections.emptyList():store.albumJobs(expected);ImportStore.Collection loaded=expected.isEmpty()?null:store.collection(expected);
            if(loaded!=null&&loaded.status.equals("running")&&!ImportService.isRunning(this)){store.pause(expected);loaded=store.collection(expected);}
            List<ImportStore.Collection> saved=full||expected.isEmpty()?store.collections(false):null;
            if(saved!=null)for(int i=0;i<saved.size();i++)saved.set(i,store.collection(saved.get(i).id));
            List<ImportTrack> rows=full&&loaded!=null?store.tracks(expected):null;final ImportStore.Collection item=loaded;
            main.post(()->{if(closing||!expected.equals(collection))return;if(saved!=null)collections=saved;albumJobs=jobs;detail=item;if(rows!=null){tracks=rows;pruneSelection();}if(!expected.isEmpty()&&item==null){collection="";tracks=new ArrayList<>();selectedIds.clear();}refreshed=SystemClock.elapsedRealtime();filterTracks();render();checkPending();if(done!=null)done.run();});
        }catch(Exception e){main.post(()->error(e));}});
    }
    private void pruneSelection(){
        if(selectedIds.isEmpty())return;
        Set<String> present=new HashSet<>();for(ImportTrack t:tracks)present.add(t.id);
        selectedIds.retainAll(present);
    }
    private void requestUpdate(String track){
        if(closing)return;if(!updateCollection.equals(collection))resetUpdates();updateDirty=true;
        if(track!=null&&!track.isEmpty()&&!track.equals("connection")&&!updateAllRows){if(changedTracks.size()<64||changedTracks.contains(track))changedTracks.add(track);else{updateAllRows=true;changedTracks.clear();}}
        scheduleUpdates();
    }
    private void resetUpdates(){
        if(updateDispatch!=null)main.removeCallbacks(updateDispatch);updateGeneration++;updateCollection=collection;refreshQueued=false;updateDirty=updateAllRows=false;changedTracks.clear();
    }
    private void scheduleUpdates(){
        if(closing||!resumed||busy||refreshQueued||!updateDirty)return;if(!updateCollection.equals(collection)){resetUpdates();return;}
        refreshQueued=true;String expected=collection;long generation=updateGeneration;
        updateDispatch=()->{
            if(closing||generation!=updateGeneration)return;
            if(!resumed||busy){refreshQueued=false;return;}
            List<String> ids=new ArrayList<>(changedTracks);boolean all=updateAllRows;changedTracks.clear();updateDirty=updateAllRows=false;
            io.execute(()->{try{
                snapshot();List<ImportStore.AlbumJob> jobs=expected.isEmpty()?Collections.emptyList():store.albumJobs(expected);ImportStore.Collection item=expected.isEmpty()?null:store.collection(expected);
                List<ImportTrack> rows=new ArrayList<>();if(!expected.isEmpty())for(String id:ids){ImportTrack row=store.trackById(id);if(row!=null)rows.add(row);}
                List<ImportTrack> finished=item!=null&&(all||!item.status.equals("running"))?store.tracks(expected):null;
                List<ImportStore.Collection> home=null;if(expected.isEmpty()){home=store.collections(false);for(int i=0;i<home.size();i++)home.set(i,store.collection(home.get(i).id));}final List<ImportStore.Collection> saved=home;
                main.post(()->{
                    if(closing||generation!=updateGeneration||!expected.equals(collection))return;refreshQueued=false;
                    if(busy||!resumed){updateDirty=true;updateAllRows|=all||finished!=null;for(String id:ids)if(changedTracks.size()<64)changedTracks.add(id);else updateAllRows=true;scheduleUpdates();return;}
                    if(saved!=null)collections=saved;albumJobs=jobs;detail=item;if(finished!=null){tracks=finished;pruneSelection();}else for(ImportTrack row:rows){int index=row.ordinal;if(index>=0&&index<tracks.size()&&tracks.get(index).id.equals(row.id))tracks.set(index,row);}
                    filterTracks();refreshed=SystemClock.elapsedRealtime();render();checkPending();
                    scheduleUpdates();
                });
            }catch(Exception ignored){main.post(()->{if(closing||generation!=updateGeneration)return;refreshQueued=false;updateDirty=true;updateAllRows|=all;for(String id:ids)if(changedTracks.size()<64)changedTracks.add(id);else updateAllRows=true;});}});
        };
        main.postDelayed(updateDispatch,Math.max(0,700-(SystemClock.elapsedRealtime()-refreshed)));
    }
    private void checkPending(){if(networkState.equals("connected")&&pendingNativeAction!=null){Runnable action=pendingNativeAction;pendingNativeAction=null;pendingNetwork=-1;action.run();return;}if(pendingNetwork<0)return;if(networkState.equals("error")){pendingNetwork=-1;return;}if(networkState.equals("connected")){int action=pendingNetwork;pendingNetwork=-1;if(action>0)launch(action);}}
    private void filterTracks(){if(filter==0){visibleTracks=tracks;return;}List<ImportTrack> rows=new ArrayList<>();for(ImportTrack t:tracks)if(filter==1&&!t.ready()&&(t.state.equals("missing")||t.state.equals("failed"))||filter==2&&t.state.equals("review")||filter==3&&!t.ready()&&!t.path.isEmpty()||filter==4&&t.ready())rows.add(t);visibleTracks=rows;}
    private boolean folderConfigured(){
        if(tree.isEmpty())return folderSkipped;for(UriPermission grant:getContentResolver().getPersistedUriPermissions())if(grant.isReadPermission()&&grant.isWritePermission()&&grant.getUri().toString().equals(tree))return true;return false;
    }
    private void maybeSetup(){if(!folderConfigured()&&!setupShown){setupShown=true;folderPrompt();}}
    private void ensureFolder(String action,Runnable done){if(folderConfigured()){done.run();return;}folderAction=action;folderPrompt();}
    private void folderPrompt(){
        ClassicUi.showMessageWindow(this,palette,
            tr("Choose your main music folder","Выберите основную папку музыки","Elige tu carpeta principal de música"),
            tr("anAMP saves downloaded songs and album folders here, finds music already on your phone, and uses those files in playlists. Allow reading and saving files in one folder.\n\nDownloads only uses Android’s Music/anAMP folder instead.",
                "Сюда anAMP сохраняет скачанные треки и альбомы и здесь же ищет уже имеющуюся музыку.\n\n«Только загрузки» использует стандартную папку Music/anAMP.",
                "Aquí anAMP guarda canciones y álbumes descargados y busca música existente.\n\n«Solo descargas» usa la carpeta Music/anAMP."),
            null,
            tr("Choose folder","Выбрать папку","Elegir carpeta"),()->pick(FOLDER),
            tr("Downloads only","Только загрузки","Solo descargas"),()->work(tr("Using downloads only…","Настройка папки загрузок…","Configurando descargas…"),()->{store.putSetting("library.skip","true");store.putSetting("library.tree","");return 1;},n->{folderSkipped=true;tree="";render();afterFolder();}),
            tr("Later","Позже","Más tarde"),null);
    }
    private void afterFolder(){if(pendingFolderAction!=null){Runnable next=pendingFolderAction;pendingFolderAction=null;folderAction="";next.run();return;}String action=folderAction;folderAction="";if(action.equals("songs"))songDialog(false);else if(action.equals("playlist"))playlistImport();else if(action.equals("album"))albumImport();else if(action.equals("paste"))paste();else if(action.equals("pick"))pick(FILE);else if(action.equals("connect"))connectClicked();else if(action.equals("link")&&!pendingSource.isEmpty())loadLink(pendingSource);else if(action.equals("file")&&!pendingFile.isEmpty())loadFile(Uri.parse(pendingFile));else if(action.equals("search"))begin(1);else if(action.equals("albums"))begin(3);else if(action.equals("download"))begin(2);}
    private void showCollection(String id){collection=id;selectedIds.clear();resetUpdates();filter=0;detail=null;tracks=new ArrayList<>();visibleTracks=tracks;adapter.notifyDataSetChanged();list.setSelection(0);title.setText(tr("Loading catalog…","Загрузка списка…","Cargando catálogo…"));summary.setText("");status.setText(tr("Reading song list…","Чтение треклиста…","Leyendo canciones…"));for(MaterialButton b:new MaterialButton[]{searchButton,downloadButton,addButton,localButton,openButton})b.setEnabled(false);}
    private void back(){pendingNetwork=-1;pendingNativeAction=pendingFolderAction=null;pendingTrack=folderAction=selectedTrack=pendingSource=pendingFile="";if(collection.isEmpty())finish();else{showCollection("");refresh(true,null);}}
    private void connectClicked(){
        if(busy)return;if(networkState.equals("connected")){ImportService.disconnect(this);networkState="disconnected";networkMessage=tr("Disconnected. Connect again before searching.","Отключено. Войдите снова перед поиском.","Desconectado. Conecta de nuevo para buscar.");pendingNetwork=-1;render();main.postDelayed(()->refresh(false,null),600);return;}
        if(!folderConfigured()){ensureFolder("connect",this::connectClicked);return;}if(!accountSaved){account();return;}requestNetwork(0);
    }
    private void begin(int action){if(busy||collection.isEmpty()||detail==null)return;if(jobRunning()){toast(tr("Pause this import before starting another action.","Сначала поставьте текущую задачу на паузу.","Pausa la importación actual antes de iniciar otra."));return;}
        if(!folderConfigured()){ensureFolder(action==3?"albums":action==2?"download":"search",()->begin(action));return;}
        if(action==2)requestNotificationsIfNeeded();
        if(!networkState.equals("connected")){pendingNetwork=action;if(!accountSaved)account();else requestNetwork(action);return;}launch(action);
    }
    private void requestNotificationsIfNeeded(){
        if(Build.VERSION.SDK_INT>=33&&!askedNotificationsThisSession&&ContextCompat.checkSelfPermission(this,Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED){
            askedNotificationsThisSession=true;
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},NOTIFY);
        }
    }
    private void requestNetwork(int action){
        pendingNetwork=action;
        if(Build.VERSION.SDK_INT>=33&&ContextCompat.checkSelfPermission(this,Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED){askedNotificationsThisSession=true;requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},NOTIFY);return;}
        connectNow();
    }
    private void connectNow(){try{networkState="connecting";networkMessage=tr("Authenticating your Soulseek account…","Вход в аккаунт Soulseek…","Autenticando cuenta Soulseek…");render();ImportService.connect(this);main.postDelayed(()->refresh(false,null),500);}catch(Exception e){pendingNetwork=-1;networkState="error";networkMessage=e.getMessage();render();error(e);}}
    private void launch(int action){try{for(ImportStore.Collection item:collections)if(item.status.equals("running")&&!item.id.equals(collection)){toast(tr("Pause the other playlist's import first.","Сначала поставьте на паузу импорт другого плейлиста.","Pausa primero la importación de la otra lista."));return;}if(action==3)ImportService.startAlbumSearch(this,collection);else if(action==1&&!pendingTrack.isEmpty())ImportService.startSearch(this,collection,pendingTrack);else ImportService.start(this,collection,action==1);pendingTrack="";if(detail!=null){detail.status="running";detail.phase=action==2?"matching":"search";}status.setText(action==3?tr("Starting album folder searches…","Поиск папок альбомов…","Buscando carpetas de álbum…"):action==1?tr("Starting song searches…","Поиск треков…","Buscando canciones…"):tr("Starting downloads…","Запуск загрузки…","Iniciando descargas…"));render();main.postDelayed(()->refresh(false,null),500);}catch(Exception e){error(e);}}
    @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] results){super.onRequestPermissionsResult(request,permissions,results);if(request==NOTIFY&&pendingNetwork>=0)connectNow();}
    private void accountMenu(){
        String[] items=accountSaved?new String[]{tr("Connect / check authentication","Подключиться / проверить вход","Conectar / comprobar sesión"),tr("Edit account","Изменить логин / пароль","Editar cuenta"),getString(R.string.import_btn_disconnect)}:new String[]{getString(R.string.import_btn_signin)};
        winampMenu("Soulseek · "+networkState,items,i->{if(!accountSaved||i==1)account();else if(i==0)requestNetwork(0);else{ImportService.disconnect(this);refresh(false,null);}});
    }
    private void account(){
        if(jobRunning()){toast(tr("Pause the import before editing your account.","Поставьте задачу на паузу перед сменой аккаунта.","Pausa la importación antes de editar tu cuenta."));return;}
        LinearLayout fields=column();
        TextView msg=text(tr("Already registered? Enter your username and password. New here? Pick any free username and password to register automatically.","Уже есть аккаунт — введите данные. Нет аккаунта — придумайте свободный логин и пароль, он создастся автоматически.","¿Ya tienes cuenta? Introduce usuario y contraseña. ¿Nuevo? Elige un nombre libre para crear cuenta automáticamente."),12,palette.textPrimary);
        msg.setPadding(0,dp(4),0,dp(8));
        fields.addView(msg);
        EditText user=field(tr("Username","Имя пользователя","Usuario"),true),password=field(tr("Password","Пароль","Contraseña"),true);user.setText(networkUser);password.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);password.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);fields.addView(user);fields.addView(password);
        Button[] fBtns=new Button[3];
        AlertDialog[] ref={null};
        ref[0]=ClassicUi.windowDialogCustom(this,palette,
            tr("Soulseek · sign in or create account","Soulseek · вход или регистрация","Soulseek · entrar o crear cuenta"),
            winampLcdBox(fields),null,
            tr("Save & connect","Сохранить и войти","Guardar y conectar"),false,()->{
                String u=user.getText().toString().trim(),p=password.getText().toString();
                if(u.isEmpty()||u.length()>64){user.setError(tr("Enter your Soulseek username","Введите логин Soulseek","Introduce tu usuario de Soulseek"));return;}
                if(p.isEmpty()||p.length()>1024){password.setError(tr("Enter your password","Введите пароль","Introduce tu contraseña"));return;}
                if(fBtns[0]!=null)fBtns[0].setEnabled(false);
                ImportService.disconnect(this);
                work(tr("Saving encrypted account…","Сохранение аккаунта…","Guardando cuenta cifrada…"),()->{ImportCredentials.save(this,u,p);store.connection("disconnected",tr("Account saved. Connecting…","Аккаунт сохранён. Подключение…","Cuenta guardada. Conectando…"),u);return 1;},n->{password.setText("");if(ref[0]!=null)ref[0].dismiss();networkUser=u;accountSaved=true;networkState="disconnected";reconnectAccount(SystemClock.elapsedRealtime()+6000);});
            },
            getString(R.string.action_cancel),()->{pendingNetwork=-1;pendingNativeAction=null;},
            null,true,null,fBtns);
    }
    private void reconnectAccount(long deadline){if(closing)return;if(!ImportService.isRunning(this)){main.postDelayed(()->{if(!closing)requestNetwork(Math.max(0,pendingNetwork));},450);return;}if(SystemClock.elapsedRealtime()>deadline){pendingNetwork=-1;networkState="error";networkMessage=tr("Previous session is closing. Tap Connect to try again.","Предыдущая сессия закрывается. Нажмите «Войти» снова.","La sesión anterior se está cerrando. Pulsa Conectar.");render();return;}main.postDelayed(()->reconnectAccount(deadline),300);}
    private void fileOrSongMenu(){
        winampMenu(getString(R.string.import_btn_import_pl),new String[]{getString(R.string.import_btn_pl_file),getString(R.string.import_btn_add_songs),tr("Export from streaming account","Экспорт из стриминг-сервиса","Exportar de un servicio")},i->{if(i==0)ensureFolder("pick",()->pick(FILE));else if(i==1)ensureFolder("songs",()->songDialog(false));else exportServices();});
    }
    private void songDialog(boolean batch){
        if(busy)return;LinearLayout fields=column();EditText name=field(getString(R.string.pl_name_hint),true);if(collection.isEmpty()){name.setText(tr("My search playlist","Мой плейлист","Mi lista"));fields.addView(name);}
        EditText artist=field(tr("Artist","Исполнитель","Artista"),true),song=field(tr("Song title","Название трека","Título de la canción"),true),album=field(tr("Album (optional)","Альбом (необязат.)","Álbum (opcional)"),true),many=field(tr("One song per line: Artist — Song","По одному в строке: Исполнитель — Трек","Una por línea: Artista — Canción"),false);
        if(batch){many.setMinLines(4);many.setMaxLines(8);fields.addView(many);}else{fields.addView(artist);fields.addView(song);fields.addView(album);}
        AlertDialog[] ref={null};
        ref[0]=ClassicUi.windowDialogCustom(this,palette,
            batch?tr("Add multiple songs","Добавить список треков","Añadir varias canciones"):tr("Add a song","Добавить трек","Añadir canción"),
            winampLcdBox(fields),null,
            tr("Add to list","Добавить","Añadir"),false,()->{
                List<ImportTrack> additions;
                try{
                    if(batch)additions=ImportText.requests(many.getText().toString());
                    else{String title=song.getText().toString().trim();if(title.isEmpty()){song.setError(tr("Enter a song title","Укажите название трека","Introduce el título"));return;}ImportTrack t=new ImportTrack(title,artist.getText().toString().trim(),0);t.album=album.getText().toString().trim();additions=Collections.singletonList(t);}
                }catch(Exception e){many.setError(e.getMessage());return;}
                String expected=collection;String playlist=name.getText().toString().trim();if(ref[0]!=null)ref[0].dismiss();
                work(tr("Adding songs to your playlist…","Добавление треков…","Añadiendo canciones…"),()->{if(expected.isEmpty()){ImportCatalog.Plan plan=new ImportCatalog.Plan();plan.title=playlist.isEmpty()?tr("My search playlist","Мой плейлист","Mi lista"):playlist;plan.source="Manual search: "+UUID.randomUUID();plan.tracks.addAll(additions);return store.create(plan);}store.append(expected,additions);return expected;},this::catalogReady);
            },
            getString(R.string.action_cancel),null,
            batch?tr("One song","Один трек","Una canción"):tr("Multiple songs","Списком","Varias canciones"),true,()->songDialog(!batch),
            null);
    }
    private void streamUrlDialog(){
        if(busy||jobRunning())return;
        LinearLayout fields=column();
        EditText url=field("https://example.com/stream.mp3",true);url.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI);
        EditText label=field(tr("Track title (optional)","Название трека (необязат.)","Título (opcional)"),true);
        fields.addView(url);fields.addView(label);
        AlertDialog[] ref={null};
        ref[0]=ClassicUi.windowDialogCustom(this,palette,
            getString(R.string.open_stream_title),
            winampLcdBox(fields),null,
            getString(R.string.open_stream_add),false,()->{
                String raw=url.getText().toString().trim();
                if(!raw.matches("(?i)^https?://.+")){url.setError(getString(R.string.open_stream_error));return;}
                String tName=label.getText().toString().trim();if(tName.isEmpty())tName=Uri.parse(raw).getLastPathSegment();if(tName==null||tName.trim().isEmpty())tName=tr("Audio stream","Аудиопоток","Transmisión");
                String dest=collection;final String titleFinal=tName;if(ref[0]!=null)ref[0].dismiss();
                work(tr("Adding stream URL…","Добавление потока URL…","Añadiendo URL…"),()->{
                    ImportTrack t=new ImportTrack(titleFinal,tr("Stream","Поток","Stream"),0);t.uri=raw;t.state="local";t.qualityBadge="STREAM";
                    ImportCatalog.Plan plan=new ImportCatalog.Plan();plan.title=titleFinal;plan.source=raw;plan.tracks.add(t);
                    if(dest.isEmpty())return store.create(plan);
                    ImportPlaylist.merge(store,dest,plan);return dest;
                },id->{if(dest.isEmpty())catalogReady(id);else refresh(true,null);});
            },
            getString(R.string.action_cancel),null,
            null,true,null,null);
    }
    private void createPlaylist(){
        LinearLayout box=column();
        EditText name=field(getString(R.string.pl_name_hint),true);
        TextView hint=text(tr("Enter a title (artist, mood, genre). \"Build & download\" finds songs on your phone + YouTube and downloads missing ones.",
            "Введите название (артист, жанр, настроение). «Найти треки» ищет на телефоне и в каталоге YouTube.",
            "Escribe un título. «Buscar pistas» busca canciones en tu teléfono y en el catálogo de YouTube."),11,palette.textMuted);
        hint.setPadding(0,dp(4),0,dp(4));
        box.addView(name);
        box.addView(hint);
        AlertDialog[] ref={null};
        ref[0]=ClassicUi.windowDialogCustom(this,palette,
            tr("Create playlist","Создать плейлист","Crear playlist"),
            winampLcdBox(box),null,
            tr("Find songs","Найти треки","Buscar pistas"),false,()->{
                String value=name.getText().toString().trim();
                if(value.isEmpty()){name.setError(tr("Enter a playlist title or topic","Введите название или тему плейлиста","Introduce un nombre o tema"));return;}
                if(ref[0]!=null)ref[0].dismiss();
                buildAutoPlaylistFromTitle(value);
            },
            getString(R.string.action_cancel),null,
            tr("Empty playlist","Пустой плейлист","Playlist vacía"),true,()->{
                String value=name.getText().toString().trim();
                if(value.isEmpty())value=tr("My playlist","Мой плейлист","Mi playlist");
                final String selected=value;
                work(tr("Creating playlist…","Создание плейлиста…","Creando playlist…"),()->{
                    ImportCatalog.Plan plan=new ImportCatalog.Plan();
                    plan.title=selected;
                    plan.source="Manual playlist: "+UUID.randomUUID();
                    return store.create(plan);
                },id->{showCollection(id);refresh(true,null);});
            },null);
    }

    private void buildAutoPlaylistFromTitle(String titleQuery){
        work(tr("Searching phone & YouTube: ","Поиск в телефоне и YouTube: ","Buscando en teléfono y YouTube: ")+titleQuery,()->{
            ImportCatalog.Plan plan=YouTubeCatalog.buildAutoPlaylist(this,store,titleQuery,20);
            if(plan.tracks.isEmpty()){
                ImportCatalog.Plan empty=new ImportCatalog.Plan();
                empty.title=titleQuery;empty.source="Auto playlist: "+titleQuery;
                return new Object[]{store.create(empty),0,0};
            }
            String id=store.create(plan);
            int ready=0,missing=0;
            for(ImportTrack t:plan.tracks){if(t.ready())ready++;else missing++;}
            return new Object[]{id,ready,missing};
        },res->{
            String id=(String)res[0];int ready=(Integer)res[1],missing=(Integer)res[2];
            showCollection(id);
            refresh(true,()->{
                if(missing>0){
                    ClassicUi.showMessageWindow(this,palette,
                        titleQuery,
                        tr("Found "+ready+" on this phone and "+missing+" in the catalog. Search Soulseek for the missing files?",
                            "На телефоне найдено треков: "+ready+". В каталоге: "+missing+". Найти недостающие файлы в Soulseek?",
                            "Encontradas "+ready+" en tu teléfono y "+missing+" en el catálogo. ¿Buscar los archivos en Soulseek?"),
                        null,
                        "Soulseek",()->begin(1),
                        tr("Review list","Посмотреть список","Revisar lista"),null,null,null);
                }else if(ready>0){
                    toast(tr("All "+ready+" songs found on your phone!","Все "+ready+" треков уже найдены на телефоне!","Todas encontradas en tu teléfono"));
                }else{
                    toast(tr("No matches found yet — try Search YouTube or add songs manually.","Совпадений пока нет — попробуйте поиск YouTube или добавьте вручную.","Sin resultados por ahora."));
                }
            });
        });
    }

    private void youtubeSearchDialog(){
        if(busy||jobRunning())return;
        LinearLayout box=column();
        TextView msg=text(tr("Search songs across your Phone Library + YouTube, or find complete YouTube playlists & albums.",
            "Ищет треки по вашей библиотеке телефона и YouTube, либо находит готовые плейлисты и альбомы YouTube.",
            "Busca canciones en tu biblioteca y YouTube, o playlists y álbumes."),12,palette.textPrimary);
        msg.setPadding(0,dp(2),0,dp(8));
        box.addView(msg);
        EditText query=field(tr("Artist, song, mood or album…","Исполнитель, трек, тема или альбом…","Artista, canción o álbum…"),true);
        box.addView(query);
        AlertDialog[] ref={null};
        ref[0]=ClassicUi.windowDialogCustom(this,palette,
            getString(R.string.import_btn_yt_search),
            winampLcdBox(box),null,
            tr("🔍 Find tracks","🔍 Найти треки","🔍 Canciones"),false,()->{
                String q=query.getText().toString().trim();
                if(q.isEmpty()){query.setError(tr("Enter search query","Введите запрос","Escribe una búsqueda"));return;}
                if(ref[0]!=null)ref[0].dismiss();
                runTrackSearch(q);
            },
            getString(R.string.action_cancel),null,
            tr("💿 Find playlist/album","💿 Плейлист / Альбом","💿 Playlist/Álbum"),false,()->{
                String q=query.getText().toString().trim();
                if(q.isEmpty()){query.setError(tr("Enter search query","Введите запрос","Escribe una búsqueda"));return;}
                if(ref[0]!=null)ref[0].dismiss();
                runYoutubePlaylistSearch(q,q);
            },null);
    }

    private void runTrackSearch(String q){
        final String[] ytError={""};
        work(tr("Searching Phone & YouTube…","Поиск на телефоне и YouTube…","Buscando en teléfono y YouTube…"),()->{
            List<ImportTrack> merged=new ArrayList<>();
            List<ImportTrack> local=YouTubeCatalog.searchLocalLibrary(this,store,q,10);
            merged.addAll(local);
            try{
                List<ImportTrack> yt=YouTubeCatalog.searchTracks(q,15);
                merged.addAll(yt);
            }catch(Exception e){
                ytError[0]=e.getMessage()!=null?e.getMessage():e.getClass().getSimpleName();
            }
            return merged;
        },hits->{
            if(hits.isEmpty())showSearchEmptyFallbackDialog(q,ytError[0]);
            else chooseSearchedTracks(q,hits);
        });
    }

    private void showSearchEmptyFallbackDialog(String query,String ytError){
        String reason=(ytError==null||ytError.trim().isEmpty())
            ? tr("YouTube returned no matching tracks.","На YouTube совпадения не найдены.","YouTube no devolvió resultados.")
            : tr("YouTube error: ","Ошибка YouTube: ","Error de YouTube: ")+ytError;
        ClassicUi.showMessageWindow(this,palette,
            query,
            reason+"\n\n"+tr("Try alternative sources in one tap:","Попробуйте резервные источники в 1 клик:","Prueba fuentes alternativas en 1 toque:"),
            null,
            "☁ SoundCloud",()->runSoundCloudFallbackSearch(query),
            getString(R.string.action_close),null,
            "★ Soulseek",()->runSoulseekFallbackQuery(query));
    }

    private void runSoundCloudFallbackSearch(String q){
        work(tr("Searching SoundCloud…","Поиск на SoundCloud…","Buscando en SoundCloud…"),()->{
            List<SoundCloudCatalog.SearchHit> scHits=SoundCloudCatalog.searchTracks(q,12);
            List<ImportTrack> rows=new ArrayList<>();
            for(SoundCloudCatalog.SearchHit hit:scHits){
                ImportTrack row=hit.track;
                row.qualityBadge=hit.qualityBadge;
                rows.add(row);
            }
            return rows;
        },hits->{
            if(hits.isEmpty()){
                ClassicUi.showMessageWindow(this,palette,
                    q,
                    tr("No full tracks found on SoundCloud (30s Go+ previews skipped). Search Soulseek lossless/320k instead?","Полные треки на SoundCloud не найдены (превью 30 сек пропущены). Искать в Soulseek?","Sin pistas completas en SoundCloud. ¿Buscar en Soulseek?"),
                    null,
                    "★ Soulseek",()->runSoulseekFallbackQuery(q),
                    getString(R.string.action_close),null,
                    null,null);
            }else{
                chooseSearchedTracks(q,hits);
            }
        });
    }

    private void runSoulseekFallbackQuery(String query){
        ImportTrack t=new ImportTrack();
        int dash=query.indexOf(" - ");
        if(dash>0&&dash+3<query.length()){
            t.artist=query.substring(0,dash).trim();
            t.title=query.substring(dash+3).trim();
        }else{
            t.title=query.trim();
        }
        t.state="missing";
        String dest=collection;
        work(tr("Preparing Soulseek search…","Подготовка поиска Soulseek…","Preparando búsqueda Soulseek…"),()->{
            ImportCatalog.Plan plan=new ImportCatalog.Plan();
            plan.title=query;
            plan.source="Search: "+query;
            plan.tracks.add(t);
            if(dest.isEmpty())return store.create(plan);
            ImportPlaylist.merge(store,dest,plan);
            return dest;
        },id->{
            showCollection(id);
            refresh(true,()->{
                for(ImportTrack item:tracks){
                    if(item.title.equalsIgnoreCase(t.title)&&!item.ready()){pendingTrack=item.id;break;}
                }
                begin(1);
            });
        });
    }

    private void chooseSearchedTracks(String queryTitle,List<ImportTrack> hits){
        if(hits.isEmpty()){showSearchEmptyFallbackDialog(queryTitle,"");return;}
        boolean[] checked=new boolean[hits.size()];
        checked[0]=true;
        LinearLayout lcd=new LinearLayout(this);
        lcd.setOrientation(LinearLayout.VERTICAL);
        lcd.setBackground(ClassicUi.bevelPanel(this,palette,true));
        lcd.setPadding(dp(6),dp(6),dp(6),dp(6));
        for(int i=0;i<hits.size();i++){
            final int idx=i;
            ImportTrack t=hits.get(i);
            LinearLayout row=new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setBaselineAligned(false);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(ClassicUi.rowBox(this,palette,checked[idx]));
            row.setPadding(dp(8),dp(8),dp(8),dp(8));

            TextView box=text(checked[idx]?"✓":"",14,checked[idx]?palette.textHighlight:palette.textMuted);
            box.setTypeface(Typeface.MONOSPACE,Typeface.BOLD);
            box.setGravity(Gravity.CENTER);
            box.setBackground(ClassicUi.bevelPanel(this,palette,!checked[idx]));
            LinearLayout.LayoutParams bxp=new LinearLayout.LayoutParams(dp(28),dp(28));
            bxp.rightMargin=dp(8);
            row.addView(box,bxp);

            LinearLayout col=new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            TextView line1=text((t.artist.isEmpty()?"":t.artist+" — ")+t.title,13,palette.textPrimary);
            line1.setTypeface(Typeface.MONOSPACE,Typeface.BOLD);
            line1.setMaxLines(2);
            line1.setEllipsize(TextUtils.TruncateAt.END);
            col.addView(line1);

            LinearLayout meta=new LinearLayout(this);
            meta.setOrientation(LinearLayout.HORIZONTAL);
            meta.setBaselineAligned(false);
            meta.setGravity(Gravity.CENTER_VERTICAL);
            meta.setPadding(0,dp(3),0,0);
            String qb=QualityBadge.resolveForTrack(t);
            ClassicUi.PixelBadgeView pxBadge=ClassicUi.createPixelBadge(this,palette);
            pxBadge.setBadge(qb,t.ready()?palette.ledGreen:palette.textHighlight);
            LinearLayout.LayoutParams qbp=new LinearLayout.LayoutParams(-2,-2);
            qbp.rightMargin=dp(6);
            meta.addView(pxBadge,qbp);
            String dur=t.duration>0?ImportCandidates.duration(t.duration):"";
            String srcHint=t.ready()?tr("On phone","На телефоне","Local"):("soundcloud".equals(t.peer)?"SoundCloud":"YouTube");
            TextView sub=text(srcHint+(dur.isEmpty()?"":" · "+dur),11,palette.textMuted);
            meta.addView(sub,new LinearLayout.LayoutParams(0,-2,1f));
            col.addView(meta);
            row.addView(col,new LinearLayout.LayoutParams(0,-2,1f));
            if (OnlineMusic.supports(t.sourceId)) {
                MaterialButton play = button("▶", () -> OnlineMusic.openImported(this, t));
                play.setContentDescription(getString(R.string.anamp_provider_play));
                row.addView(play, new LinearLayout.LayoutParams(dp(48), dp(48)));
            }

            row.setOnClickListener(v->{
                checked[idx]=!checked[idx];
                row.setBackground(ClassicUi.rowBox(this,palette,checked[idx]));
                box.setText(checked[idx]?"✓":"");
                box.setTextColor(checked[idx]?palette.textHighlight:palette.textMuted);
                box.setBackground(ClassicUi.bevelPanel(this,palette,!checked[idx]));
            });
            LinearLayout.LayoutParams rlp=new LinearLayout.LayoutParams(-1,-2);
            if(i>0)rlp.topMargin=dp(4);
            lcd.addView(row,rlp);
        }
        ScrollView scroll=new ScrollView(this);
        scroll.addView(lcd);
        ClassicUi.windowDialogCustom(this,palette,
            queryTitle+" ("+hits.size()+")",
            scroll,null,
            tr("Add selected","Добавить выбранное","Añadir selección"),true,()->addPickedTracksAndRun(queryTitle,hits,checked,false),
            getString(R.string.action_cancel),null,
            tr("★ Soulseek","★ Soulseek","★ Soulseek"),true,()->addPickedTracksAndRun(queryTitle,hits,checked,true),
            null);
    }

    private void addPickedTracksAndRun(String titleFallback,List<ImportTrack> hits,boolean[] checked,boolean soulseekSearch){
        List<ImportTrack> picked=new ArrayList<>();
        for(int i=0;i<hits.size();i++)if(checked[i]){
            ImportTrack item=hits.get(i);
            picked.add(item);
        }
        if(picked.isEmpty()){toast(tr("Select at least one track.","Отметьте хотя бы один трек.","Elige al menos una pista."));return;}
        String dest=collection;
        work(tr("Adding selected tracks…","Добавление треков…","Añadiendo pistas…"),()->{
            ImportCatalog.Plan plan=new ImportCatalog.Plan();
            plan.title=titleFallback.isEmpty()?tr("YouTube Search","Поиск YouTube","Búsqueda"):titleFallback;
            plan.source="Search: "+titleFallback;
            plan.tracks.addAll(picked);
            if(dest.isEmpty())return store.create(plan);
            ImportPlaylist.merge(store,dest,plan);
            return dest;
        },id->{
            showCollection(id);
            refresh(true,()->{
                boolean hasPending=false;
                for(ImportTrack pt:picked)if(!pt.ready()){hasPending=true;break;}
                if(soulseekSearch&&hasPending)begin(1);
            });
        });
    }

    private void runYoutubePlaylistSearch(String q,String emptyFallbackLabel){
        work(tr("Searching YouTube albums & playlists…","Поиск плейлистов и альбомов YouTube…","Buscando playlists/álbumes en YouTube…"),
            ()->YouTubeCatalog.searchPlaylists(q,15),
            listHits->{
                if(listHits.isEmpty()){toast(tr("No YouTube playlists found for \"","Плейлисты YouTube не найдены: «","No encontrado: ")+emptyFallbackLabel);return;}
                String[] labels=new String[listHits.size()];
                for(int i=0;i<listHits.size();i++)labels[i]=listHits.get(i).label();
                winampMenu(tr("YouTube playlists & albums","Плейлисты и альбомы YouTube","Playlists y álbumes de YouTube"),labels,i->loadLink(listHits.get(i).url()));
            });
    }

    private void linkOrStreamDialog(){
        if(busy||jobRunning())return;
        LinearLayout box=column();
        TextView msg=text(getString(R.string.import_paste_msg),12,palette.textPrimary);
        msg.setPadding(0,dp(2),0,dp(8));
        box.addView(msg);
        EditText field=field(getString(R.string.import_paste_hint),false);
        field.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        field.setMaxLines(4);
        box.addView(field);
        ClassicUi.windowDialog(this,palette,
            getString(R.string.import_paste_title),
            winampLcdBox(box),null,
            tr("Import","Загрузить","Importar"),()->{
                String src=field.getText().toString().trim();
                if(src.isEmpty())return;
                String lower=src.toLowerCase(Locale.ROOT);
                if(lower.matches("^https?://.+")&&!ImportCatalog.isCatalogUrl(src)){
                    String dest=collection;
                    work(tr("Adding stream URL…","Добавление потока URL…","Añadiendo URL…"),()->{
                        String tName=Uri.parse(src).getLastPathSegment();
                        if(tName==null||tName.trim().isEmpty())tName=tr("Audio stream","Аудиопоток","Stream");
                        ImportTrack t=new ImportTrack(tName,tr("Stream","Поток","Stream"),0);
                        t.uri=src;t.state="local";t.qualityBadge="STREAM";
                        ImportCatalog.Plan plan=new ImportCatalog.Plan();
                        plan.title=tName;plan.source=src;plan.tracks.add(t);
                        if(dest.isEmpty())return store.create(plan);
                        ImportPlaylist.merge(store,dest,plan);return dest;
                    },id->{if(dest.isEmpty())catalogReady(id);else refresh(true,null);});
                }else{
                    loadLink(src);
                }
            },
            getString(R.string.action_cancel),null,null,null);
    }

    private void albumEntryMenu(){
        if(busy||jobRunning())return;
        LinearLayout fields=column();
        EditText artist=field(tr("Artist (optional)","Исполнитель (необязат.)","Artista (opcional)"),true);
        EditText album=field(tr("Album title","Название альбома","Título del álbum"),true);
        fields.addView(artist);fields.addView(album);
        AlertDialog[] ref={null};
        ref[0]=ClassicUi.windowDialogCustom(this,palette,
            getString(R.string.import_btn_dl_album),
            winampLcdBox(fields),null,
            tr("🔍 YouTube","🔍 На YouTube","🔍 YouTube"),false,()->{
                String alb=album.getText().toString().trim(),art=artist.getText().toString().trim();
                if(alb.isEmpty()){album.setError(tr("Enter an album title","Введите название альбома","Introduce el álbum"));return;}
                if(ref[0]!=null)ref[0].dismiss();
                String q=(art.isEmpty()?"":art+" ")+alb+" full album";
                runYoutubePlaylistSearch(q,alb);
            },
            tr("★ Soulseek","★ Soulseek","★ Soulseek"),()->{
                String alb=album.getText().toString().trim(),art=artist.getText().toString().trim();
                if(alb.isEmpty()){toast(tr("Enter an album title","Введите название альбома","Introduce el álbum"));return;}
                SoulseekAlbums.Hint hint=new SoulseekAlbums.Hint();
                hint.artist=art;hint.album=alb;hint.query=SoulseekAlbums.query(art,alb);
                searchAlbumReleases(null,hint,false);
            },
            tr("💿 Catalog","💿 Каталог","💿 Catálogo"),false,()->{
                String alb=album.getText().toString().trim(),art=artist.getText().toString().trim();
                if(alb.isEmpty()){album.setError(tr("Enter an album title","Введите название альбома","Introduce el álbum"));return;}
                if(ref[0]!=null)ref[0].dismiss();
                work(tr("Finding album editions…","Поиск изданий альбома…","Buscando ediciones…"),()->ImportAlbums.search(art,alb),this::chooseAlbum);
            },null);
    }

    private String savePlan(String destination,ImportCatalog.Plan plan)throws Exception{if(destination.isEmpty())return store.create(plan);ImportPlaylist.merge(store,destination,plan);return destination;}
    private void addToPlaylist(){
        if(jobRunning()){toast(tr("Pause this import before adding more music.","Сначала поставьте задачу на паузу.","Pausa antes de añadir más música."));return;}
        winampMenu(tr("Add to ","Добавить в ","Añadir a ")+detail.title,new String[]{
            getString(R.string.import_btn_yt_search),
            getString(R.string.import_local_folder),
            getString(R.string.import_local_files),
            getString(R.string.import_btn_paste_link),
            getString(R.string.import_local_url),
            tr("Add / search individual songs","Добавить трек вручную","Añadir canción manualmente"),
            getString(R.string.import_btn_pl_file),
            getString(R.string.import_btn_dl_album)
        },i->{
            if(i==0)youtubeSearchDialog();
            else if(i==1)pick(PLAYLIST_FOLDER);
            else if(i==2)pick(LOCAL_FILES);
            else if(i==3)linkOrStreamDialog();
            else if(i==4)streamUrlDialog();
            else if(i==5)songDialog(false);
            else if(i==6)pick(FILE);
            else albumEntryMenu();
        });
    }
    private void addFolderToPlaylist(Uri root){
        String destination=collection;
        work(tr("Reading folder tracks…","Сканирование папки с музыкой…","Leyendo carpeta…"),()->{
            List<ImportTrack> found=LocalMusicIndex.collectFolderTracks(this,store,root,msg->main.post(()->{if(!closing)status.setText(msg);}));
            if(found.isEmpty())throw new IOException(tr("No audio files found in this folder.","В выбранной папке нет аудиофайлов.","No se encontraron audios en esta carpeta."));
            ImportCatalog.Plan plan=new ImportCatalog.Plan();
            String seg=root.getLastPathSegment();if(seg!=null&&seg.contains(":"))seg=seg.substring(seg.lastIndexOf(':')+1);if(seg!=null&&seg.contains("/"))seg=seg.substring(seg.lastIndexOf('/')+1);
            plan.title=(seg==null||seg.trim().isEmpty())?tr("Folder playlist","Папка музыки","Carpeta"):seg.trim();
            plan.source="Folder: "+root;plan.tracks.addAll(found);
            if(destination.isEmpty())return new Object[]{store.create(plan),found.size()};
            return new Object[]{destination,ImportPlaylist.merge(store,destination,plan)};
        },res->{
            String id=(String)res[0];int added=(Integer)res[1];
            toast(tr("Added "+added+" songs from folder","Добавлено треков из папки: "+added,"Añadidas "+added+" pistas de la carpeta"));
            if(destination.isEmpty())catalogReady(id);else refresh(true,null);
        });
    }
    private void addLocalFiles(Intent data){
        String destination=collection;
        List<Uri> uris=new ArrayList<>();if(data.getClipData()!=null)for(int i=0;i<data.getClipData().getItemCount()&&i<10000;i++)uris.add(data.getClipData().getItemAt(i).getUri());else if(data.getData()!=null)uris.add(data.getData());
        if(uris.isEmpty())return;
        for(Uri uri:uris)try{getContentResolver().takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION);}catch(SecurityException ignored){}
        work(tr("Adding local music…","Добавление локальных файлов…","Añadiendo música local…"),()->{
            ImportCatalog.Plan plan=new ImportCatalog.Plan();
            for(Uri uri:uris){ImportTrack t=LocalMusicIndex.metadata(this,uri,name(uri));t.state="local";plan.tracks.add(t);store.cache(t,"manual",0,0,"manual");}
            if(destination.isEmpty()){
                String firstArtist=plan.tracks.isEmpty()?"":plan.tracks.get(0).artist;
                plan.title=firstArtist.isEmpty()?tr("Local selection","Локальный выбор","Selección local"):firstArtist+" · "+plan.tracks.size();
                plan.source="Local files: "+UUID.randomUUID();
                return new Object[]{store.create(plan),plan.tracks.size()};
            }
            return new Object[]{destination,ImportPlaylist.merge(store,destination,plan)};
        },res->{
            String id=(String)res[0];int added=(Integer)res[1];
            toast(tr(added+" songs added to this playlist","Добавлено треков: "+added,"Añadidas "+added+" pistas"));
            if(destination.isEmpty())catalogReady(id);else refresh(true,null);
        });
    }
    private void toggleSelect(String trackId){
        if(selectedIds.contains(trackId))selectedIds.remove(trackId);
        else selectedIds.add(trackId);
        render();
    }
    private void toggleSelectAll(){
        if(visibleTracks.isEmpty())return;
        if(selectedIds.size()>=visibleTracks.size()){
            selectedIds.clear();
        }else{
            for(ImportTrack t:visibleTracks)selectedIds.add(t.id);
        }
        render();
    }
    private void deleteSelected(){
        if(busy||collection.isEmpty()||selectedIds.isEmpty())return;
        if(jobRunning()){toast(tr("Pause this import before deleting songs.","Поставьте задачу на паузу перед удалением.","Pausa la importación antes de borrar."));return;}
        Set<String> targets=new LinkedHashSet<>(selectedIds);
        ClassicUi.showMessageWindow(this,palette,
            tr("Remove selected tracks ("+targets.size()+")?","Удалить выбранные треки ("+targets.size()+")?","¿Eliminar pistas seleccionadas ("+targets.size()+")?"),
            tr("Downloaded files on your phone will not be deleted.","Скачанные файлы на телефоне не будут удалены.","Los archivos en tu teléfono no se borrarán."),
            null,
            getString(R.string.action_delete),()->work(tr("Removing selected tracks…","Удаление выбранных треков…","Eliminando pistas…"),()->{
                store.removeTracks(collection,targets);return targets.size();
            },n->{selectedIds.clear();toast(tr("Removed "+n+" tracks","Удалено треков: "+n,"Eliminadas "+n+" pistas"));refresh(true,null);}),
            getString(R.string.action_cancel),null,null,null);
    }
    private void confirmClearPlaylist(){
        if(busy||collection.isEmpty()||tracks.isEmpty())return;
        if(jobRunning()){toast(tr("Pause this import before resetting it.","Поставьте задачу на паузу перед сбросом.","Pausa antes de vaciar."));return;}
        ClassicUi.showMessageWindow(this,palette,
            tr("Reset playlist?","Сбросить весь плейлист?","¿Vaciar lista?"),
            tr("Clears all "+tracks.size()+" songs from \""+(detail==null?"":detail.title)+"\" so you can rebuild from scratch. Audio files on your phone stay safe.","Удалит все треки ("+tracks.size()+") из этого черновика, чтобы собрать список заново. Аудиофайлы на телефоне останутся.","Quitará todas las pistas para empezar de cero. Tus archivos locales siguen seguros."),
            null,
            tr("Reset all","Сбросить всё","Vaciar todo"),()->work(tr("Resetting playlist…","Сброс плейлиста…","Vaciando lista…"),()->{
                store.clearTracks(collection);return 1;
            },n->{selectedIds.clear();refresh(true,null);}),
            getString(R.string.action_cancel),null,null,null);
    }
    private void playlistSortMenu(){
        if(busy||collection.isEmpty()||tracks.isEmpty()||jobRunning())return;
        String[] items={
            tr("Sort A–Z by title","По названию (А–Я)","Ordenar por título (A–Z)"),
            tr("Sort A–Z by artist","По исполнителю (А–Я)","Ordenar por artista (A–Z)"),
            tr("Shuffle order","Перемешать треки","Mezclar pistas"),
            tr("Reverse order","Развернуть порядок","Invertir orden"),
            tr("Invert selection","Инвертировать выделение","Invertir selección")
        };
        winampMenu(getString(R.string.pl_misc_title),items,i->{
            if(i==4){
                Set<String> next=new LinkedHashSet<>();
                for(ImportTrack t:visibleTracks)if(!selectedIds.contains(t.id))next.add(t.id);
                selectedIds.clear();selectedIds.addAll(next);render();return;
            }
            List<ImportTrack> copy=new ArrayList<>(tracks);
            if(i==0)copy.sort(Comparator.comparing(t->t.title.toLowerCase(Locale.ROOT)));
            else if(i==1)copy.sort(Comparator.comparing(t->(t.artist+" "+t.title).toLowerCase(Locale.ROOT)));
            else if(i==2)Collections.shuffle(copy);
            else if(i==3)Collections.reverse(copy);
            List<String> ids=new ArrayList<>(copy.size());for(ImportTrack t:copy)ids.add(t.id);
            work(tr("Reordering…","Сортировка…","Reordenando…"),()->{store.reorderAll(collection,ids);return 1;},n->refresh(true,null));
        });
    }
    private void nativeLookup(JSONObject request,String label,java.util.function.Consumer<JSONObject> done){
        if(busy||closing)return;if(jobRunning()){toast("Pause this import before finding album releases.");return;}
        if(!networkState.equals("connected")){pendingNativeAction=()->nativeLookup(request,label,done);if(!accountSaved)account();else requestNetwork(0);return;}
        busy=true;status.setText(label);progress.setIndeterminate(true);progress.setVisibility(View.VISIBLE);render();
        try{ImportService.lookup(this,request,new ResultReceiver(main){@Override protected void onReceiveResult(int code,Bundle data){if(closing)return;if(code!=0){busy=false;progress.setVisibility(View.INVISIBLE);error(new IOException(data.getString("error","Album lookup failed")));render();scheduleUpdates();return;}String name=data.getString("file","");io.execute(()->{try{if(!name.matches("[a-f0-9-]{36}\\.json"))throw new IOException("Album result file is invalid");File root=new File(getCacheDir(),"album-lookups"),file=new File(root,name);if(!root.getCanonicalFile().equals(file.getCanonicalFile().getParentFile())||file.length()>4*1024*1024)throw new IOException("Album result is invalid");JSONObject result;try(InputStream in=new FileInputStream(file)){result=new JSONObject(ImportCatalog.read(in));}finally{file.delete();}main.post(()->{if(closing)return;busy=false;progress.setVisibility(View.INVISIBLE);done.accept(result);render();scheduleUpdates();});}catch(Exception error){main.post(()->{if(closing)return;busy=false;progress.setVisibility(View.INVISIBLE);error(error);render();scheduleUpdates();});}});}});}catch(Exception e){busy=false;error(e);render();}
    }
    private void songAlbum(ImportTrack track){
        if(busy||jobRunning()){toast("Pause the search to choose a complete album.");return;}
        try{JSONArray files=new JSONArray();if(!track.peer.isEmpty()&&!track.path.isEmpty())files.put(new JSONObject().put("user",track.peer).put("path",track.path).put("size",track.size));JSONArray cached=new JSONArray(track.candidates);for(int i=0;i<cached.length();i++)files.put(cached.get(i));
            List<SoulseekAlbums.Hint> hints=SoulseekAlbums.hints(track,files);if(!hints.isEmpty()){chooseAlbumHint(track,hints);return;}nativeLookup(new JSONObject().put("op","search").put("query",TrackMatcher.trackQuery(track)),"Finding this song’s Soulseek album folders…",result->{try{chooseAlbumHint(track,SoulseekAlbums.hints(track,result.getJSONArray("files")));}catch(Exception e){error(e);}});
        }catch(Exception e){error(e);}
    }
    private void chooseAlbumHint(ImportTrack track,List<SoulseekAlbums.Hint> hints){
        if(hints.isEmpty()){ClassicUi.showMessageWindow(this,palette,"No album folder returned","The song search returned no usable album directories. Enter the album name, or retry the song search for more peers.",null,"Enter album",this::albumByName,"Close",null,null,null);return;}
        LinkedHashMap<String,SoulseekAlbums.Hint> unique=new LinkedHashMap<>();for(SoulseekAlbums.Hint hint:hints)unique.putIfAbsent(TrackMatcher.normalize(hint.album)+"\n"+hint.warning,hint);List<SoulseekAlbums.Hint> editions=new ArrayList<>(unique.values());String[] labels=new String[editions.size()];for(int i=0;i<labels.length;i++){SoulseekAlbums.Hint hint=editions.get(i);labels[i]=(hint.album.isEmpty()?"Confirm folder album name":hint.album)+"\n"+hint.root+(hint.warning.isEmpty()?"":"\n"+hint.warning);}
        winampMenu("Album folders for "+track.title,labels,i->{SoulseekAlbums.Hint hint=editions.get(i);if(hint.album.isEmpty())editAlbumHint(track,hint);else searchAlbumReleases(track,hint,false);});
    }
    private void albumByName(){editAlbumHint(null,new SoulseekAlbums.Hint());}
    private void editAlbumHint(ImportTrack track,SoulseekAlbums.Hint hint){LinearLayout fields=column();EditText artist=field("Artist",true),album=field("Album",true);artist.setText(hint.artist);album.setText(hint.album);fields.addView(artist);fields.addView(album);AlertDialog[] ref={null};ref[0]=ClassicUi.windowDialogCustom(this,palette,"Find complete Soulseek releases",winampLcdBox(fields),null,"Find releases",false,()->{if(album.getText().toString().trim().isEmpty()){album.setError("Enter an album name");return;}hint.artist=artist.getText().toString().trim();hint.album=album.getText().toString().trim();hint.query=SoulseekAlbums.query(hint.artist,hint.album);if(ref[0]!=null)ref[0].dismiss();searchAlbumReleases(track,hint,false);},"Cancel",null,null,true,null,null);}
    private void searchAlbumReleases(ImportTrack track,SoulseekAlbums.Hint hint,boolean deep){
        try{nativeLookup(new JSONObject().put("op","search").put("query",SoulseekAlbums.query(hint.artist,hint.album)).put("deep",deep),"Finding whole releases · "+hint.album,result->{try{JSONArray files=result.getJSONArray("files");if(hint.seed!=null)files.put(hint.seed);List<JSONObject> groups=SoulseekAlbums.groups(hint,files);if(groups.isEmpty()){ClassicUi.showMessageWindow(this,palette,"No release folders returned","Try another spelling or a longer search. Existing song choices stay selected.",null,"Search longer",()->searchAlbumReleases(track,hint,true),"Close",null,"Edit album",()->editAlbumHint(track,hint));return;}ListView lv=new ListView(this);lv.setBackground(ClassicUi.bevelPanel(this,palette,true));lv.setDividerHeight(0);lv.setAdapter(new ReleaseAdapter(this,groups,null,true));AlertDialog d=ClassicUi.windowDialog(this,palette,hint.album+" · release sources",lv,null,null,null,"Close",null,"Search longer",()->searchAlbumReleases(track,hint,true));lv.setOnItemClickListener((p,v,i,id)->{d.dismiss();verifyAlbumFolder(track,groups.get(i));});}catch(Exception e){error(e);}});}catch(Exception e){error(e);}
    }
    private void verifyAlbumFolder(ImportTrack track,JSONObject group){
        try{String root=group.getString("folder"),wire=root;JSONArray sample=group.getJSONArray("files");if(sample.length()>0){String path=sample.getJSONObject(0).getString("path");if(path.replace('\\','/').startsWith(root+"/"))wire=path.substring(0,root.length());}nativeLookup(new JSONObject().put("op","folder").put("user",group.getString("user")).put("folder",wire),"Reading complete peer folder · "+group.optString("album"),reply->{try{if(!reply.optBoolean("complete")||!reply.optString("user").equals(group.optString("user"))||!reply.optString("folder").replace('\\','/').equals(root.replace('\\','/')))throw new IOException("The peer did not return a verified complete folder. Choose another source.");JSONArray all=reply.getJSONArray("files"),files=new JSONArray();long size=0;for(int i=0;i<all.length();i++){JSONObject file=all.getJSONObject(i);if(ImportCandidates.extension(file.optString("path")).equalsIgnoreCase(group.optString("format"))){files.put(file);size+=file.optLong("size");}}if(files.length()==0)throw new IOException("This folder no longer has the selected format");confirmAlbumDownload(track,group,files,size,all.length()-files.length());}catch(Exception e){error(e);}});}catch(Exception e){error(e);}
    }
    private void confirmAlbumDownload(ImportTrack track,JSONObject group,JSONArray files,long size,int excluded){
        StringBuilder names=new StringBuilder();for(int i=0;i<files.length();i++){String path=files.optJSONObject(i).optString("path").replace('\\','/');names.append(path.substring(group.optString("folder").length()+1)).append('\n');}
        ClassicUi.showMessageWindow(this,palette,"Download "+group.optString("album")+"?",
            files.length()+" verified "+group.optString("format")+" files · "+ImportCandidates.bytes(size)+"\n"+group.optString("user")+"\n"+group.optString("folder")+"\n\n"+names+(excluded>0?"\n"+excluded+" files in other formats excluded.":"")+"\nThe whole chosen release is downloaded directly into your Music folder.",
            null,"Download album",()->{if(!folderConfigured()){pendingFolderAction=()->startVerifiedAlbum(track,group,files);folderAction="";folderPrompt();return;}startVerifiedAlbum(track,group,files);},"Cancel",null,null,null);
    }
    private void startVerifiedAlbum(ImportTrack track,JSONObject group,JSONArray files){String destination=collection;work("Preparing this complete release…",()->{String parent=destination;if(parent.isEmpty()){ImportCatalog.Plan plan=new ImportCatalog.Plan();plan.title=group.optString("artist")+" — "+group.optString("album");plan.source="Soulseek album: "+UUID.randomUUID();parent=store.create(plan);}return store.createAlbumJob(parent,track==null?"":track.id,group.optString("artist"),group.optString("album"),group.optString("user"),group.optString("folder"),files);},job->{ImportStore.AlbumJob saved=store.albumJob(job);if(saved==null)return;showCollection(saved.parent);ImportService.startAlbumDownload(this,job);refresh(true,null);});
    }
    private void showAlbumJobs(){if(albumJobs.isEmpty()){toast("No album downloads yet. Hold a song to find its complete album.");return;}String[] labels=new String[albumJobs.size()];for(int i=0;i<labels.length;i++){ImportStore.AlbumJob job=albumJobs.get(i);labels[i]=job.artist+" — "+job.album+"\n"+job.ready+" / "+job.total+" saved · "+job.variant+" · "+job.status;}winampMenu("Complete album downloads",labels,i->showAlbumJob(albumJobs.get(i)));}
    private void showAlbumJob(ImportStore.AlbumJob job){
        String posText=job.status.equals("running")?"Pause":(job.ready<job.total?"Resume":null);
        Runnable onPos=job.status.equals("running")?()->ImportService.pause(this):(job.ready<job.total?()->{if(!networkState.equals("connected")){pendingNativeAction=()->ImportService.startAlbumDownload(this,job.id);requestNetwork(0);}else ImportService.startAlbumDownload(this,job.id);}:null);
        String neuText=job.ready>0?"Add saved songs to playlist":null;
        Runnable onNeu=job.ready>0?()->work("Adding downloaded album music…",()->ImportPlaylist.merge(store,job.parent,ImportPlaylist.albumDownloaded(store,job.id,false)),n->{toast(n+" saved songs added to your playlist");refresh(true,null);}):null;
        ClassicUi.showMessageWindow(this,palette,job.album,job.ready+" / "+job.total+" saved · "+job.variant+"\n"+job.peer+"\n"+job.folder+"\n\n"+job.message,null,posText,onPos,"Close",null,neuText,onNeu);
    }
    private void paste(){paste(getString(R.string.import_paste_hint));}
    private void paste(String hint){LinearLayout box=column();TextView msg=text(getString(R.string.import_paste_msg),12,palette.textPrimary);msg.setPadding(0,dp(2),0,dp(8));box.addView(msg);EditText field=field(hint,false);field.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI);box.addView(field);ClassicUi.windowDialog(this,palette,getString(R.string.import_paste_title),winampLcdBox(box),null,tr("Import","Загрузить","Importar"),()->{String source=field.getText().toString().trim();if(!source.isEmpty())loadLink(source);},getString(R.string.action_cancel),null,null,null);}
    private void playlistImport(){winampMenu(tr("Add a playlist","Добавить плейлист","Añadir una lista"),new String[]{getString(R.string.import_btn_paste_link),getString(R.string.import_btn_pl_file),tr("Add songs by name","Ввести треки вручную","Añadir canciones"),tr("Export from a streaming account","Экспорт из стриминг-сервиса","Exportar de un servicio")},i->{if(i==0)paste();else if(i==1)ensureFolder("pick",()->pick(FILE));else if(i==2)ensureFolder("songs",()->songDialog(false));else exportServices();});}
    private void albumImport(){winampMenu(tr("Add one complete album","Добавить альбом","Añadir un álbum completo"),new String[]{getString(R.string.import_btn_paste_link),tr("Find by artist and album name","Найти по исполнителю и названию","Buscar por artista y álbum")},i->{if(i==0)paste();else albumSearch();});}
    private void albumSearch(){LinearLayout fields=column();EditText artist=field(tr("Artist (optional)","Исполнитель (необязат.)","Artista (opcional)"),true),album=field(tr("Album title","Название альбома","Título del álbum"),true);fields.addView(artist);fields.addView(album);AlertDialog[] ref={null};ref[0]=ClassicUi.windowDialogCustom(this,palette,tr("Find an album tracklist","Поиск треклиста альбома","Buscar lista de álbum"),winampLcdBox(fields),null,tr("Find albums","Найти","Buscar"),false,()->{String name=album.getText().toString().trim();if(name.isEmpty()){album.setError(tr("Enter an album title","Введите название альбома","Introduce el nombre del álbum"));return;}String performer=artist.getText().toString().trim();if(ref[0]!=null)ref[0].dismiss();work(tr("Finding album editions…","Поиск изданий альбома…","Buscando ediciones…"),()->ImportAlbums.search(performer,name),this::chooseAlbum);},getString(R.string.action_cancel),null,null,true,null,null);}
    private void chooseAlbum(List<ImportAlbums.Album> albums){if(albums.isEmpty()){ClassicUi.showMessageWindow(this,palette,tr("No albums found","Альбомы не найдены","No se encontraron álbumes"),tr("Check the artist and album names, or paste a specific album link.","Проверьте написание или вставьте прямую ссылку на альбом.","Comprueba los nombres o pega un enlace directo."),null,getString(R.string.action_close),null,null,null,null,null);return;}String[] labels=new String[albums.size()];for(int i=0;i<labels.length;i++)labels[i]=albums.get(i).label();winampMenu(tr("Choose one album edition","Выберите издание альбома","Elige una edición"),labels,i->loadLink("https://www.deezer.com/album/"+albums.get(i).id));}
    private void catalogReady(String id){
        pendingTrack="";
        showCollection(id);
        refresh(true,()->{
            if(detail==null||detail.ready>=detail.total||jobRunning())return;
            if(store.setting("source.auto.search","true").equals("true")&&networkState.equals("connected")){
                begin(1);
            }
        });
    }
    private void loadLink(String source){
        if(busy)return;
        String destination=collection;
        pendingSource=source;
        ImportWebCatalog.cleanYoutubeTitles=store.setting("source.clean.titles","true").equals("true");
        work(tr("Reading tracklist…","Загрузка треклиста по ссылке…","Leyendo lista del enlace…"),()->{
            ImportCatalog.Plan plan=ImportCatalog.link(source);
            validate(plan);
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
            return savePlan(destination,plan);
        },id->{pendingSource="";catalogReady(id);});
    }
    private void loadFile(Uri uri){if(busy)return;String destination=collection;pendingFile=uri.toString();work(tr("Reading playlist file…","Чтение файла плейлиста…","Leyendo archivo de lista…"),()->{ImportCatalog.Plan plan;try(InputStream in=getContentResolver().openInputStream(uri)){if(in==null)throw new IOException(tr("Cannot read this file","Не удаётся прочитать файл","No se puede leer el archivo"));plan=ImportCatalog.file(name(uri),ImportCatalog.read(in));}validate(plan);if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();return savePlan(destination,plan);},id->{pendingFile="";catalogReady(id);});}
    private void validate(ImportCatalog.Plan plan){for(ImportTrack t:plan.tracks)if(!t.uri.isEmpty()){if(LocalMusicIndex.readable(this,t.uri))t.state="local";else{t.uri="";t.state="missing";}}}
    private void pick(int kind){
        if(busy)return;
        Intent intent=(kind==FOLDER||kind==PLAYLIST_FOLDER)?new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE):new Intent(Intent.ACTION_OPEN_DOCUMENT).setType((kind==AUDIO||kind==LOCAL_FILES)?"audio/*":"*/*").addCategory(Intent.CATEGORY_OPENABLE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        if(kind==FOLDER)intent.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        if(kind==LOCAL_FILES)intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true);
        if(kind==FOLDER||kind==PLAYLIST_FOLDER)intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI,Uri.parse("content://com.android.externalstorage.documents/document/primary%3AMusic"));
        try{startActivityForResult(intent,kind);}catch(ActivityNotFoundException e){error(e);}
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);if(result!=RESULT_OK||data==null)return;
        if(request==VK){String destination=collection;String path=data.getStringExtra("capture"),source=data.getStringExtra("source");if(path==null)return;work("Importing VK tracklist…",()->{File file=new File(path);if(!file.getCanonicalPath().startsWith(getCacheDir().getCanonicalPath()+File.separator))throw new IOException("Tracklist file is invalid");try{ImportCatalog.Plan plan;try(InputStream in=new FileInputStream(file)){plan=ImportCatalog.file("VK Music.json",ImportCatalog.read(in));}plan.source=source==null?"VK Music":source;plan.note="Captured from VK's visible playlist. Check the song count before downloading.";return savePlan(destination,plan);}finally{file.delete();}},this::catalogReady);return;}
        if(request==LOCAL_FILES){addLocalFiles(data);return;}Uri uri=data.getData();if(uri==null)return;
        try{if(request==FOLDER&&(data.getFlags()&Intent.FLAG_GRANT_WRITE_URI_PERMISSION)!=0)getContentResolver().takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION);else getContentResolver().takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION);}catch(SecurityException ignored){}
        if(request==PLAYLIST_FOLDER){addFolderToPlaylist(uri);return;}
        if(request==FILE)loadFile(uri);else if(request==FOLDER){String id=collection;work(tr("Indexing your music folder…","Индексация папки музыки…","Indexando carpeta…"),()->{LocalMusicIndex.scan(this,store,uri,message->main.post(()->{if(!closing)status.setText(message);}));store.putSetting("library.skip","false");return id.isEmpty()?0:LocalMusicIndex.smartMatch(this,store,id);},count->{tree=uri.toString();folderSkipped=false;toast(id.isEmpty()?tr("Music folder ready","Папка музыки готова","Carpeta lista"):tr(count+" songs matched","Найдено совпадений: "+count,"Coincidencias: "+count));refresh(true,this::afterFolder);});}
        else if(request==AUDIO){String id=collection,track=selectedTrack;work("Linking local song…",()->{ImportTrack t=store.trackById(track);if(t==null)throw new IOException("This song was removed");ImportTrack local=LocalMusicIndex.metadata(this,uri,name(uri));t.uri=local.uri;t.state="local";t.duration=local.duration>0?local.duration:t.duration;t.error="";store.update(id,t);store.cache(local,"manual",0,0,"manual");return 1;},n->refresh(true,null));}
    }
    private void matchLocalSmart(){if(busy||jobRunning())return;if(!folderConfigured()||tree.isEmpty()){pick(FOLDER);return;}String id=collection;work(tr("Smart matching in your music folder…","Умный поиск в папке музыки…","Buscando en carpeta local…"),()->LocalMusicIndex.smartMatch(this,store,id),n->{toast(tr(n+" songs matched","Найдено совпадений: "+n,"Coincidencias encontradas: "+n));refresh(true,null);});}
    private void publish(){
        if(detail==null||detail.ready==0)return;
        String id=collection,playlist=detail.playlist;
        if(detail.published){
            work(tr("Opening playlist…","Открытие плейлиста…","Abriendo lista…"),()->{store.publish(id);return playlist;},p->{startActivity(new Intent(this,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra("import.playlist",p));finish();});
            return;
        }
        LinearLayout box=column();
        EditText nameField=field(getString(R.string.pl_name_hint),true);
        nameField.setText(detail.title);
        nameField.setSelection(nameField.getText().length());
        box.addView(nameField);
        ClassicUi.windowDialog(this,palette,
            getString(R.string.import_choose_pl_name),
            winampLcdBox(box),null,
            getString(R.string.import_pl_imported),()->{
                String chosen=nameField.getText().toString().trim();
                String finalTitle=chosen.isEmpty()?detail.title:chosen;
                work(tr("Saving your player playlist…","Сохранение плейлиста в плеер…","Guardando lista…"),()->{
                    store.rename(id,finalTitle);
                    store.publish(id);
                    return playlist;
                },p->{
                    startActivity(new Intent(this,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra("import.playlist",p));
                    finish();
                });
            },
            getString(R.string.action_cancel),null,null,null);
    }
    private void trackMenu(ImportTrack t){
        if(jobRunning()){toast(tr("Pause the import to change a song.","Поставьте задачу на паузу для редактирования.","Pausa la importación para editar una canción."));return;}
        String providerPlay = getString(R.string.anamp_provider_play);
        String scFallbackLabel="☁ "+tr("Search SoundCloud","Найти на SoundCloud","Buscar en SoundCloud");
        List<String> options=new ArrayList<>();
        if (OnlineMusic.supports(t.sourceId)) options.add(providerPlay);
        options.add(selectedIds.contains(t.id)?tr("Deselect track","Снять выделение","Deseleccionar"):tr("Select track ☑","Выбрать трек ☑","Seleccionar ☑"));
        if(!t.ready())options.add(scFallbackLabel);
        if(!t.candidates.equals("[]"))options.add(tr("Choose / change Soulseek match","Выбрать / сменить источник Soulseek","Elegir / cambiar fuente Soulseek"));
        options.add(tr("Download this song’s album","Найти целый альбом этого трека","Descargar álbum de esta canción"));
        options.add(getString(R.string.import_edit_song_title));
        if(filter==0&&t.ordinal>0)options.add(getString(R.string.import_move_up));
        if(filter==0&&t.ordinal<tracks.size()-1)options.add(getString(R.string.import_move_down));
        options.add(tr("Song details / search status","Подробности и статус трека","Detalles / estado de búsqueda"));
        options.add(tr("Choose a local file","Привязать файл с телефона","Elegir archivo local"));
        if(!t.ready())options.add(tr("Search again","Найти заново","Buscar de nuevo"));
        options.add(tr("Remove from search list","Удалить из списка","Eliminar de la lista"));
        winampMenu(t.title,options.toArray(new String[0]),i->{
            String action=options.get(i);
            if (action.equals(providerPlay)) OnlineMusic.openImported(this, t);
            else if(action.equals(tr("Select track ☑","Выбрать трек ☑","Seleccionar ☑"))||action.equals(tr("Deselect track","Снять выделение","Deseleccionar")))toggleSelect(t.id);
            else if(action.equals(scFallbackLabel)){searchSoundCloudForTrack(t);}
            else if(action.startsWith("Choose /")||action.startsWith("Выбрать /")||action.startsWith("Elegir /"))review(t,0);
            else if(action.equals(tr("Download this song’s album","Найти целый альбом этого трека","Descargar álbum de esta canción")))songAlbum(t);
            else if(action.equals(getString(R.string.import_edit_song_title)))editTrack(t);
            else if(action.equals(getString(R.string.import_move_up)))work("",()->{store.moveTrack(collection,t.ordinal,t.ordinal-1);return 1;},n->refresh(true,null));
            else if(action.equals(getString(R.string.import_move_down)))work("",()->{store.moveTrack(collection,t.ordinal,t.ordinal+1);return 1;},n->refresh(true,null));
            else if(action.equals(tr("Song details / search status","Подробности и статус трека","Detalles / estado de búsqueda"))){
                String qb=QualityBadge.resolveForTrack(t);
                String sizeInfo=t.size>0?ImportCandidates.bytes(t.size):"";
                ClassicUi.showMessageWindow(this,palette,t.title,
                    t.artist+"\n"+t.album
                    +(t.duration>0?"\n"+ImportCandidates.duration(t.duration):"\n"+tr("Duration not provided","Длительность неизвестна","Sin duración"))
                    +(qb.isEmpty()?"":"\n"+tr("Quality: ","Качество: ","Calidad: ")+qb+(sizeInfo.isEmpty()?"":" · "+sizeInfo))
                    +"\n\n"+t.error+(t.path.isEmpty()?"":"\n\nSelected: "+t.peer+"\n"+t.path),
                    null,getString(R.string.action_close),null,null,null,null,null);
            }
            else if(action.equals(tr("Choose a local file","Привязать файл с телефона","Elegir archivo local"))){selectedTrack=t.id;pick(AUDIO);}
            else if(action.equals(tr("Remove from search list","Удалить из списка","Eliminar de la lista")))work(tr("Removing song request…","Удаление трека…","Eliminando canción…"),()->{store.removeTrack(collection,t.id);selectedIds.remove(t.id);return 1;},n->refresh(true,null));
            else work(tr("Resetting song search…","Сброс поиска трека…","Reiniciando búsqueda…"),()->{t.peer="";t.path="";t.bytes=t.speed=0;t.queue=-1;t.candidates="[]";t.error="";t.state="missing";t.qualityBadge="";store.update(collection,t);return 1;},n->refresh(true,()->{pendingTrack=t.id;begin(1);}));
        });
    }

    private void showTrackFallbackDialog(ImportTrack t){
        if(closing||jobRunning())return;
        String errText=(t.error==null||t.error.trim().isEmpty())
            ? tr("Download could not be completed.","Не удалось скачать трек.","No se pudo descargar la pista.")
            : t.error;
        String body=(t.artist.isEmpty()?"":t.artist+" — ")+t.title+"\n\n⚠ "+errText+"\n\n"+tr("Choose a backup action in 1 tap:","Выберите действие в 1 клик:","Elige una opción en 1 toque:");
        LinearLayout box=column();
        TextView msg=text(body,12,palette.textPrimary);
        msg.setPadding(0,dp(4),0,dp(10));
        box.addView(msg);
        String[] actions={
            "☁ "+tr("Find on SoundCloud","Найти на SoundCloud","Buscar en SoundCloud"),
            "★ "+tr("Search on Soulseek (FLAC / 320k)","Найти в Soulseek (FLAC / 320k)","Buscar en Soulseek (FLAC / 320k)"),
            "✎ "+tr("Edit title / query","Изменить название / запрос","Editar título / consulta")
        };
        AlertDialog[] holder={null};
        for(int idx=0;idx<actions.length;idx++){
            final int choice=idx;
            MaterialButton btn=makeButton(actions[idx],choice==0,()->{
                if(holder[0]!=null)holder[0].dismiss();
                if(choice==0)searchSoundCloudForTrack(t);
                else if(choice==1){pendingTrack=t.id;begin(1);}
                else editTrack(t);
            });
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,dp(44));
            lp.bottomMargin=dp(6);
            box.addView(btn,lp);
        }
        holder[0]=ClassicUi.windowDialog(this,palette,
            tr("Download failed","Ошибка загрузки","Error de descarga"),
            winampLcdBox(box),null,null,null,getString(R.string.action_close),null,null,null);
    }

    private void searchSoundCloudForTrack(ImportTrack t){
        String q=((t.artist==null?"":t.artist)+" "+(t.title==null?"":t.title)).trim();
        work(tr("Searching SoundCloud…","Поиск на SoundCloud…","Buscando en SoundCloud…"),()->SoundCloudCatalog.searchTracks(q,10),hits->{
            if(hits.isEmpty()){
                ClassicUi.showMessageWindow(this,palette,t.title,
                    tr("No full tracks found on SoundCloud (30s previews skipped). Search Soulseek instead?","Полные треки на SoundCloud не найдены (превью 30 сек пропущены). Искать в Soulseek?","Sin pistas completas en SoundCloud. ¿Buscar en Soulseek?"),
                    null,"★ Soulseek",()->{pendingTrack=t.id;begin(1);},getString(R.string.action_close),null,"✎ "+tr("Edit","Изменить","Editar"),()->editTrack(t));
                return;
            }
            LinearLayout lcd=new LinearLayout(this);
            lcd.setOrientation(LinearLayout.VERTICAL);
            lcd.setBackground(ClassicUi.bevelPanel(this,palette,true));
            lcd.setPadding(dp(6),dp(6),dp(6),dp(6));
            AlertDialog[] ref={null};
            for(int i=0;i<hits.size();i++){
                SoundCloudCatalog.SearchHit h=hits.get(i);
                LinearLayout row=new LinearLayout(this);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setBackground(ClassicUi.rowBox(this,palette,i==0));
                row.setPadding(dp(8),dp(8),dp(8),dp(8));
                TextView line1=text((h.track.artist.isEmpty()?"":h.track.artist+" — ")+h.track.title,13,palette.textPrimary);
                line1.setTypeface(Typeface.MONOSPACE,Typeface.BOLD);
                line1.setMaxLines(2);
                row.addView(line1);

                LinearLayout meta=new LinearLayout(this);
                meta.setOrientation(LinearLayout.HORIZONTAL);
                meta.setBaselineAligned(false);
                meta.setGravity(Gravity.CENTER_VERTICAL);
                meta.setPadding(0,dp(3),0,0);
                ClassicUi.PixelBadgeView pxBadge=ClassicUi.createPixelBadge(this,palette);
                pxBadge.setBadge(h.qualityBadge,palette.ledGreen);
                LinearLayout.LayoutParams qbp=new LinearLayout.LayoutParams(-2,-2);
                qbp.rightMargin=dp(6);
                meta.addView(pxBadge,qbp);
                String dur=h.track.duration>0?ImportCandidates.duration(h.track.duration):"";
                meta.addView(text(dur,11,palette.textMuted),new LinearLayout.LayoutParams(-2,-2));
                row.addView(meta);
                row.setOnClickListener(v->{
                    if(ref[0]!=null)ref[0].dismiss();
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(h.permalinkUrl)));
                    } catch (ActivityNotFoundException e) { error(e); }
                });
                LinearLayout.LayoutParams rlp=new LinearLayout.LayoutParams(-1,-2);
                if(i>0)rlp.topMargin=dp(4);
                lcd.addView(row,rlp);
            }
            ScrollView scroll=new ScrollView(this);
            scroll.addView(lcd);
            ref[0]=ClassicUi.windowDialog(this,palette,"☁ SoundCloud ("+hits.size()+")",scroll,null,null,null,getString(R.string.action_cancel),null,"★ Soulseek",()->{pendingTrack=t.id;begin(1);});
        });
    }
    private void editTrack(ImportTrack t){LinearLayout fields=column();EditText artist=field(tr("Artist","Исполнитель","Artista"),true),song=field(tr("Song title","Название трека","Título"),true),album=field(tr("Album","Альбом","Álbum"),true);artist.setText(t.artist);song.setText(t.title);album.setText(t.album);fields.addView(artist);fields.addView(song);fields.addView(album);AlertDialog[] ref={null};ref[0]=ClassicUi.windowDialogCustom(this,palette,getString(R.string.import_edit_song_title),winampLcdBox(fields),null,getString(R.string.action_save),false,()->{String title=song.getText().toString().trim();if(title.isEmpty()){song.setError(tr("A song title is required.","Укажите название трека.","El título es obligatorio."));return;}if(ref[0]!=null)ref[0].dismiss();work(tr("Saving song details…","Сохранение…","Guardando…"),()->{t.title=title;t.artist=artist.getText().toString().trim();t.album=album.getText().toString().trim();if(!t.ready()){t.path=t.peer="";t.candidates="[]";t.state="missing";t.error="";t.qualityBadge="";}store.update(collection,t);return 1;},n->refresh(true,null));},getString(R.string.action_cancel),null,null,true,null,null);}
    private void review(ImportTrack t,int format){
        if(jobRunning()&&!detail.phase.equals("search")){toast(tr("Pause downloads to change selected files.","Поставьте загрузки на паузу для выбора файла.","Pausa descargas para cambiar archivos."));return;}
        try{List<JSONObject> all=ImportCandidates.rank(t,new JSONArray(t.candidates),quality);List<JSONObject> rows=new ArrayList<>();for(JSONObject f:all){if(format==0||ImportCandidates.lossless(f.optString("path"))==(format==1))rows.add(f);}
            if(rows.isEmpty()){toast(tr("No matches in this format. Try All formats or search again.","Нет вариантов в этом формате. Выберите все форматы.","Sin coincidencias en este formato."));return;}String[] labels=new String[rows.size()];int chosen=-1;for(int i=0;i<labels.length;i++){JSONObject row=rows.get(i);labels[i]=ImportCandidates.label(row);if(t.peer.equals(row.optString("user"))&&t.path.equals(row.optString("path")))chosen=i;}final int[] selection={chosen};
            LinearLayout content=new LinearLayout(this);content.setOrientation(LinearLayout.VERTICAL);
            LinearLayout heading=column();heading.setBackground(ClassicUi.bevelPanel(this,palette,true));heading.setPadding(dp(12),dp(10),dp(12),dp(8));TextView name=text(t.title,15,palette.textHighlight);name.setTypeface(Typeface.MONOSPACE,Typeface.BOLD);name.setMaxLines(2);heading.addView(name);TextView expected=text(t.artist+(t.album.isEmpty()?"":" · "+t.album)+"\n"+(t.duration>0?ImportCandidates.duration(t.duration):tr("Duration not provided","Длительность не указана","Sin duración"))+" · "+rows.size()+" · "+new String[]{getString(R.string.import_filter_all).replace(" ▾",""),getString(R.string.import_filter_lossless).replace(" ▾",""),getString(R.string.import_filter_small).replace(" ▾","")}[format],11,palette.textPrimary);expected.setMaxLines(3);heading.addView(expected);
            final AlertDialog[] opened={null};MaterialButton formatButton=button(new String[]{getString(R.string.import_filter_all),getString(R.string.import_filter_lossless),getString(R.string.import_filter_small)}[format],()->ClassicUi.showSingleChoiceWindow(this,palette,tr("Show peer files","Фильтр форматов","Filtrar archivos"),new String[]{getString(R.string.import_filter_all).replace(" ▾",""),getString(R.string.import_filter_lossless_item),getString(R.string.import_filter_small).replace(" ▾","")},format,n->{if(opened[0]!=null)opened[0].dismiss();review(t,n);}));
            LinearLayout.LayoutParams fbp=new LinearLayout.LayoutParams(-1,dp(42));fbp.topMargin=dp(6);heading.addView(formatButton,fbp);content.addView(heading,new LinearLayout.LayoutParams(-1,-2));
            ReleaseAdapter releases=new ReleaseAdapter(this,rows,selection,false);
            ListView lv=new ListView(this);lv.setDividerHeight(0);lv.setBackground(ClassicUi.bevelPanel(this,palette,true));lv.setAdapter(releases);
            LinearLayout.LayoutParams lvp=new LinearLayout.LayoutParams(-1,dp(320));lvp.topMargin=dp(6);content.addView(lv,lvp);
            Button[] fBtns=new Button[3];
            opened[0]=ClassicUi.windowDialogCustom(this,palette,tr("Soulseek sources","Источники Soulseek","Fuentes Soulseek"),content,null,
                getString(R.string.import_select_file),false,()->{
                    if(selection[0]<0)return;
                    JSONObject file=rows.get(selection[0]);String id=collection;if(opened[0]!=null)opened[0].dismiss();
                    work(tr("Selecting peer file…","Выбор файла…","Seleccionando archivo…"),()->{ImportTrack current=store.trackById(t.id);if(current==null||current.ready())throw new IOException(tr("This song is already available or was removed","Трек уже готов или удалён","Esta pista ya existe o fue eliminada"));ImportStore.Collection latest=store.collection(id);if(latest==null||latest.status.equals("running")&&!latest.phase.equals("search")||current.state.equals("downloading")||current.state.equals("searching"))throw new IOException(tr("Pause the import before changing this file","Поставьте задачу на паузу перед сменой файла","Pausa la importación antes de cambiar este archivo"));ImportService.choose(current,file);store.update(id,current);return 1;},n->{refresh(true,null);toast(tr("File selected. Download selected songs when your list is ready.","Файл выбран. Нажмите «Скачать выбранное», когда будете готовы.","Archivo seleccionado."));});
                },
                getString(R.string.action_close),null,null,true,null,fBtns);
            if(fBtns[0]!=null)fBtns[0].setEnabled(selection[0]>=0);
            lv.setOnItemClickListener((p,v,i,rowId)->{selection[0]=i;releases.notifyDataSetChanged();if(fBtns[0]!=null)fBtns[0].setEnabled(true);});
        }catch(Exception e){error(e);}
    }
    private void albumOptions(){winampMenu(getString(R.string.import_btn_dl_album),new String[]{tr("Find an album from a song in this playlist","Найти альбом по треку из списка","Buscar álbum desde una canción"),tr("Search by artist and album name","Поиск по исполнителю и альбому","Buscar por artista y álbum"),getString(R.string.import_btn_album_jobs),tr("Import an album tracklist","Импорт треклиста альбома","Importar lista de álbum")},i->{if(i==0){String[] names=new String[tracks.size()];for(int n=0;n<names.length;n++)names[n]=tracks.get(n).artist+" — "+tracks.get(n).title;winampMenu(tr("Choose a song","Выберите трек","Elige una canción"),names,n->songAlbum(tracks.get(n)));}else if(i==1)albumByName();else if(i==2)showAlbumJobs();else albumImport();});}
    private void collectionMenu(ImportStore.Collection item){
        int idx=-1;
        for(int i=0;i<collections.size();i++)if(collections.get(i).id.equals(item.id)){idx=i;break;}
        final int pos=idx;
        List<String> opts=new ArrayList<>();
        opts.add(tr("Open song list","Открыть список треков","Abrir lista"));
        opts.add(getString(R.string.action_rename));
        if(pos>0)opts.add(getString(R.string.import_move_up));
        if(pos>=0&&pos<collections.size()-1)opts.add(getString(R.string.import_move_down));
        opts.add(tr("Source information","Источник","Información de origen"));
        opts.add(getString(R.string.action_delete));
        winampMenu(item.title,opts.toArray(new String[0]),i->{
            String act=opts.get(i);
            if(act.equals(opts.get(0))){showCollection(item.id);refresh(true,null);}
            else if(act.equals(getString(R.string.action_rename))){LinearLayout box=column();EditText name=field(getString(R.string.pl_name_hint),true);name.setText(item.title);box.addView(name);ClassicUi.windowDialog(this,palette,getString(R.string.action_rename),winampLcdBox(box),null,getString(R.string.action_save),()->{String value=name.getText().toString().trim();if(!value.isEmpty())work(tr("Renaming import…","Переименование…","Renombrando…"),()->{store.rename(item.id,value);return 1;},n->refresh(true,null));},getString(R.string.action_cancel),null,null,null);}
            else if(act.equals(getString(R.string.import_move_up))){work("",()->{store.moveCollection(pos,pos-1);return 1;},n->refresh(false,null));}
            else if(act.equals(getString(R.string.import_move_down))){work("",()->{store.moveCollection(pos,pos+1);return 1;},n->refresh(false,null));}
            else if(act.equals(tr("Source information","Источник","Información de origen")))showSource(item);
            else remove(item);
        });
    }
    private void remove(ImportStore.Collection item){if(item.status.equals("running")){toast(tr("Pause this import before removing it.","Поставьте задачу на паузу перед удалением.","Pausa antes de eliminar."));return;}ClassicUi.showMessageWindow(this,palette,tr("Remove "+item.title+" from imports?","Удалить «"+item.title+"» из черновиков?","¿Eliminar "+item.title+"?"),tr("Music files on your phone stay safe.","Аудиофайлы на телефоне не пострадают.","Los archivos de música en tu teléfono no se borrarán."),null,getString(R.string.action_delete),()->work(tr("Removing import…","Удаление…","Eliminando…"),()->{store.remove(item.id);return 1;},n->refresh(true,null)),getString(R.string.action_cancel),null,null,null);}
    private void showSource(ImportStore.Collection item){ClassicUi.showMessageWindow(this,palette,tr("Tracklist source","Источник треклиста","Origen de la lista"),item.source+"\n\n"+item.note,null,getString(R.string.action_close),null,null,null,null,null);}
    private String qualityLabel(String value){return value.equals("lossless")?tr("Prefer FLAC / lossless","Предпочитать FLAC / Lossless","Preferir FLAC / lossless"):value.equals("mp3")?tr("Prefer MP3","Предпочитать MP3","Preferir MP3"):value.equals("small")?tr("Prefer smaller files","Компактные файлы","Archivos pequeños"):tr("Any audio format","Любой аудиоформат","Cualquier formato");}
    private void settings(){
        if(busy)return;String[] items={"Soulseek · "+networkState,getString(R.string.import_folder_btn)+" · "+(tree.isEmpty()?tr("not selected","не выбрана","sin elegir"):Uri.parse(tree).getLastPathSegment()),tr("Search & quality · ","Качество поиска · ","Calidad · ")+qualityLabel(quality),getString(R.string.import_sources_title),getString(R.string.import_btn_sources_help)};
        winampMenu(getString(R.string.import_menu_settings),items,i->{if(i==0)accountMenu();else if(i==1){if(jobRunning())toast(tr("Pause downloads before changing the folder.","Поставьте загрузки на паузу.","Pausa las descargas primero."));else pick(FOLDER);}else if(i==2)qualitySettings();else if(i==3)sourceSettings();else if(i==4)sources();});
    }
    private void sourceSettings(){
        LinearLayout controls=column();
        MaterialSwitch autoSearch=new MaterialSwitch(this);
        autoSearch.setText(getString(R.string.import_source_auto_search));autoSearch.setTextColor(palette.textPrimary);autoSearch.setTypeface(Typeface.MONOSPACE);
        autoSearch.setChecked(store.setting("source.auto.search","true").equals("true"));
        controls.addView(autoSearch);
        MaterialSwitch cleanYt=new MaterialSwitch(this);
        cleanYt.setText(getString(R.string.import_source_clean_titles));cleanYt.setTextColor(palette.textPrimary);cleanYt.setTypeface(Typeface.MONOSPACE);
        cleanYt.setChecked(store.setting("source.clean.titles","true").equals("true"));
        controls.addView(cleanYt);
        ClassicUi.windowDialog(this,palette,getString(R.string.import_sources_title),winampLcdBox(controls),null,
            getString(R.string.action_save),()->work(tr("Saving source settings…","Сохранение…","Guardando…"),()->{
                store.putSetting("source.auto.search",Boolean.toString(autoSearch.isChecked()));
                store.putSetting("source.clean.titles",Boolean.toString(cleanYt.isChecked()));
                ImportWebCatalog.cleanYoutubeTitles=cleanYt.isChecked();
                return 1;
            },n->refresh(false,null)),
            getString(R.string.action_cancel),null,null,null);
    }
    private void qualitySettings(){
        if(busy||jobRunning()){toast(tr("Pause the import to change search preferences.","Поставьте задачу на паузу.","Pausa la importación."));return;}LinearLayout controls=column();Spinner format=new Spinner(this);String[] keys={"lossless","mp3","small","any"};format.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,new String[]{qualityLabel("lossless"),qualityLabel("mp3"),qualityLabel("small"),qualityLabel("any")}));format.setSelection(Arrays.asList(keys).indexOf(quality)<0?0:Arrays.asList(keys).indexOf(quality));controls.addView(format);
        MaterialSwitch fallback=new MaterialSwitch(this);fallback.setText(tr("Use another format if preferred is unavailable","Брать другой формат, если выбранного нет","Usar otro formato si falta el preferido"));fallback.setTextColor(palette.textPrimary);fallback.setTypeface(Typeface.MONOSPACE);fallback.setChecked(store.setting("quality.fallback","true").equals("true"));controls.addView(fallback);
        MaterialSwitch free=new MaterialSwitch(this);free.setText(tr("Automatically select only peers with a free slot","Автовыбор только пиров со свободным слотом","Elegir solo pares con ranura libre"));free.setTextColor(palette.textPrimary);free.setTypeface(Typeface.MONOSPACE);free.setChecked(store.setting("quality.freeOnly","false").equals("true"));controls.addView(free);
        MaterialSwitch wifiOnly=new MaterialSwitch(this);wifiOnly.setText(tr("Download on Wi-Fi only","Скачивать только по Wi-Fi","Descargar solo por Wi-Fi"));wifiOnly.setTextColor(palette.textPrimary);wifiOnly.setTypeface(Typeface.MONOSPACE);wifiOnly.setChecked(wifi.equals("true"));controls.addView(wifiOnly);
        TextView limits=text(tr("Optional limits apply to automatic selection.","Доп. фильтры применяются при автовыборе.","Límites opcionales para selección automática."),12,palette.textMuted);limits.setPadding(0,dp(6),0,dp(4));controls.addView(limits);Spinner bitrate=new Spinner(this);String[] rates={"0","192","256","320"};bitrate.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,new String[]{tr("Any MP3 bitrate","Любой битрейт MP3","Cualquier bitrate MP3"),"≥ 192 kbps","≥ 256 kbps","320 kbps"}));bitrate.setSelection(Math.max(0,Arrays.asList(rates).indexOf(store.setting("quality.minBitrate","0"))));controls.addView(bitrate);
        Spinner size=new Spinner(this);String[] sizes={"0","60","150","512"};size.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,new String[]{tr("Any supported file size","Любой размер файла","Cualquier tamaño"),tr("Up to 60 MB","До 60 МБ","Hasta 60 MB"),tr("Up to 150 MB","До 150 МБ","Hasta 150 MB"),tr("Up to 512 MB","До 512 МБ","Hasta 512 MB")}));size.setSelection(Math.max(0,Arrays.asList(sizes).indexOf(store.setting("quality.maxMB","0"))));controls.addView(size);
        ScrollView scroll=new ScrollView(this);scroll.addView(winampLcdBox(controls));
        ClassicUi.windowDialog(this,palette,tr("Search & download preferences","Настройки поиска и загрузки","Preferencias de descarga"),scroll,null,
            getString(R.string.action_save),()->work(tr("Saving preferences…","Сохранение настроек…","Guardando…"),()->{store.putSetting("quality",keys[format.getSelectedItemPosition()]);store.putSetting("quality.fallback",Boolean.toString(fallback.isChecked()));store.putSetting("quality.freeOnly",Boolean.toString(free.isChecked()));store.putSetting("wifi",Boolean.toString(wifiOnly.isChecked()));store.putSetting("quality.minBitrate",rates[bitrate.getSelectedItemPosition()]);store.putSetting("quality.maxMB",sizes[size.getSelectedItemPosition()]);return 1;},n->refresh(false,null)),
            getString(R.string.action_cancel),null,null,null);
    }
    private void sources(){ClassicUi.showMessageWindow(this,palette,getString(R.string.import_sources_title),tr("Add entire music folders, audio files, or paste SoundCloud / Spotify / YouTube links — or import CSV / TXT / M3U / XSPF / JSON files.\n\n• YouTube and SoundCloud links import track details.\n• Soulseek searches peer libraries for lossless FLAC / 320 kbps MP3.\n• Use ☑ checkboxes, Sort, Reset, or drag ≡ to build the exact playlist before saving to the player.","Добавляйте целые папки музыки, файлы, ссылки SoundCloud / Spotify / YouTube или файлы CSV / TXT / M3U / XSPF / JSON.\n\n• Ссылки YouTube и SoundCloud добавляют данные о треках.\n• Soulseek ищет оригинальные FLAC / 320 kbps MP3.\n• Выбирайте чекбоксами ☑, сортируйте, сбрасывайте или тяните ≡ перед сохранением в плеер.","Añade carpetas, archivos o enlaces SoundCloud / Spotify / YouTube.\n\n• Los enlaces de YouTube y SoundCloud importan datos de pistas.\n• Soulseek busca FLAC / 320 kbps MP3.\n• Usa ☑, ordenar, vaciar o arrastra ≡ antes de guardar en el reproductor."),null,getString(R.string.action_close),null,null,null,tr("Export services","Сервисы экспорта","Exportar listas"),this::exportServices);}
    private void exportServices(){
        String[] names={"TuneMyMusic · free 500 tracks", "Exportify · Spotify · CSV", "Soundiiz · file export"};
        String[] urls={"https://www.tunemymusic.com/", "https://exportify.app/", "https://soundiiz.com/"};
        winampMenu(tr("Connect a streaming account","Экспорт из стриминг-сервиса","Exportar de un servicio"),names,i->{try{startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(urls[i])));}catch(ActivityNotFoundException e){error(e);}});
    }
    private <T> void work(String message,Callable<T> task,java.util.function.Consumer<T> done){
        if(busy||closing)return;busy=true;status.setText(message);progress.setIndeterminate(true);progress.setVisibility(View.VISIBLE);render();
        io.execute(()->{try{T result=task.call();if(Thread.currentThread().isInterrupted())return;main.post(()->{if(closing)return;busy=false;progress.setVisibility(View.INVISIBLE);done.accept(result);render();scheduleUpdates();});}
            catch(Exception e){main.post(()->{if(closing)return;busy=false;progress.setVisibility(View.INVISIBLE);if(e instanceof ImportWebCatalog.VkSignInRequired){String source=((ImportWebCatalog.VkSignInRequired)e).source;pendingSource="";startActivityForResult(new Intent(this,VkImportActivity.class).putExtra("source",source),VK);}else{pendingSource=pendingFile="";error(e);}render();scheduleUpdates();});}
        });
    }
    private void error(Throwable e){
        android.util.Log.w("ImportActivity", e.getClass().getSimpleName());
        if(closing)return;
        ClassicUi.showMessageWindow(this,palette,getString(R.string.import_error_title),e.getMessage()==null?tr("Try again or use a tracklist export.","Повторите попытку или импортируйте файл списка.","Inténtalo de nuevo o usa un archivo."):e.getMessage(),null,getString(R.string.action_close),null,null,null,null,null);
    }
    private void toast(String value){if(!closing)Toast.makeText(this,value,Toast.LENGTH_LONG).show();}
    private LinearLayout column(){LinearLayout fields=new LinearLayout(this);fields.setOrientation(LinearLayout.VERTICAL);fields.setPadding(dp(12),dp(6),dp(12),dp(6));return fields;}
    private View winampLcdBox(View child){LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);box.setBackground(ClassicUi.bevelPanel(this,palette,true));box.setPadding(dp(6),dp(6),dp(6),dp(6));box.addView(child,new LinearLayout.LayoutParams(-1,-2));return box;}
    private void winampMenu(String titleText,String[] items,java.util.function.IntConsumer onPick){
        List<ClassicUi.MenuItem> list=new ArrayList<>(items.length);
        for(int i=0;i<items.length;i++){final int idx=i;list.add(new ClassicUi.MenuItem("▸",items[i],"",()->onPick.accept(idx)));}
        ClassicUi.showMenu(this,palette,titleText,null,list);
    }
    private EditText field(String hint,boolean single){EditText e=new EditText(this);e.setHint(hint);e.setSingleLine(single);e.setTypeface(Typeface.MONOSPACE);e.setTextColor(palette.textHighlight);e.setHintTextColor(palette.textMuted);e.setBackground(ClassicUi.bevelPanel(this,palette,true));e.setPadding(dp(10),dp(8),dp(10),dp(8));LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(4);lp.bottomMargin=dp(4);e.setLayoutParams(lp);return e;}
    private int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
    private TextView text(String value,int size,int color){TextView v=new TextView(this);v.setText(value);v.setTypeface(Typeface.MONOSPACE);v.setTextSize(size);v.setTextColor(color);v.setGravity(Gravity.CENTER_VERTICAL);return v;}
    private String name(Uri uri){try(Cursor c=getContentResolver().query(uri,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)){if(c!=null&&c.moveToFirst())return c.getString(0);}catch(Exception ignored){}return uri.getLastPathSegment()==null?"Playlist":uri.getLastPathSegment();}
    @Override protected void onResume(){super.onResume();resumed=true;ContextCompat.registerReceiver(this,changes,new IntentFilter(ImportService.CHANGED),ContextCompat.RECEIVER_NOT_EXPORTED);ImportService.ui(this,true);boolean skip=skipNextResumeRefresh;skipNextResumeRefresh=false;if(!busy&&!skip)refresh(true,this::scheduleUpdates);else scheduleUpdates();}
    @Override protected void onPause(){resumed=false;unregisterReceiver(changes);ImportService.ui(this,false);super.onPause();}
    @Override protected void onSaveInstanceState(Bundle state){super.onSaveInstanceState(state);state.putString("collection",collection);state.putString("track",selectedTrack);state.putString("source",pendingSource);state.putString("file",pendingFile);state.putInt("network",pendingNetwork);state.putInt("filter",filter);state.putString("folderAction",folderAction);state.putString("searchTrack",pendingTrack);state.putStringArrayList("selectedIds",new ArrayList<>(selectedIds));}
    @Override protected void onDestroy(){closing=true;main.removeCallbacksAndMessages(null);io.shutdownNow();super.onDestroy();}
    private int candidateCount(ImportTrack t){try{return new JSONArray(t.candidates).length();}catch(JSONException ignored){return 0;}}
    private final class RowAdapter extends BaseAdapter {
        @Override public int getCount(){return collection.isEmpty()?collections.size():visibleTracks.size();}
        @Override public Object getItem(int i){return collection.isEmpty()?collections.get(i):visibleTracks.get(i);}
        @Override public long getItemId(int i){return i;}
        @Override public View getView(int index,View recycled,android.view.ViewGroup parent){
            LinearLayout row,textCol,topLine;TextView checkBox,first,second,handle;ClassicUi.PixelBadgeView qBadge;
            if(recycled instanceof LinearLayout){
                row=(LinearLayout)recycled;
                checkBox=(TextView)row.getChildAt(0);
                textCol=(LinearLayout)row.getChildAt(1);
                topLine=(LinearLayout)textCol.getChildAt(0);
                first=(TextView)topLine.getChildAt(0);
                qBadge=(ClassicUi.PixelBadgeView)topLine.getChildAt(1);
                second=(TextView)textCol.getChildAt(1);
                handle=(TextView)row.getChildAt(2);
            }else{
                row=new LinearLayout(ImportActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setBaselineAligned(false);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(8),dp(8),dp(8),dp(8));
                row.setBackground(ClassicUi.rowBox(ImportActivity.this,palette,false));

                checkBox=text("",14,palette.textHighlight);
                checkBox.setTypeface(Typeface.MONOSPACE,Typeface.BOLD);
                checkBox.setGravity(Gravity.CENTER);
                checkBox.setFocusable(false);
                LinearLayout.LayoutParams cbp=new LinearLayout.LayoutParams(dp(30),dp(34));
                cbp.rightMargin=dp(6);
                row.addView(checkBox,cbp);

                textCol=new LinearLayout(ImportActivity.this);
                textCol.setOrientation(LinearLayout.VERTICAL);
                topLine=new LinearLayout(ImportActivity.this);
                topLine.setOrientation(LinearLayout.HORIZONTAL);
                topLine.setBaselineAligned(false);
                topLine.setGravity(Gravity.CENTER_VERTICAL);
                first=text("",14,palette.textPrimary);first.setMaxLines(2);first.setEllipsize(TextUtils.TruncateAt.END);first.setTypeface(Typeface.MONOSPACE,Typeface.BOLD);
                topLine.addView(first,new LinearLayout.LayoutParams(0,-2,1f));
                qBadge=ClassicUi.createPixelBadge(ImportActivity.this,palette);
                LinearLayout.LayoutParams qbp=new LinearLayout.LayoutParams(-2,-2);
                qbp.leftMargin=dp(6);
                topLine.addView(qBadge,qbp);
                second=text("",11,palette.textMuted);second.setMinLines(2);second.setMaxLines(2);second.setEllipsize(TextUtils.TruncateAt.END);second.setPadding(0,dp(3),0,0);
                textCol.addView(topLine);textCol.addView(second);
                row.addView(textCol,new LinearLayout.LayoutParams(0,-2,1f));

                handle=text("≡",18,palette.textHighlight);
                handle.setTypeface(Typeface.MONOSPACE,Typeface.BOLD);
                handle.setGravity(Gravity.CENTER);
                handle.setBackground(ClassicUi.bevelPanel(ImportActivity.this,palette,true));
                handle.setFocusable(false);
                LinearLayout.LayoutParams hlp=new LinearLayout.LayoutParams(dp(34),dp(38));
                hlp.leftMargin=dp(6);
                row.addView(handle,hlp);
            }
            if(collection.isEmpty()){
                checkBox.setVisibility(View.GONE);
                qBadge.setBadge("",palette.textHighlight);
                row.setBackground(ClassicUi.rowBox(ImportActivity.this,palette,false));
                ImportStore.Collection item=collections.get(index);
                boolean activePl=item.playlist.equals(getSharedPreferences("anamp-import-player", MODE_PRIVATE).getString("current", ""));
                first.setText((index+1)+". "+(activePl?"★ ":"")+item.title);
                first.setTextColor(activePl?palette.ledGreen:palette.textPrimary);
                second.setText(item.ready+" / "+item.total+" "+tr("on phone","готово","en teléfono")+" · "+item.queued+" "+tr("selected","в очереди","en cola")+" · "+item.review+" "+tr("to review","выбор","revisar"));
                second.setTextColor(item.ready>0?palette.ledGreen:palette.textMuted);

                boolean canDragCol=!busy&&collections.size()>1;
                handle.setVisibility(canDragCol?View.VISIBLE:View.GONE);
                bindRowDragHandle(row,handle,index,collections.size(),canDragCol,false,(fromIdx,toIdx)->{
                    work("",()->{
                        store.moveCollection(fromIdx,toIdx);

                        return 1;
                    },n->refresh(false,null));
                });
            }else{
                ImportTrack t=visibleTracks.get(index);
                boolean checked=selectedIds.contains(t.id);
                checkBox.setVisibility(View.VISIBLE);
                checkBox.setText(checked?"✓":"");
                checkBox.setBackground(ClassicUi.bevelPanel(ImportActivity.this,palette,!checked));
                checkBox.setTextColor(checked?palette.textHighlight:palette.textMuted);
                checkBox.setOnClickListener(v->toggleSelect(t.id));
                row.setBackground(ClassicUi.rowBox(ImportActivity.this,palette,checked));

                boolean canDrag=!jobRunning()&&filter==0&&tracks.size()>1;
                handle.setVisibility(canDrag?View.VISIBLE:View.GONE);
                first.setText((t.ordinal+1)+". "+t.title);
                first.setTextColor(t.ready()?palette.textHighlight:palette.textPrimary);
                String qb=QualityBadge.resolveForTrack(t);
                qBadge.setBadge(qb,t.ready()?palette.ledGreen:("failed".equals(t.state)?0xffffaeb0:palette.textHighlight));
                String state;
                if(t.ready())state=tr("✓ On phone","✓ На телефоне","✓ En teléfono")+(t.size>0?" · "+ImportCandidates.bytes(t.size):"");
                else if(t.state.equals("review"))state=tr("Alternatives · ","Варианты · ","Opciones · ")+candidateCount(t);
                else if(t.state.equals("queued"))state=tr("Ready to download · ","Готово к загрузке · ","Listo para descargar · ")+ImportCandidates.bytes(t.size);
                else if(t.state.equals("failed"))state="⚠ "+(t.error.isEmpty()?(t.path.isEmpty()?tr("No peer files found","Файлы не найдены","No encontrado"):tr("Download failed","Ошибка загрузки","Error de descarga")):t.error)+" · "+tr("Tap: SoundCloud / Soulseek","Нажмите: SoundCloud / Soulseek","Toca: SoundCloud / Soulseek");
                else if(t.state.equals("searching"))state=tr("Searching peers…","Поиск источников…","Buscando fuentes…");
                else if(t.state.equals("downloading"))state=(t.queue>0?tr("Queue #","Очередь #","Cola #")+t.queue:(t.size<=0?ImportCandidates.bytes(t.bytes):(t.bytes*100/t.size)+"% · "+ImportCandidates.bytes(t.bytes)+" / "+ImportCandidates.bytes(t.size)+" · "+ImportCandidates.bytes(t.speed)+"/s"));
                else if(t.state.equals("paused"))state=tr("Paused · progress saved","Пауза · прогресс сохранён","Pausado · guardado");
                else state=tr("Missing · search Soulseek","Нет файла · поиск в Soulseek","Falta · buscar en Soulseek");
                second.setText(t.artist+(t.album.isEmpty()?"":" · "+t.album)+"\n"+state+(t.ready()&&t.duration>0?" · "+ImportCandidates.duration(t.duration):""));
                second.setTextColor(t.ready()?palette.ledGreen:"failed".equals(t.state)?0xffffaeb0:palette.textMuted);

                bindRowDragHandle(row,handle,index,visibleTracks.size(),canDrag,checked,(fromIdx,toIdx)->{
                    int fromOrd=visibleTracks.get(fromIdx).ordinal,toOrd=visibleTracks.get(toIdx).ordinal;
                    work("",()->{store.moveTrack(collection,fromOrd,toOrd);return 1;},n->refresh(true,null));
                });
            }
            return row;
        }
    }

    private void bindRowDragHandle(LinearLayout row,View handle,int fromIndex,int itemCount,boolean canDrag,boolean restoreChecked,java.util.function.BiConsumer<Integer,Integer> onMove){
        if(!canDrag){handle.setOnTouchListener(null);return;}
        final float[] downY={0f};
        final int[] target={fromIndex};
        final int headerCount=list.getHeaderViewsCount();
        handle.setOnTouchListener((v,ev)->{
            switch(ev.getActionMasked()){
                case MotionEvent.ACTION_DOWN:
                    downY[0]=ev.getRawY();
                    target[0]=fromIndex;
                    if(v.getParent()!=null&&v.getParent().getParent()!=null){
                        v.getParent().getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    row.setBackground(ClassicUi.rowBox(ImportActivity.this,palette,true));
                    row.setElevation(8f);
                    row.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    float dy=ev.getRawY()-downY[0];
                    row.setTranslationY(dy);
                    int stepH=Math.max(dp(48),row.getHeight()+list.getDividerHeight());
                    int next=Math.max(0,Math.min(itemCount-1,fromIndex+Math.round(dy/stepH)));
                    if(next!=target[0]){
                        target[0]=next;
                        row.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    }
                    int firstVis=list.getFirstVisiblePosition();
                    for(int c=0;c<list.getChildCount();c++){
                        View child=list.getChildAt(c);
                        int dataPos=(firstVis+c)-headerCount;
                        if(child==row||dataPos<0||dataPos>=itemCount)continue;
                        float shift=0f;
                        if(target[0]>fromIndex&&dataPos>fromIndex&&dataPos<=target[0])shift=-stepH;
                        else if(target[0]<fromIndex&&dataPos>=target[0]&&dataPos<fromIndex)shift=stepH;
                        child.setTranslationY(shift);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    for(int c=0;c<list.getChildCount();c++){
                        list.getChildAt(c).setTranslationY(0f);
                    }
                    row.setElevation(0f);
                    row.setBackground(ClassicUi.rowBox(ImportActivity.this,palette,restoreChecked));
                    int toIndex=target[0];
                    if(ev.getActionMasked()==MotionEvent.ACTION_UP&&toIndex!=fromIndex&&fromIndex>=0&&fromIndex<itemCount&&toIndex>=0&&toIndex<itemCount){
                        onMove.accept(fromIndex,toIndex);
                    }
                    return true;
            }
            return false;
        });
    }
}
