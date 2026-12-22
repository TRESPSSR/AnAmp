// SPDX-License-Identifier: GPL-3.0-or-later
package nl.mattix.alpaca.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.doOnLayout
import kotlinx.coroutines.delay
import nl.mattix.alpaca.state.OnlineBackend
import nl.mattix.alpaca.state.OnlineService

// No Android JavascriptInterface or credentials are exposed to a provider. Poll only numeric state.
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun ProviderView(backend: OnlineBackend, token: Long, uri: String, modifier: Modifier) {
    val context = LocalContext.current
    val view = remember {
        require(backend.service.address.matches(uri))
        val parts = uri.split(':')
        val origin = "https://${context.packageName}"
        val youtube = backend.service == OnlineService.YOUTUBE
        val start = backend.state.value.positionMs / 1000.0
        val volume = backend.state.value.volumeFraction
        WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            settings.mediaPlaybackRequiresUserGesture = false
            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    if (!request.isForMainFrame) return false
                    if (request.hasGesture() && request.url.scheme == "https") {
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, request.url)) }
                    }
                    return true
                }
                override fun onReceivedError(view: WebView, req: WebResourceRequest, error: WebResourceError) {
                    if (req.isForMainFrame || req.url.host == "music.yandex.ru" && req.url.path == "/iframe/") {
                        backend.report(token, -2, 0)
                    }
                }
            }
            doOnLayout {
                if (token == backend.generation) {
                    val html = if (youtube) youtubePage(parts[1], origin, start, volume)
                        else yandexPage(parts[1], parts[2])
                    loadDataWithBaseURL("$origin/", html, "text/html", "UTF-8", null)
                }
            }
        }
    }
    AndroidView(factory = { view }, modifier = modifier.clipToBounds())
    DisposableEffect(view) {
        if (backend.service == OnlineService.YOUTUBE) {
            backend.command = { view.evaluateJavascript("window.amp && window.amp." + it, null) }
        }
        onDispose {
            if (token == backend.generation) backend.hide()
            view.stopLoading()
            view.onPause()
            view.destroy()
        }
    }
    LaunchedEffect(view) {
        if (backend.service != OnlineService.YOUTUBE) return@LaunchedEffect
        var attempts = 0
        while (token == backend.generation) {
            delay(500)
            view.evaluateJavascript("window.amp && window.amp.read()") { raw ->
                val fields = raw?.trim('[', ']')?.split(',')
                val status = fields?.firstOrNull()?.toIntOrNull()
                val ms = fields?.getOrNull(1)?.toLongOrNull() ?: 0L
                if (status != null) backend.report(token, status, ms)
                else if (++attempts == 32) backend.report(token, -2, 0)
            }
        }
    }
}

private fun youtubePage(id: String, origin: String, start: Double, volume: Float) = """
    <!doctype html><meta name="viewport" content="width=device-width,initial-scale=1">
    <style>body,html,#player{margin:0;position:fixed;inset:0;width:100%;height:100%;background:black;border:0}</style>
    <div id="player"></div><script>
    let p, failed=false;
    function onYouTubeIframeAPIReady(){
      p=new YT.Player('player',{width:innerWidth,height:innerHeight,videoId:'$id',
        playerVars:{origin:'$origin',playsinline:1,controls:1,fs:0,start:Math.floor($start)},
        events:{onReady:e=>{e.target.setSize(innerWidth,innerHeight); e.target.setVolume(100*$volume); e.target.playVideo()},
                onError:()=>failed=true}});
    }
    window.amp={play:()=>p?.playVideo(),pause:()=>p?.pauseVideo(),seek:t=>p?.seekTo(t,true),
      volume:v=>p?.setVolume(100*v),
      read:()=>failed?[-2,0]:p?.getPlayerState?[p.getPlayerState(),Math.round(p.getCurrentTime()*1000)]:null};
    window.addEventListener('resize',()=>p?.setSize?.(innerWidth,innerHeight));
    </script><script src="https://www.youtube.com/iframe_api"></script>
""".trimIndent()

// The Yandex widget owns playback and does not offer the YouTube frame's transport API.
private fun yandexPage(id: String, album: String) = """
    <!doctype html><meta name="viewport" content="width=device-width,initial-scale=1">
    <style>body,html,iframe{margin:0;width:100%;height:100%;border:0;background:#111}</style>
    <iframe title="Яндекс Музыка" allow="autoplay; encrypted-media"
      src="https://music.yandex.ru/iframe/#track/$id/$album"></iframe>
    <script>
    const frame=document.querySelector('iframe');
    function fit(){frame.style.height=innerHeight+'px';frame.style.width=innerWidth+'px'}
    fit();window.addEventListener('resize',fit);
    </script>
""".trimIndent()
