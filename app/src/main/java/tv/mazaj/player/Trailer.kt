package tv.mazaj.player

import android.annotation.SuppressLint
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay

/** A YouTube id from an id or a link; null when it is neither. */
fun youtubeId(s: String?): String? {
    val t = s?.trim().orEmpty()
    if (Regex("[\\w-]{11}").matches(t)) return t
    return Regex("(?:v=|be/|embed/)([\\w-]{11})").find(t)?.groupValues?.get(1)
}

/**
 * The title's official trailer, playing silently (or with sound, per the setting) behind the details page.
 * It runs YouTube's own embedded player in a WebView that never takes the remote's focus. [onPlaying] fires on the
 * first moving frame; [onFail] when the video can't be embedded or nothing plays within 9 seconds.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun TrailerLayer(id: String, sound: Boolean, variant: Int, modifier: Modifier = Modifier, onPlaying: () -> Unit, onFail: () -> Unit) {
    val safeId = remember(id) { youtubeId(id) ?: return@remember "" }
    if (safeId.isEmpty()) {
        LaunchedEffect(id) { onFail() }
        return
    }
    val playing = rememberUpdatedState(onPlaying)
    val failed = rememberUpdatedState(onFail)
    val startedPlaying = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
    val failedOnce = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
    val once = rememberUpdatedState<() -> Unit> { if (failedOnce.compareAndSet(false, true)) failed.value() }
    LaunchedEffect(safeId) {
        delay(9_000)
        if (!startedPlaying.get()) once.value()
    }
    AndroidView(
        modifier = modifier,
        factory = { c ->
            WebView(c).apply {
                val web = this
                isFocusable = false
                isFocusableInTouchMode = false
                isClickable = false
                setBackgroundColor(0)
                settings.javaScriptEnabled = true
                settings.mediaPlaybackRequiresUserGesture = false
                settings.domStorageEnabled = true
                webChromeClient = WebChromeClient()
                webViewClient = WebViewClient()
                addJavascriptInterface(object {
                    @JavascriptInterface fun playing() { startedPlaying.set(true); web.post { playing.value() } }
                    @JavascriptInterface fun error(code: Int) { android.util.Log.w("Moky", "trailer $safeId error $code"); web.post { once.value() } }
                    @JavascriptInterface fun state(code: Int) { android.util.Log.i("Moky", "trailer $safeId state $code") }
                }, "Moky")
                val html = """
                    <html><body style="margin:0;background:#000;overflow:hidden">
                    <div id="p" style="position:fixed;inset:0"></div>
                    <script src="https://www.youtube.com/iframe_api"></script>
                    <script>
                    function onYouTubeIframeAPIReady(){new YT.Player('p',{width:'100%',height:'100%',videoId:'$safeId',
                      ${if (variant == 0) "" else "host:'https://www.youtube-nocookie.com',"}playerVars:{origin:'${if (variant == 0) "https://moky.app" else "https://www.youtube-nocookie.com"}',autoplay:1,mute:1,controls:0,rel:0,modestbranding:1,playsinline:1,iv_load_policy:3,disablekb:1,fs:0,loop:1,playlist:'$safeId'},
                      events:{onReady:function(e){e.target.mute();e.target.playVideo();},
                              onStateChange:function(e){Moky.state(e.data);if(e.data==1){${if (sound) "e.target.unMute();" else ""}Moky.playing();}},
                              onError:function(e){Moky.error(e.data);}}});}
                    </script></body></html>
                """.trimIndent()
                loadDataWithBaseURL(if (variant == 0) "https://moky.app/" else "https://www.youtube-nocookie.com/", html, "text/html", "utf-8", null)
            }
        },
        onRelease = { w ->
            w.stopLoading()
            w.loadUrl("about:blank")
            w.removeJavascriptInterface("Moky")
            w.destroy()
        },
    )
}
