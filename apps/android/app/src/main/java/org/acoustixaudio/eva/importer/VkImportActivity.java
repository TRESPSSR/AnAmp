package org.acoustixaudio.eva.importer;

import android.content.*;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.webkit.*;
import android.widget.*;
import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.*;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.acoustixaudio.eva.LocaleHelper;
import nl.mattix.alpaca.R;
import org.json.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** VK signs in inside its own page. Only the displayed song metadata is copied, on an explicit tap. */
public final class VkImportActivity extends AppCompatActivity {
    private WebView browser;private TextView status;private MaterialButton capture;private String script;private int attempts,lastCount,unchanged;private boolean collecting;
    private final Handler main=new Handler(Looper.getMainLooper());
    @Override protected void attachBaseContext(Context newBase){super.attachBaseContext(LocaleHelper.wrap(newBase));}
    @Override protected void onCreate(Bundle saved){
        com.google.android.material.color.DynamicColors.applyToActivityIfAvailable(this);
        super.onCreate(saved);String source=getIntent().getStringExtra("source");if(source==null||!ImportWebCatalog.isVk(Uri.parse(source).getHost()==null?"":Uri.parse(source).getHost())){finish();return;}
        try(InputStream in=getAssets().open("import/vk-tracklist.js")){script=ImportCatalog.read(in);}catch(IOException e){finish();return;}
        ImportUi.Palette palette=new ImportUi.Palette(this);
        WindowCompat.setDecorFitsSystemWindows(getWindow(),false);LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setBackgroundColor(palette.windowBg);ViewCompat.setOnApplyWindowInsetsListener(root,(v,i)->{androidx.core.graphics.Insets safe=i.getInsets(WindowInsetsCompat.Type.systemBars()|WindowInsetsCompat.Type.displayCutout()|WindowInsetsCompat.Type.ime());root.setPadding(dp(8)+safe.left,safe.top,dp(8)+safe.right,safe.bottom);return i;});
        LinearLayout toolbar=new LinearLayout(this);toolbar.setGravity(Gravity.CENTER_VERTICAL);toolbar.setBackground(ImportUi.panel(this,palette,false));toolbar.setPadding(dp(4),dp(4),dp(8),dp(4));
        MaterialButton back=new MaterialButton(this);back.setText("←");back.setTextSize(22);back.setContentDescription(getString(R.string.action_back));ImportUi.stylizeButton(back,palette,false);back.setOnClickListener(v->finish());
        LinearLayout.LayoutParams bp=new LinearLayout.LayoutParams(dp(48),dp(48));bp.rightMargin=dp(8);toolbar.addView(back,bp);
        TextView title=new TextView(this);title.setText(getString(R.string.import_vk_title));title.setTypeface(Typeface.DEFAULT,Typeface.BOLD);title.setTextSize(18);title.setTextColor(palette.textPrimary);title.setGravity(Gravity.CENTER_VERTICAL);toolbar.addView(title,new LinearLayout.LayoutParams(0,dp(36),1));root.addView(toolbar);
        status=new TextView(this);status.setTypeface(Typeface.DEFAULT);status.setTextColor(palette.textPrimary);status.setBackground(ImportUi.panel(this,palette,true));status.setTextSize(12);status.setGravity(Gravity.CENTER_VERTICAL);status.setPadding(dp(8),dp(6),dp(8),dp(6));status.setMaxLines(3);status.setText(tr("Sign in on VK if needed, then open your playlist. Tap Import tracklist to collect its displayed songs.","Войдите в VK при необходимости, откройте плейлист и нажмите «Импортировать треклист».","Inicia sesión en VK si es necesario, abre tu lista y pulsa Importar lista."));
        LinearLayout.LayoutParams sp=new LinearLayout.LayoutParams(-1,dp(64));sp.topMargin=dp(6);sp.bottomMargin=dp(6);root.addView(status,sp);
        browser=new WebView(this);WebSettings settings=browser.getSettings();settings.setJavaScriptEnabled(true);settings.setDomStorageEnabled(true);settings.setAllowFileAccess(false);settings.setAllowContentAccess(false);settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);settings.setUserAgentString(settings.getUserAgentString().replace("; wv", ""));CookieManager.getInstance().setAcceptThirdPartyCookies(browser,false);browser.setDownloadListener((url,agent,disposition,type,size)->status.setText(tr("This reader imports tracklists. Use the search queue for music downloads.","Этот экран собирает только список треков. Скачивание — на основном экране.","Este visor solo importa la lista. Las descargas se hacen en la pantalla principal.")));
        browser.setWebViewClient(new WebViewClient(){@Override public boolean shouldOverrideUrlLoading(WebView view,WebResourceRequest request){Uri url=request.getUrl();String host=url.getHost();if("https".equals(url.getScheme())&&host!=null&&(host.equals("vk.ru")||host.endsWith(".vk.ru")||host.equals("vk.com")||host.endsWith(".vk.com")))return false;status.setText(tr("Continue signing in on VK's page, or use a CSV / JSON tracklist export.","Продолжайте вход на странице VK или выберите экспорт CSV / JSON.","Continúa en la página de VK o usa un archivo CSV / JSON."));return true;}});root.addView(browser,new LinearLayout.LayoutParams(-1,0,1));
        capture=new MaterialButton(this);capture.setText(getString(R.string.import_vk_btn));ImportUi.stylizeButton(capture,palette,true);capture.setOnClickListener(v->{if(collecting)return;collecting=true;attempts=lastCount=unchanged=0;capture.setEnabled(false);browser.evaluateJavascript("delete window.__androidAmpTracklist;",ignored->collect());});
        LinearLayout.LayoutParams cp=new LinearLayout.LayoutParams(-1,dp(46));cp.topMargin=dp(6);root.addView(capture,cp);setContentView(root);WindowCompat.getInsetsController(getWindow(),root).show(WindowInsetsCompat.Type.systemBars());getOnBackPressedDispatcher().addCallback(this,new OnBackPressedCallback(true){@Override public void handleOnBackPressed(){if(!collecting&&browser.canGoBack())browser.goBack();else finish();}});browser.loadUrl(source);
    }
    private String tr(String en,String ru,String es){String l=LocaleHelper.getLanguage(this);if("ru".equals(l)||(l.isEmpty()&&java.util.Locale.getDefault().getLanguage().equals("ru")))return ru;if("es".equals(l)||(l.isEmpty()&&java.util.Locale.getDefault().getLanguage().equals("es")))return es;return en;}
    private void collect(){
        if(isDestroyed())return;browser.evaluateJavascript(script,value->{if(isDestroyed())return;try{String raw=new JSONArray("["+value+"]").getString(0);if(raw.length()>ImportText.MAX_BYTES)throw new IOException("Tracklist is too large");JSONObject data=new JSONObject(raw);JSONArray rows=data.optJSONArray("tracks");int count=rows==null?0:rows.length();
            if(count==0){collecting=false;capture.setEnabled(true);status.setText(tr("No songs are visible yet. Sign in, open the playlist, and let its songs load; then try again.","Треки пока не видны. Войдите в аккаунт, откройте плейлист и дождитесь загрузки.","No hay canciones visibles. Inicia sesión, abre la lista y espera a que cargue."));return;}
            status.setText(tr("Collecting tracklist · "+count+" songs visible…","Сбор треклиста · найдено "+count+"…","Recopilando lista · "+count+" pistas…"));unchanged=count==lastCount?unchanged+1:0;lastCount=count;
            if(++attempts<30&&unchanged<3&&count<10000){browser.evaluateJavascript("window.scrollTo(0,document.documentElement.scrollHeight);",null);main.postDelayed(this::collect,800);return;}
            collecting=false;capture.setEnabled(true);new MaterialAlertDialogBuilder(this).setTitle(tr("Import "+count+" songs?","Импортировать "+count+" треков?","¿Importar "+count+" pistas?")).setMessage(tr("Check this count against your VK playlist. VK may only expose loaded songs. You can scroll to load more and try again.","Сверьте число треков с вашим плейлистом. Если загружены не все, прокрутите страницу ниже и нажмите снова.","Comprueba si coincide con tu lista de VK. Puedes desplazar para cargar más.")).setPositiveButton(getString(R.string.import_vk_btn),(d,w)->save(raw)).setNegativeButton(getString(R.string.action_cancel),null).show();
        }catch(Exception e){collecting=false;capture.setEnabled(true);status.setText(tr("The page did not expose a tracklist. Try its CSV or JSON export instead.","Страница не отдала список треков. Попробуйте импорт через CSV или JSON.","La página no expuso la lista. Prueba un archivo CSV o JSON."));}});
    }
    private void save(String metadata){try{File file=new File(getCacheDir(),"vk-tracklist-"+UUID.randomUUID()+".json");try(OutputStream out=new FileOutputStream(file)){out.write(metadata.getBytes(StandardCharsets.UTF_8));}setResult(RESULT_OK,new Intent().putExtra("capture",file.getAbsolutePath()).putExtra("source",getIntent().getStringExtra("source")));finish();}catch(IOException e){status.setText(tr("Could not save the tracklist. Free some storage and try again.","Не удалось сохранить список. Освободите место и повторите.","No se pudo guardar la lista. Libera espacio e inténtalo de nuevo."));}}
    private int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
    @Override protected void onDestroy(){main.removeCallbacksAndMessages(null);if(browser!=null){browser.stopLoading();browser.loadUrl("about:blank");browser.clearHistory();if(browser.getParent() instanceof android.view.ViewGroup)((android.view.ViewGroup)browser.getParent()).removeView(browser);browser.destroy();browser=null;}super.onDestroy();}
}
