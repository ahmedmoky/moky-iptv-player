package tv.mazaj.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.Stream
import org.schabi.newpipe.extractor.stream.StreamInfo
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * A YouTube trailer's direct video (and audio) URLs, found with NewPipeExtractor, so the trailer plays in ExoPlayer
 * with the TV's hardware decoder instead of YouTube's web player in a WebView (far too heavy for a weak TV).
 * Video at most 720p H.264. When anything fails, [resolve] returns null and the page falls back to the WebView.
 * Note: this reads YouTube's streams outside its own player, which YouTube's terms don't allow, and it can break
 * whenever YouTube changes; keep the WebView fallback.
 */
@OptIn(UnstableApi::class)
object YtStream {
    /** [muxed] is a lower-quality stream with its own sound, used when sound is wanted and [audio] is missing. */
    data class Src(val video: String, val audio: String?, val muxed: String? = null, val hls: String? = null) {
        /** Can this source play with sound? Some videos come back with no audio stream at all. */
        val hasSound get() = audio != null || muxed != null || hls != null
    }

    private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0"
    private val http = Http.client.newBuilder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()
    @Volatile private var ready = false
    /** Stream URLs expire after a few hours: keep them 2 hours. */
    private val cache = ConcurrentHashMap<String, Pair<Long, Src>>()

    private object Dl : Downloader() {
        override fun execute(request: Request): Response {
            val data = request.dataToSend()
            val body = data?.toRequestBody() ?: if (request.httpMethod() == "POST") ByteArray(0).toRequestBody() else null
            val b = okhttp3.Request.Builder().url(request.url()).method(request.httpMethod(), body).header("User-Agent", UA)
            request.headers().forEach { (k, vs) -> b.removeHeader(k); vs.forEach { v -> b.addHeader(k, v) } }
            http.newCall(b.build()).execute().use { r ->
                if (r.code == 429) throw ReCaptchaException("reCaptcha challenge", request.url())
                return Response(r.code, r.message, r.headers.toMultimap(), r.body?.string(), r.request.url.toString())
            }
        }
    }

    private fun init() {
        if (ready) return
        synchronized(this) { if (!ready) { NewPipe.init(Dl); ready = true } }
    }

    suspend fun resolve(id: String): Src? = withContext(Dispatchers.IO) {
        cache[id]?.takeIf { System.currentTimeMillis() - it.first < 2 * 3600_000L }?.let { return@withContext it.second }
        val t0 = System.currentTimeMillis()
        runCatching {
            init()
            val info = StreamInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=$id")
            fun ok(s: Stream) = s.isUrl && s.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP
            val video = info.videoOnlyStreams
                .filter { ok(it) && it.format == MediaFormat.MPEG_4 && it.codec.orEmpty().startsWith("avc") && it.height in 1..720 }
                .maxByOrNull { it.height }
            val muxed = info.videoStreams.filter { ok(it) && it.format == MediaFormat.MPEG_4 }.maxByOrNull { it.height }
            // M4A (AAC) first: every TV decodes it; WebM Opus only when there is no M4A.
            val audio = info.audioStreams.filter { ok(it) && it.format == MediaFormat.M4A }.maxByOrNull { it.averageBitrate }
                ?: info.audioStreams.filter { ok(it) }.maxByOrNull { it.averageBitrate }
            val hls = info.hlsUrl?.takeIf { it.isNotBlank() }
            val src = when {
                video != null -> Src(video.content, audio?.content, muxed?.content, hls)
                muxed != null -> Src(muxed.content, null, muxed.content, hls)
                else -> null
            }
            android.util.Log.i(
                "Moky",
                "yt $id -> ${video?.height ?: muxed?.height}p, audio ${audio?.format}, hls ${hls != null} (${info.audioStreams.size} audio: " +
                    info.audioStreams.joinToString { "${it.format}/${it.deliveryMethod}" } + ") in ${System.currentTimeMillis() - t0} ms",
            )
            src?.also {
                if (cache.size > 100) cache.clear()
                cache[id] = System.currentTimeMillis() to it
            }
        }.onFailure { android.util.Log.w("Moky", "yt $id: $it") }.getOrNull()
    }

    fun player(ctx: Context): ExoPlayer = ExoPlayer.Builder(ctx).build().apply {
        // Plays once, like Netflix: the page then shows its picture again, and the episode frames (which wait while
        // a trailer plays) get made.
        repeatMode = Player.REPEAT_MODE_OFF
        volume = 0f
    }

    fun source(src: Src, sound: Boolean): MediaSource {
        val f = ProgressiveMediaSource.Factory(DefaultHttpDataSource.Factory().setUserAgent(UA).setAllowCrossProtocolRedirects(true))
        val v = f.createMediaSource(MediaItem.fromUri(src.video))
        return when {
            !sound -> v
            src.audio != null -> MergingMediaSource(v, f.createMediaSource(MediaItem.fromUri(src.audio)))
            src.muxed != null -> f.createMediaSource(MediaItem.fromUri(src.muxed))
            src.hls != null -> androidx.media3.exoplayer.hls.HlsMediaSource.Factory(DefaultHttpDataSource.Factory().setUserAgent(UA).setAllowCrossProtocolRedirects(true))
                .createMediaSource(MediaItem.fromUri(src.hls))
            else -> v
        }
    }
}
