package tv.mazaj.player

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.C as MC
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/** One ExoPlayer set up for IPTV: the person's buffer, IPTV-friendly TS parsing, decoder fallback. */
@OptIn(UnstableApi::class)
object PlayerFactory {
    /** The films stored on the TV (see [FilmStore]): their size, and a way to remove them all. */
    fun cacheSize(ctx: Context): Long = FilmStore.size(ctx)
    fun clearCache(ctx: Context) = FilmStore.clear(ctx)

    fun httpFactory() = androidx.media3.datasource.okhttp.OkHttpDataSource.Factory(client).setUserAgent(UA)

    /** [feed]: a film or episode played from the disk ([DiskPrefetch]); without it the player reads the network itself. */
    fun create(ctx: Context, prefs: Prefs, meter: DefaultBandwidthMeter? = null, quick: Boolean = false, vod: Boolean = false, feed: DiskPrefetch? = null): ExoPlayer {
        val ms = prefs.bufferSec * 1000
        // OkHttp instead of HttpURLConnection: this server answers OkHttp in half a second and the other client in 15.
        val http = httpFactory()
        if (meter != null) http.setTransferListener(meter)
        val disk = feed?.takeIf { !quick && it.ready }
        val load = DefaultLoadControl.Builder()
            .apply {
                // quick: for grabbing one frame, show it as soon as a quarter second is loaded.
                if (quick) setBufferDurationsMs(1_000, 2_000, 250, 500)
                // From the disk: half a minute to a minute in memory is plenty, the rest waits on the disk.
                else if (disk != null) setBufferDurationsMs(30_000, 60_000, 2_500, 5_000)
                // A channel shows its picture after one second of data (zapping is quicker); a film still waits 2.5 s.
                else setBufferDurationsMs(ms, max(ms * 2, 50_000), if (vod) 2_500 else 1_000, min(ms, 5_000))
            }
            // A long buffer is capped by memory (this TV has under 2 GB): beyond it the heap thrashes and playback stutters.
            .setTargetBufferBytes(minOf(Runtime.getRuntime().maxMemory() / 4, (if (disk != null) 64L else 96L) * 1024 * 1024).toInt())
            .setPrioritizeTimeOverSizeThresholds(quick)
            .build()
        val extractors = DefaultExtractorsFactory().setTsExtractorFlags(
            DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS,
        )
        val renderers = DefaultRenderersFactory(ctx).setEnableDecoderFallback(true)
        val player = ExoPlayer.Builder(ctx, renderers)
            .setLoadControl(load)
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(
                    if (disk != null) androidx.media3.datasource.DataSource.Factory { RoutingDataSource(DiskReadSource(disk), http.createDataSource()) } else http, extractors,
                ),
            )
            .apply { if (meter != null) setBandwidthMeter(meter) }
            .build()
        // Dolby Atmos (E-AC3 JOC) first, then Dolby Digital+ / Digital, when a film offers several audio tracks.
        if (prefs.preferDolby && !quick) {
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setPreferredAudioMimeTypes(MimeTypes.AUDIO_E_AC3_JOC, MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_AC3)
                .build()
        }
        return player
    }

    val client: okhttp3.OkHttpClient by lazy {
        Http.client.newBuilder()
            .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }

    private val warmed = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    fun clearWarmed() { warmed.clear() }

    /**
     * The server takes ~15 s to answer the FIRST request for a film (it fetches the file); after that every request is
     * instant. So one byte is asked for in the background as soon as a title is on screen, and by the time Play is
     * pressed the file is ready. Costs nothing: the connection closes at once.
     */
    fun warm(url: String) {
        if (url.isBlank() || !warmed.add(url)) return
        if (warmed.size > 200) warmed.clear()
        Thread {
            val t = System.currentTimeMillis()
            runCatching {
                client.newBuilder().readTimeout(60, java.util.concurrent.TimeUnit.SECONDS).build().newCall(
                    okhttp3.Request.Builder().url(url).header("User-Agent", UA).header("Range", "bytes=0-0").build(),
                ).execute().close()
                android.util.Log.i("Moky", "warm-up done in ${System.currentTimeMillis() - t}ms")
            }.onFailure { warmed.remove(url); android.util.Log.w("Moky", "warm-up failed: ${it.javaClass.simpleName}") }
        }.apply { isDaemon = true; start() }
    }

    fun item(url: String): MediaItem = MediaItem.Builder().setUri(url)
        .apply { if (url.endsWith(".m3u8", ignoreCase = true)) setMimeType(MimeTypes.APPLICATION_M3U8) }
        .build()
}

/** Routes HLS playlists/segments to HTTP and progressive films/episodes to [DiskReadSource]. */
@OptIn(UnstableApi::class)
private class RoutingDataSource(
    private val disk: DiskReadSource,
    private val http: androidx.media3.datasource.DataSource,
) : androidx.media3.datasource.DataSource {
    private var active: androidx.media3.datasource.DataSource? = null

    override fun addTransferListener(transferListener: androidx.media3.datasource.TransferListener) {
        disk.addTransferListener(transferListener)
        http.addTransferListener(transferListener)
    }

    override fun open(dataSpec: androidx.media3.datasource.DataSpec): Long {
        val u = dataSpec.uri.toString().lowercase()
        val useHttp = u.contains(".m3u8") || u.endsWith(".ts")
        val src = if (useHttp) http else disk
        active = src
        return src.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        active?.read(buffer, offset, length) ?: MC.RESULT_END_OF_INPUT

    override fun getUri(): android.net.Uri? = active?.uri

    override fun close() {
        active?.close()
        active = null
    }
}

class PlayerActivity : BaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!requireAccount()) return
        val m = Nav.mediaOrNull(intent)
        if (m == null) { finish(); return }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (android.os.Build.VERSION.SDK_INT >= 26) window.colorMode = android.content.pm.ActivityInfo.COLOR_MODE_HDR
        val resume = intent.getBooleanExtra("resume", false)
        android.util.Log.i("Moky", "play ${m.kind} ${m.id} ${m.ext} '${m.name}'")
        setContent { MokyTheme { PlayerScreen(this, m, resume) } }
    }
}

