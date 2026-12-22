package org.acoustixaudio.eva.importer;

import android.annotation.SuppressLint;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.LinearLayout;
import androidx.activity.ComponentActivity;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import java.util.Collections;
import nl.mattix.alpaca.R;
import nl.mattix.alpaca.state.PlaybackRoot;

/** Opens a track in the provider's own embedded player. */
public final class CatalogPlayerActivity extends ComponentActivity {
    private LinearLayout root;
    private WebView player;
    private String embed;
    private String external;

    static boolean supports(String source) {
        return source != null && (source.matches("youtube:[A-Za-z0-9_-]{11}") || source.matches("yandex:[0-9]+:[0-9]+"));
    }

    static void open(Context context, ImportTrack track) {
        if (supports(track.sourceId)) {
            PlaybackRoot.INSTANCE.backend(context).pause();
            context.startActivity(new Intent(context, CatalogPlayerActivity.class).putExtra("source", track.sourceId));
        }
    }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        String source = getIntent().getStringExtra("source");
        if (!supports(source)) { finish(); return; }
        String[] parts = source.split(":");
        if (parts[0].equals("youtube")) {
            embed = "https://www.youtube.com/embed/" + parts[1] + "?playsinline=1&fs=0";
            external = "https://www.youtube.com/watch?v=" + parts[1];
        } else {
            embed = "https://music.yandex.ru/iframe/#track/" + parts[1] + "/" + parts[2];
            external = "https://music.yandex.ru/album/" + parts[2] + "/track/" + parts[1];
        }
        setVolumeControlStream(android.media.AudioManager.STREAM_MUSIC);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.BLACK);
        Button browser = new Button(this);
        browser.setText(R.string.anamp_open_provider);
        browser.setOnClickListener(v -> openInBrowser(Uri.parse(external)));
        root.addView(browser);
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            androidx.core.graphics.Insets safe =
                insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            v.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            return insets;
        });
        setContentView(root);
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Override protected void onStart() {
        super.onStart();
        if (root == null || WebView.getCurrentWebViewPackage() == null) return;
        player = new WebView(this);
        WebSettings settings = player.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setMediaPlaybackRequiresUserGesture(true);
        player.setWebChromeClient(new WebChromeClient());
        player.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (!request.isForMainFrame()) return false;
                Uri uri = request.getUrl();
                Uri start = Uri.parse(embed);
                if ("https".equals(uri.getScheme()) && start.getHost().equals(uri.getHost())
                        && start.getPath().equals(uri.getPath())) return false;
                if (request.hasGesture() && "https".equals(uri.getScheme())) openInBrowser(uri);
                return true;
            }
        });
        root.addView(player, new LinearLayout.LayoutParams(-1, 0, 1));
        player.loadUrl(embed, Collections.singletonMap("Referer", "https://" + getPackageName()));
    }

    @Override protected void onStop() {
        if (player != null) {
            player.onPause();
            player.stopLoading();
            root.removeView(player);
            player.destroy();
            player = null;
        }
        super.onStop();
    }

    private void openInBrowser(Uri uri) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, uri));
        } catch (ActivityNotFoundException ignored) {
            android.widget.Toast.makeText(this, R.string.anamp_no_browser, android.widget.Toast.LENGTH_SHORT).show();
        }
    }
}
