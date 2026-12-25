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
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.doOnLayout
import nl.mattix.alpaca.state.OnlineBackend
import nl.mattix.alpaca.state.OnlineService

// No Android JavascriptInterface or credentials are exposed to a provider.
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun ProviderView(backend: OnlineBackend, token: Long, uri: String, modifier: Modifier) {
    val context = LocalContext.current
    val view = remember {
        require(backend.service == OnlineService.YANDEX && backend.service.address.matches(uri))
        val parts = uri.split(':')
        val origin = "https://${context.packageName}"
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
                    val html = yandexPage(parts[1], parts[2])
                    loadDataWithBaseURL("$origin/", html, "text/html", "UTF-8", null)
                }
            }
        }
    }
    AndroidView(factory = { view }, modifier = modifier.clipToBounds())
    DisposableEffect(view) {
        onDispose {
            if (token == backend.generation) backend.hide()
            view.stopLoading()
            view.onPause()
            view.destroy()
        }
    }
}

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