private enum class Panel { NONE, AUDIO, SUBS, ASPECT, SPEED, CHANNELS, EPISODES }

private data class Opt(val label: String, val selected: Boolean, val apply: () -> Unit)

@OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(act: Activity, start: Media, resumeFirst: Boolean) {
    val prefs = remember { Prefs(act) }
    val scope = rememberCoroutineScope()
    var unlocked by remember { mutableStateOf(!prefs.locked || start.kind == Kind.LIVE || Nav.isAllowed(start.key)) }
    if (!unlocked) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            PinDialog(
                tr("المحتوى محمي برمز PIN", "Protected by parental PIN"),
                prefs.pin,
                onDismiss = { act.finish() },
            ) {
                Nav.markAllowed(start.key)
                unlocked = true
            }
        }
        return
    }
    val meter = remember { DefaultBandwidthMeter.Builder(act).build() }
    val vod = start.kind == Kind.MOVIE || start.kind == Kind.EPISODE
    // A film or episode is downloaded onto the disk over one connection and played from there (not for HLS).
    val prefetch = remember { if (vod) DiskPrefetch(act, meter) else null }
    val player = remember { PlayerFactory.create(act, prefs, meter, vod = vod, feed = prefetch) }
    var retryJob by remember { mutableStateOf<Job?>(null) }
    DisposableEffect(Unit) { onDispose { retryJob?.cancel(); prefetch?.release() } }
    var media by remember { mutableStateOf(start) }
    val live = media.kind == Kind.LIVE
    var queue by remember { mutableStateOf(Repo.playQueue.takeIf { q -> q.any { it.key == start.key } } ?: listOf(start)) }
    var overlay by remember { mutableStateOf(true) }
    var fromStart by remember { mutableStateOf(true) }
    var panel by remember { mutableStateOf(Panel.NONE) }
    var lastKey by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var pos by remember { mutableLongStateOf(0L) }
    var dur by remember { mutableLongStateOf(0L) }
    var buffered by remember { mutableLongStateOf(0L) }
    // What is stored on the disk beyond the memory buffer (ms of picture): shown on the bar with it, like YouTube.
    var diskAheadMs by remember { mutableLongStateOf(0L) }
    var playing by remember { mutableStateOf(true) }
    var status by remember { mutableStateOf<String?>(null) }
    var statusTransient by remember { mutableStateOf(false) }
    var loadingNote by remember { mutableStateOf<String?>(null) }
    var retries by remember { mutableIntStateOf(0) }
    var aspect by remember { mutableIntStateOf(prefs.aspect) }
    var speed by remember { mutableStateOf(1f) }
    var epg by remember { mutableStateOf<List<Epg>>(emptyList()) }
    var techSegs by remember { mutableStateOf(emptyList<Pair<String, Color>>()) }
    var resTag by remember { mutableStateOf("") }
    var badges by remember { mutableStateOf(emptyList<String>()) }
    var pausedInBackground by remember { mutableStateOf(false) }
    val root = remember { FocusRequester() }
    val playBtn = remember { FocusRequester() }
    val seekFocus = remember { FocusRequester() }
    var hint by remember { mutableStateOf("") }

    LaunchedEffect(status, statusTransient) {
        if (status != null && statusTransient) {
            delay(2_500)
            status = null
            statusTransient = false
        }
    }

    fun startMedia(m: Media, resume: Boolean) {
        retryJob?.cancel()
        retryJob = null
        fromStart = !(resume && prefs.position(m) > 0)
        media = m
        retries = 0
        status = null
        statusTransient = false
        epg = emptyList()
        player.setMediaItem(PlayerFactory.item(Repo.url(m, prefs)))
        if (resume) prefs.position(m).takeIf { it > 0 }?.let { player.seekTo(it) }
        player.prepare()
        player.playWhenReady = true
        if (m.kind == Kind.LIVE) prefs.addRecentLive(m)
    }

    fun save() {
        if (media.kind == Kind.LIVE) return
        val d = player.duration
        if (d > 0) {
            prefs.savePosition(media, player.currentPosition, d)
            WatchNext.update(act, media, player.currentPosition, d, prefs.locked)
        }
    }

    val index = queue.indexOfFirst { it.key == media.key }
    val next = if (!live && index >= 0) queue.getOrNull(index + 1) else null

    fun zap(step: Int) {
        if (queue.size < 2) return
        val i = ((if (index < 0) 0 else index) + step + queue.size) % queue.size
        startMedia(queue[i], false)
        overlay = true
        lastKey = System.currentTimeMillis()
    }

    fun seek(by: Long) {
        val d = player.duration
        val target = if (d > 0) (player.currentPosition + by).coerceIn(0, d) else (player.currentPosition + by).coerceAtLeast(0)
        player.seekTo(target)
        overlay = true
        lastKey = System.currentTimeMillis()
    }

    // First start, and the episode list for a series opened from «continue watching».
    LaunchedEffect(Unit) {
        startMedia(start, resumeFirst)
        if (start.kind == Kind.EPISODE && queue.none { it.key == start.key } || (start.kind == Kind.EPISODE && queue.size < 2)) {
            runCatching {
                withContext(Dispatchers.IO) {
                    Repo.api.seriesDetails(Media(Kind.SERIES, start.seriesId, start.seriesName))
                }
            }.getOrNull()?.let { d -> queue = d.seasons.flatMap { it.episodes }.ifEmpty { queue } }
        }
    }

    // The next episode is warmed up a minute into this one, so "next" and auto-play start at once.
    LaunchedEffect(next?.key) {
        val n = next ?: return@LaunchedEffect
        if (n.kind != Kind.EPISODE) return@LaunchedEffect
        delay(60_000)
        PlayerFactory.warm(Repo.url(n, prefs))
    }

    // Listener: reconnects, auto next episode, stream info.
    DisposableEffect(player) {
        val l = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                android.util.Log.i("Moky", "state=$state kind=${media.kind} ext=${media.ext} dur=${player.duration} pos=${player.currentPosition} seekable=${player.isCurrentMediaItemSeekable}")
                if (state == Player.STATE_READY) {
                    retries = 0
                    status = null
                }
                if (state == Player.STATE_ENDED && media.kind != Kind.LIVE && player.mediaItemCount > 0 && player.duration > 0) {
                    prefetch?.drop()
                    prefs.savePosition(media, player.duration, player.duration)
                    WatchNext.update(act, media, player.duration, player.duration, prefs.locked)
                    val i = queue.indexOfFirst { it.key == media.key }
                    val n = queue.getOrNull(i + 1)
                    if (n != null && prefs.autoNext && media.kind == Kind.EPISODE) {
                        Nav.markAllowed(n.key)
                        startMedia(n, true)
                    } else act.finish()
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
            }

            override fun onPlayerError(error: PlaybackException) {
                android.util.Log.w("Moky", "error ${error.errorCodeName}", error)
                val manyHosts = runCatching { Repo.api.hosts.size > 1 }.getOrDefault(false)
                val maxRetries = if (prefetch?.failed == true && !manyHosts) 2 else 6
                if (retries >= maxRetries) {
                    statusTransient = false
                    status = tr(
                        "تعذر التشغيل (${error.errorCodeName}). جرّب قناة ثانية أو غيّر صيغة البث من الإعدادات.",
                        "Playback failed (${error.errorCodeName}). Try another channel or switch the stream format in Settings.",
                    )
                    return
                }
                retries++
                statusTransient = false
                status = tr("جاري إعادة الاتصال… ($retries)", "Reconnecting… ($retries)")
                val at = player.currentPosition
                val failedKey = media.key
                val delayMs = 1_500L * retries
                retryJob?.cancel()
                val downloadFailed = prefetch?.failed == true
                retryJob = scope.launch {
                    delay(delayMs)
                    if (act.isFinishing || media.key != failedKey) return@launch
                    // From the second failure (or when the film download gave up), check the host and move to another that works.
                    if (manyHosts && (retries >= 2 || downloadFailed)) {
                        val before = Repo.api.base
                        val now = withContext(Dispatchers.IO) { Repo.api.pickWorking() }
                        if (act.isFinishing || media.key != failedKey) return@launch
                        if (now != null && now != before) {
                            val n = Repo.api.hosts.indexOf(now) + 1
                            statusTransient = true
                            status = tr("تم التحويل للسيرفر رقم $n", "Switched to server $n")
                            player.setMediaItem(PlayerFactory.item(Repo.url(media, prefs)))
                            if (media.kind != Kind.LIVE) player.seekTo(at)
                            player.prepare()
                            player.play()
                            return@launch
                        }
                    }
                    if (media.kind == Kind.LIVE || error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) player.seekToDefaultPosition()
                    else player.seekTo(at)
                    player.prepare()
                    player.play()
                }
            }
        }
        player.addListener(l)
        onDispose {
            retryJob?.cancel()
            player.removeListener(l)
        }
    }

    // Pause in the background, stop disk download, save the position, release on exit.
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_STOP -> { save(); retryJob?.cancel(); player.playWhenReady = false; prefetch?.hold(); pausedInBackground = true }
                Lifecycle.Event.ON_START -> if (pausedInBackground && player.mediaItemCount > 0) {
                    pausedInBackground = false
                    if (media.kind == Kind.LIVE) player.seekToDefaultPosition()
                    prefetch?.resume()
                    player.prepare()
                    player.playWhenReady = true
                }
                else -> {}
            }
        }
        owner.lifecycle.addObserver(obs)
        onDispose {
            owner.lifecycle.removeObserver(obs)
            retryJob?.cancel()
            save()
            player.release()
        }
    }

    // Clock for the overlay: position, buffer, stream info, auto-hide, periodic save.
    LaunchedEffect(Unit) {
        var n = 0
        while (true) {
            pos = player.currentPosition
            dur = player.duration.coerceAtLeast(0)
            buffered = (player.bufferedPosition - player.currentPosition).coerceAtLeast(0)
            val f = player.videoFormat
            val parts = mutableListOf<Pair<String, Color>>()
            val cRes = Color(0xFF4FC3F7); val cCodec = Color(0xFFFFB74D); val cAudio = Color(0xFF81C784)
            val cFps = Color(0xFFF48FB1); val cNet = Color(0xFFFFE082); val cBuf = Color(0xFFB39DDB)
            val tag = if (f == null || f.height <= 0) "" else when {
                f.height >= 2000 -> "4K"; f.height >= 1000 -> "FHD"; f.height >= 700 -> "HD"; else -> "SD"
            }
            if (tag != resTag) resTag = tag
            if (f != null && f.height > 0) parts += "${f.height}p" to cRes
            f?.sampleMimeType?.let { parts += it.substringAfter('/').uppercase().replace("AVC", "H.264").replace("HEVC", "H.265") to cCodec }
            if (f != null && f.frameRate > 0) parts += "${f.frameRate.toInt()}fps" to cFps
            val bl = mutableListOf<String>()
            // What the film really carries: HDR kind and audio kind, so Dolby Vision / HDR10 / Atmos are visible.
            f?.let { vf ->
                when {
                    vf.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION -> bl += "Dolby Vision"
                    vf.colorInfo?.colorTransfer == androidx.media3.common.C.COLOR_TRANSFER_ST2084 -> bl += "HDR10"
                    vf.colorInfo?.colorTransfer == androidx.media3.common.C.COLOR_TRANSFER_HLG -> bl += "HLG"
                }
            }
            when (player.audioFormat?.sampleMimeType) {
                MimeTypes.AUDIO_E_AC3_JOC -> bl += "Dolby Atmos"
                MimeTypes.AUDIO_E_AC3 -> bl += "Dolby Digital+"
                MimeTypes.AUDIO_AC3 -> bl += "Dolby Digital"
                MimeTypes.AUDIO_TRUEHD -> bl += "TrueHD"
                MimeTypes.AUDIO_DTS, MimeTypes.AUDIO_DTS_HD, MimeTypes.AUDIO_DTS_EXPRESS -> bl += "DTS"
            }
            player.audioFormat?.let { af ->
                val codec = (af.sampleMimeType ?: "").substringAfter('/').uppercase()
                    .replace("MP4A-LATM", "AAC").replace("MPEG4-GENERIC", "AAC").replace("MPEG", "MP3")
                    .replace("EAC3-JOC", "E-AC3 JOC").replace("EAC3", "E-AC3")
                val ch = when (af.channelCount) { 1 -> "1.0"; 2 -> "2.0"; 6 -> "5.1"; 8 -> "7.1"; in 3..Int.MAX_VALUE -> "${af.channelCount}ch"; else -> "" }
                parts += listOf(codec, ch).filter { it.isNotBlank() }.joinToString(" ") to cAudio
            }
            // A film from the disk: the speed is the download's own (the player reads the disk, not the network).
            val bw = if (prefetch?.ready == true) prefetch.rateBps else meter.bitrateEstimate
            if (bw > 0) parts += String.format(Locale.US, "%.1f Mbps", bw / 1e6) to cNet
            parts += "${tr("مخزن", "Buffer")} ${buffered / 1000}s" to cBuf
            // How much of the film is already on the disk in front of the picture.
            prefetch?.takeIf { it.length > 0 && dur > 0 }?.let { f ->
                val bytesPerMs = f.length.toDouble() / dur
                f.fileBytesPerSec = bytesPerMs * 1000
                val onDisk = f.aheadBytes()
                val aheadS = (onDisk / bytesPerMs / 1000).toLong()
                if (n % 60 == 0) android.util.Log.i("Moky", "disk: pos ${pos / 1000}s read ${f.playerPos shr 20} MB ahead ${onDisk shr 20} MB (${aheadS}s) len ${f.length shr 20} MB file ${(f.length * 8.0 / (dur / 1000.0) / 1e6).toInt()} Mbps net ${(bw / 1e6).toInt()} Mbps buffer ${buffered / 1000}s")
                (aheadS * 1000).let { if (it != diskAheadMs) diskAheadMs = it }
                parts += "${tr("على الهارد", "Disk")} ${if (aheadS >= 60) "${aheadS / 60}m" else "${aheadS}s"}" to cBuf
            }
            val note = prefetch?.takeIf { it.holdPct >= 0 && player.playbackState == Player.STATE_BUFFERING }?.let { f ->
                val eta = f.holdEtaSec.let { if (it >= 60) "${(it + 59) / 60} ${tr("د", "min")}" else "${it}s" }
                tr("النت أبطأ من الفيلم دلوقتي… بيخزن جزء على الهارد ويكمل من غير تقطيع (${f.holdPct}% · حوالي $eta)",
                    "The line is slower than this film right now… storing a part first so it plays on without stops (${f.holdPct}% · about $eta)")
            }
            if (note != loadingNote) loadingNote = note
            if (parts != techSegs) techSegs = parts
            if (bl != badges) badges = bl
            if (overlay && panel == Panel.NONE && playing && System.currentTimeMillis() - lastKey > 5_000) overlay = false
            if (++n % 20 == 0) save()
            delay(500)
        }
    }

    // EPG for live channels.
    LaunchedEffect(media.key) {
        if (media.kind == Kind.LIVE) {
            epg = runCatching { withContext(Dispatchers.IO) { Repo.api.epg(media.id, false) } }.getOrDefault(emptyList())
            // Nothing from the short guide: use the full XMLTV guide (also matches the HD / FHD / 4K copy of a channel by name).
            if (epg.isEmpty()) {
                runCatching { Xmltv.load(act) }
                epg = Xmltv.forChannel(media)
            }
        }
    }

    // Focus: the play button when the overlay shows, the root otherwise.
    LaunchedEffect(overlay, panel) {
        delay(80)
        runCatching {
            if (overlay && panel == Panel.NONE) (if (media.kind == Kind.LIVE) playBtn else seekFocus).requestFocus()
            else if (!overlay) root.requestFocus()
        }
    }

    // Back closes an open panel, then hides the controls; with nothing on screen it leaves the player.
    // (Normally handled in the root's key handler below; this covers a Back that reaches the activity.)
    BackHandler(enabled = panel != Panel.NONE || overlay) {
        if (panel != Panel.NONE) panel = Panel.NONE else overlay = false
    }

    fun options(type: Int): List<Opt> {
        val out = mutableListOf<Opt>()
        if (type == MC.TRACK_TYPE_TEXT) {
            val off = player.trackSelectionParameters.disabledTrackTypes.contains(MC.TRACK_TYPE_TEXT)
            out += Opt(tr("إيقاف الترجمة", "Off"), off) {
                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(MC.TRACK_TYPE_TEXT, true).build()
            }
        }
        player.currentTracks.groups.filter { it.type == type }.forEach { g ->
            for (i in 0 until g.length) {
                if (!g.isTrackSupported(i)) continue
                val f = g.getTrackFormat(i)
                val lang = f.language?.let { Locale(it).getDisplayLanguage(Locale(if (Lang.ar) "ar" else "en")) }.orEmpty()
                val label = listOfNotNull(
                    f.label?.takeIf { it.isNotBlank() }, lang.takeIf { it.isNotBlank() && it != "und" },
                    if (type == MC.TRACK_TYPE_AUDIO && f.channelCount > 0) "${f.channelCount}ch" else null,
                ).distinct().joinToString(" · ").ifBlank { "${tr("مسار", "Track")} ${out.size + 1}" }
                out += Opt(label, g.isTrackSelected(i)) {
                    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(type, false)
                        .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i))
                        .build()
                }
            }
        }
        return out
    }

    // Skip intro: in the first four minutes of an episode, OK jumps ahead by the length set in Settings.
    // Only when the title started from the beginning (resuming a film mid-way never offers it), if switched on in Settings.
    val canSkip = prefs.skipIntro && fromStart && (media.kind == Kind.EPISODE || media.kind == Kind.MOVIE) && !live &&
        panel == Panel.NONE && pos in 3_000L..240_000L && dur > 600_000L
    fun skipIntro() {
        val to = minOf(pos + prefs.introSec * 1000L, dur - 5_000L)
        player.seekTo(to)
        statusTransient = true
        status = tr("تم تخطي المقدمة", "Intro skipped")
    }

    Box(
        Modifier.fillMaxSize().background(Color.Black)
            .focusRequester(root).focusable()
            .onPreviewKeyEvent { e ->
                lastKey = System.currentTimeMillis()
                // Back is handled here, before Compose's focus system (which otherwise swallows the first press to
                // clear focus): it closes a panel, then hides the controls, then leaves the player.
                if (e.key == Key.Back) {
                    if (e.type == KeyEventType.KeyUp) when {
                        panel != Panel.NONE -> panel = Panel.NONE
                        overlay -> overlay = false
                        else -> act.finish()
                    }
                    return@onPreviewKeyEvent true
                }
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val code = e.nativeKeyEvent.keyCode
                if (code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
                    if (player.isPlaying) player.pause() else player.play(); overlay = true; return@onPreviewKeyEvent true
                }
                if (live && (code == KeyEvent.KEYCODE_CHANNEL_UP || code == KeyEvent.KEYCODE_CHANNEL_DOWN)) {
                    zap(if (code == KeyEvent.KEYCODE_CHANNEL_UP) -1 else 1); return@onPreviewKeyEvent true
                }
                if (canSkip && !overlay && (e.key == Key.DirectionCenter || e.key == Key.Enter || e.key == Key.NumPadEnter)) {
                    skipIntro(); return@onPreviewKeyEvent true
                }
                if (overlay || panel != Panel.NONE) return@onPreviewKeyEvent false
                when (e.key) {
                    // Live, like LiveWave: Left / Right flip channels, Up / Down open the list, OK shows the controls.
                    Key.DirectionUp -> if (live) panel = Panel.CHANNELS else overlay = true
                    Key.DirectionDown -> if (live) panel = Panel.CHANNELS else overlay = true
                    Key.DirectionLeft -> if (live) zap(-1) else seek(-10_000)
                    Key.DirectionRight -> if (live) zap(1) else seek(10_000)
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> overlay = true
                    else -> return@onPreviewKeyEvent false
                }
                true
            },
    ) {
        // The picture: its frame is sized, not scaled, so zoom and crop work with the TV's hardware video layer.
        // Subtitles are drawn by a separate layer, so zooming the picture never pushes them off screen.
        var subs by remember { mutableStateOf<androidx.media3.ui.SubtitleView?>(null) }
        DisposableEffect(player) {
            val l = object : Player.Listener {
                override fun onCues(cueGroup: androidx.media3.common.text.CueGroup) { subs?.setCues(cueGroup.cues) }
            }
            player.addListener(l)
            onDispose { player.removeListener(l) }
        }
        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            val w = maxWidth
            val h = maxHeight
            val k = when (aspect) { 3 -> 1.15f; 4 -> 1.30f; 5 -> 1.344f; else -> 1f }
            val frameW = when (aspect) { 6 -> h * (16f / 9f); 7 -> h * (4f / 3f); else -> w * k }
            val frameH = if (aspect >= 6) h else h * k
            AndroidView(
                factory = { c ->
                    PlayerView(c).apply {
                        useController = false
                        this.player = player
                        setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS)
                        subtitleView?.visibility = android.view.View.GONE
                    }
                },
                update = {
                    it.resizeMode = when (aspect) {
                        1, 6, 7 -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                        2 -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                        else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                    }
                },
                modifier = Modifier.requiredSize(frameW, frameH),
            )
        }
        AndroidView(
            factory = { c ->
                androidx.media3.ui.SubtitleView(c).apply {
                    setStyle(
                        CaptionStyleCompat(
                            android.graphics.Color.WHITE, 0x99000000.toInt(), android.graphics.Color.TRANSPARENT,
                            CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW, android.graphics.Color.BLACK, null,
                        ),
                    )
                    setFractionalTextSize(when (prefs.subSize) { 0 -> 0.045f; 2 -> 0.075f; else -> 0.058f })
                    setBottomPaddingFraction(0.12f)
                    subs = this
                }
            },
            modifier = Modifier.fillMaxSize(),
        )

        AnimatedVisibility(canSkip && !overlay, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.BottomEnd)) {
            Box(
                Modifier.padding(end = 56.dp, bottom = 64.dp).clip(RoundedCornerShape(10.dp))
                    .background(Color(0xE6FFFFFF)).padding(horizontal = 22.dp, vertical = 12.dp),
            ) { Text("OK  ▶  " + tr("تخطي المقدمة", "Skip intro"), color = Color.Black, fontSize = 18.sp, fontWeight = FontWeight.Bold) }
        }

        status?.let {
            Box(
                Modifier.align(Alignment.TopCenter).padding(top = 40.dp).clip(RoundedCornerShape(10.dp))
                    .background(Color(0xCC000000)).padding(horizontal = 20.dp, vertical = 12.dp),
            ) { Text(it, color = Color.White, fontSize = 18.sp) }
        }

        loadingNote?.let {
            Box(
                Modifier.align(Alignment.Center).padding(top = 150.dp).clip(RoundedCornerShape(10.dp))
                    .background(Color(0xCC000000)).padding(horizontal = 20.dp, vertical = 12.dp),
            ) { Text(it, color = Color.White, fontSize = 18.sp) }
        }

        // Controls: shown and hidden at once (no fade: fading a full-screen layer over video is what made the
        // weak TV stutter), a slim title bar on top and one compact bar at the bottom, like the light IPTV players.
        if (overlay) {
            Box(Modifier.fillMaxSize()) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    // Top: back arrow and title on the left, the clock on the right.
                    Row(
                        Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color(0xAA000000), Color.Transparent)))
                            .padding(start = 36.dp, end = 44.dp, top = 22.dp, bottom = 30.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("←", color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Bold)
                        Gap(w = 14.dp)
                        if (live && media.image != null) {
                            AsyncImage(media.image, null, contentScale = ContentScale.Fit, modifier = Modifier.size(44.dp).padding(end = 10.dp))
                        }
                        // Title with the stream info right under it (picture, codec, sound, speed), like LiveWave's bar.
                        Column(Modifier.weight(1f)) {
                            Text(
                                when (media.kind) {
                                    Kind.EPISODE -> "${media.seriesName}  ·  S${media.season} E${media.episode}"
                                    Kind.LIVE -> "${if (index >= 0) "${index + 1}.  " else ""}${media.name}"
                                    else -> media.name
                                },
                                color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                        // Right side: clock and LIVE, then the stream info (picture, codec, sound, speed) in colour.
                        Column(horizontalAlignment = Alignment.End) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                if (live) Text(tr("مباشر", "LIVE"), color = Color(0xFFFF4D5E), fontSize = 15.sp, fontWeight = FontWeight.Bold)
                                Text(hm(System.currentTimeMillis()), color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                            }
                            Gap(h = 4.dp)
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                badges.forEach { FormatBadge(it) }
                                if (resTag.isNotEmpty()) {
                                    Text(
                                        resTag, color = Color(0xFF4FC3F7), fontSize = 14.sp, fontWeight = FontWeight.ExtraBold,
                                        modifier = Modifier.border(1.5.dp, Color(0xFF4FC3F7), RoundedCornerShape(5.dp)).padding(horizontal = 6.dp, vertical = 1.dp),
                                    )
                                }
                                techSegs.forEachIndexed { i, (t, c) ->
                                    if (i > 0) Text("•", color = Color(0xFF6B6B78), fontSize = 16.sp)
                                    Text(t, color = c, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                }
                            }
                        }
                    }
                    // Bottom: the timeline (or the guide for a channel), then one row of small icons around a big play button.
                    Column(
                        Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                            .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xB3000000), Color(0xE6000000))))
                            .padding(start = 44.dp, end = 44.dp, top = 36.dp, bottom = 18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        if (!live) {
                            SeekBar(pos, dur, buffered + diskAheadMs, Modifier.focusRequester(seekFocus), onFocus = { hint = "" }, onSeek = { seek(it) }) {
                                if (player.isPlaying) player.pause() else player.play()
                            }
                            Gap(h = 6.dp)
                        } else {
                            val now = System.currentTimeMillis()
                            val cur = epg.firstOrNull { now in it.start until it.end }
                            val nxt = epg.firstOrNull { it.start >= (cur?.end ?: now) }
                            Column(Modifier.fillMaxWidth()) {
                                if (cur != null) {
                                    Text("${hm(cur.start)} / ${hm(cur.end)}  -  ${cur.title}", color = Color.White, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Box(Modifier.fillMaxWidth().padding(vertical = 6.dp)) { ProgressLine(cur.progress()) }
                                }
                                if (nxt != null) Text("${hm(nxt.start)} / ${hm(nxt.end)}  -  ${nxt.title}", color = Color(0xFFB0B0B8), fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (cur == null && nxt == null) Text(tr("لا يوجد دليل برامج", "No guide data"), color = Color(0xFFB0B0B8), fontSize = 15.sp)
                            }
                            Gap(h = 6.dp)
                        }
                        Text(hint.ifEmpty { " " }, color = Color(0xFFD0D0D8), fontSize = 14.sp, maxLines = 1)
                        Gap(h = 4.dp)
                        val prev = if (!live && index > 0) queue.getOrNull(index - 1) else null
                        val h: (String) -> Unit = { hint = it }
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (!live) {
                                if (media.kind == Kind.EPISODE && queue.size > 1) IconBtn(R.drawable.ic_series, tr("الحلقات", "Episodes"), h) { panel = Panel.EPISODES }
                                IconBtn(R.drawable.ic_audio, tr("الصوت", "Audio"), h) { panel = Panel.AUDIO }
                                IconBtn(R.drawable.ic_cc, tr("الترجمة", "Subtitles"), h) { panel = Panel.SUBS }
                                if (prev != null) IconBtn(R.drawable.ic_prev, tr("الحلقة السابقة", "Previous episode"), h) { save(); startMedia(prev, true) }
                                IconBtn(R.drawable.ic_replay, tr("رجوع ١٠ ثواني", "Back 10 s"), h, badge = "10") { seek(-10_000) }
                                IconBtn(
                                    if (playing) R.drawable.ic_pause else R.drawable.ic_play,
                                    if (playing) tr("إيقاف مؤقت", "Pause") else tr("تشغيل", "Play"), h, big = true,
                                    modifier = Modifier.focusRequester(playBtn),
                                ) { if (player.isPlaying) player.pause() else player.play() }
                                IconBtn(R.drawable.ic_forward, tr("تقديم ١٠ ثواني", "Forward 10 s"), h, badge = "10") { seek(10_000) }
                                if (next != null) IconBtn(R.drawable.ic_next, tr("الحلقة التالية", "Next episode"), h) { save(); startMedia(next, true) }
                                IconBtn(R.drawable.ic_aspect, tr("أبعاد الصورة", "Aspect ratio"), h) { panel = Panel.ASPECT }
                                IconBtn(R.drawable.ic_speed, "${tr("السرعة", "Speed")} ${speed}x", h) { panel = Panel.SPEED }
                            } else {
                                var fav by remember(media.key) { mutableStateOf(prefs.isFav(media)) }
                                IconBtn(
                                    if (fav) R.drawable.ic_heart else R.drawable.ic_heart_o,
                                    if (fav) tr("في المفضلة", "In favorites") else tr("أضف للمفضلة", "Add to favorites"), h,
                                ) { fav = prefs.toggleFav(media) }
                                IconBtn(R.drawable.ic_audio, tr("الصوت", "Audio"), h) { panel = Panel.AUDIO }
                                IconBtn(R.drawable.ic_cc, tr("الترجمة", "Subtitles"), h) { panel = Panel.SUBS }
                                IconBtn(R.drawable.ic_prev, tr("القناة السابقة", "Previous channel"), h) { zap(-1) }
                                IconBtn(
                                    if (playing) R.drawable.ic_pause else R.drawable.ic_play,
                                    if (playing) tr("إيقاف مؤقت", "Pause") else tr("تشغيل", "Play"), h, big = true,
                                    modifier = Modifier.focusRequester(playBtn),
                                ) { if (player.isPlaying) player.pause() else player.play() }
                                IconBtn(R.drawable.ic_next, tr("القناة التالية", "Next channel"), h) { zap(1) }
                                IconBtn(R.drawable.ic_list, tr("القنوات", "Channels"), h) { panel = Panel.CHANNELS }
                                IconBtn(R.drawable.ic_aspect, tr("أبعاد الصورة", "Aspect ratio"), h) { panel = Panel.ASPECT }
                            }
                        }
                    }
                }
            }
        }

        // Side panels
        if (panel != Panel.NONE) {
            val opts: List<Opt> = when (panel) {
                Panel.AUDIO -> options(MC.TRACK_TYPE_AUDIO)
                Panel.SUBS -> options(MC.TRACK_TYPE_TEXT)
                Panel.ASPECT -> listOf(
                    tr("الأبعاد الأصلية", "Original (fit)"), tr("تمديد لملء الشاشة", "Stretch to fill"), tr("ملء مع قص الأطراف", "Fill and crop"),
                    tr("تكبير 115%", "Zoom 115%"), tr("تكبير 130%", "Zoom 130%"), tr("سينما سكوب (قص الشريط الأسود)", "Cinemascope (crop black bars)"),
                    tr("فرض 16:9", "Force 16:9"), tr("فرض 4:3", "Force 4:3"),
                )
                    .mapIndexed { i, s -> Opt(s, aspect == i) { aspect = i; prefs.aspect = i } }
                Panel.SPEED -> listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f).map { s ->
                    Opt("${s}x", speed == s) { speed = s; player.setPlaybackSpeed(s) }
                }
                Panel.CHANNELS -> queue.mapIndexed { i, ch -> Opt("${i + 1}.  ${ch.name}", ch.key == media.key) { startMedia(ch, false) } }
                Panel.EPISODES -> queue.map { e -> Opt("S${e.season} E${e.episode} · ${e.name}", e.key == media.key) { save(); startMedia(e, true) } }
                Panel.NONE -> emptyList()
            }
            SidePanel(
                when (panel) {
                    Panel.AUDIO -> tr("مسار الصوت", "Audio track"); Panel.SUBS -> tr("الترجمة", "Subtitles")
                    Panel.ASPECT -> tr("أبعاد الصورة", "Aspect ratio"); Panel.SPEED -> tr("سرعة التشغيل", "Playback speed")
                    Panel.CHANNELS -> tr("القنوات", "Channels"); Panel.EPISODES -> tr("الحلقات", "Episodes")
                    Panel.NONE -> ""
                },
                opts,
                logos = if (panel == Panel.CHANNELS) queue.map { it.image } else null,
                closeAfter = panel != Panel.CHANNELS,
                onClose = { panel = Panel.NONE },
            )
        }
    }
}

private fun hm(ms: Long) = SimpleDateFormat("h:mm a", Locale(if (Lang.ar) "ar" else "en")).format(Date(ms))

/** Round icon button; its name shows above the bar while it has focus. */
@Composable
private fun IconBtn(
    res: Int,
    label: String,
    onHint: (String) -> Unit,
    modifier: Modifier = Modifier,
    big: Boolean = false,
    badge: String? = null,
    onClick: () -> Unit,
) {
    // Small flat icons and one big white play button; no zoom on focus (a colour change is instant and free).
    val size = if (big) 66.dp else 46.dp
    Surface(
        onClick = onClick,
        modifier = modifier.size(size).onFocusChanged { if (it.isFocused) onHint(label) },
        shape = ClickableSurfaceDefaults.shape(CircleShape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (big) Color.White else Color.Transparent, contentColor = if (big) Color.Black else Color.White,
            focusedContainerColor = if (big) C.red else Color.White, focusedContentColor = if (big) Color.White else Color.Black,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            androidx.tv.material3.Icon(painterResource(res), label, modifier = Modifier.size(if (big) 34.dp else 24.dp))
            if (badge != null) Text(badge, fontSize = 9.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 4.dp))
        }
    }
}

/** Timeline with a dot: left/right seek 10 s (faster when held), OK plays/pauses; playback keeps its speed. */
@Composable
private fun SeekBar(
    pos: Long,
    dur: Long,
    buffered: Long,
    modifier: Modifier = Modifier,
    onFocus: () -> Unit,
    onSeek: (Long) -> Unit,
    onToggle: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(clock(pos), color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(96.dp))
        BoxWithConstraints(
            modifier.weight(1f).height(28.dp)
                .onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocus() }
                .onPreviewKeyEvent { e ->
                    if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    val r = e.nativeKeyEvent.repeatCount
                    val step = when { r > 12 -> 120_000L; r > 4 -> 30_000L; else -> 10_000L }
                    when (e.key) {
                        Key.DirectionLeft -> { onSeek(-step); true }
                        Key.DirectionRight -> { onSeek(step); true }
                        Key.DirectionCenter, Key.Enter -> { onToggle(); true }
                        else -> false
                    }
                }
                .focusable(),
            contentAlignment = Alignment.CenterStart,
        ) {
            val f = if (dur > 0) (pos.toFloat() / dur).coerceIn(0f, 1f) else 0f
            val b = if (dur > 0) ((pos + buffered).toFloat() / dur).coerceIn(0f, 1f) else 0f
            val h = if (focused) 6.dp else 4.dp
            Box(Modifier.fillMaxWidth().height(h).clip(RoundedCornerShape(3.dp)).background(Color(0x55FFFFFF)))
            Box(Modifier.fillMaxWidth(b).height(h).clip(RoundedCornerShape(3.dp)).background(Color(0x88FFFFFF)))
            Box(Modifier.fillMaxWidth(f).height(h).clip(RoundedCornerShape(3.dp)).background(C.red))
            val dot = if (focused) 24.dp else 14.dp
            Box(Modifier.offset(x = maxWidth * f - dot / 2).size(dot).clip(CircleShape).background(Color.White))
        }
        Text(
            if (dur > 0) clock(dur) else "", color = C.muted, fontSize = 17.sp,
            textAlign = androidx.compose.ui.text.style.TextAlign.End, modifier = Modifier.width(110.dp),
        )
    }
}

@Composable
private fun SidePanel(title: String, opts: List<Opt>, logos: List<String?>?, closeAfter: Boolean, onClose: () -> Unit) {
    val firstSel = opts.indexOfFirst { it.selected }.coerceAtLeast(0)
    val state = rememberLazyListState(initialFirstVisibleItemIndex = (firstSel - 3).coerceAtLeast(0))
    val focus = remember { FocusRequester() }
    LaunchedEffect(title) { delay(100); runCatching { focus.requestFocus() } }
    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier.align(Alignment.CenterEnd).width(420.dp).fillMaxHeight().background(Color(0xF0101015)).padding(vertical = 30.dp),
        ) {
            Text(title, color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 28.dp, vertical = 10.dp))
            if (opts.isEmpty()) Text(
                tr("لا توجد خيارات لهذا البث", "Nothing to choose for this stream"),
                color = C.muted, fontSize = 16.sp,
                modifier = Modifier.padding(28.dp).focusRequester(focus).focusable(),
            )
            LazyColumn(state = state, contentPadding = PaddingValues(horizontal = 16.dp)) {
                itemsIndexed(opts) { i, o ->
                    Surface(
                        onClick = { o.apply(); if (closeAfter) onClose() },
                        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp).then(if (i == firstSel) Modifier.focusRequester(focus) else Modifier),
                        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(10.dp)),
                        colors = ClickableSurfaceDefaults.colors(
                            containerColor = if (o.selected) C.red.copy(alpha = 0.8f) else Color.Transparent,
                            contentColor = Color.White, focusedContainerColor = Color.White, focusedContentColor = Color.Black,
                        ),
                        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.02f),
                    ) {
                        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            logos?.getOrNull(i)?.let {
                                AsyncImage(it, null, contentScale = ContentScale.Fit, modifier = Modifier.size(width = 52.dp, height = 32.dp).padding(end = 12.dp))
                            }
                            Text(o.label, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            if (o.selected) Text("✓", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}
