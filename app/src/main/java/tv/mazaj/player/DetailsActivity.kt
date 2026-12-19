package tv.mazaj.player

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock

class DetailsActivity : BaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!requireAccount()) return
        val m = Nav.mediaOrNull(intent)
        if (m == null) { finish(); return }
        setContent { MokyTheme { DetailsScreen(this, m) } }
    }
}

/**
 * A title's page, loaded ahead: when a poster keeps the focus for a moment its details (the provider's and TMDB's) are
 * fetched in the background, so pressing OK opens the page already filled in instead of "Loading details…" for 2-6 s.
 * Kept in memory only, for half an hour (new episodes show up after that).
 */
object Prefetch {
    private const val TTL = 30 * 60_000L
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)
    @Volatile private var pending: kotlinx.coroutines.Job? = null
    private val bases = object : android.util.LruCache<String, Pair<Long, kotlinx.coroutines.Deferred<Details>>>(40) {}
    private val full = object : android.util.LruCache<String, Pair<Long, Details>>(40) {}

    /** The finished page (provider + TMDB), if it was loaded ahead. */
    fun ready(m: Media): Details? = full.get(m.key)?.takeIf { System.currentTimeMillis() - it.first < TTL }?.second

    /** The provider's details: one shared request, so the page and the look-ahead never ask twice. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Synchronized
    fun base(m: Media): kotlinx.coroutines.Deferred<Details> {
        val now = System.currentTimeMillis()
        bases.get(m.key)?.let { (t, job) ->
            val failed = job.isCompleted && job.getCompletionExceptionOrNull() != null
            if (!job.isCancelled && !failed && now - t < TTL) return job
        }
        val job = scope.async { if (m.kind == Kind.SERIES) Repo.api.seriesDetails(m) else Repo.api.movieDetails(m) }
        bases.put(m.key, now to job)
        job.invokeOnCompletion { cause ->
            if (cause != null) synchronized(this@Prefetch) {
                if (bases.get(m.key)?.second === job) bases.remove(m.key)
            }
        }
        return job
    }

    fun put(m: Media, d: Details) { full.put(m.key, System.currentTimeMillis() to d) }

    @Synchronized
    fun clear() {
        pending?.cancel()
        pending = null
        bases.evictAll()
        full.evictAll()
    }

    @Volatile private var appCtx: android.content.Context? = null
    fun init(ctx: android.content.Context) { appCtx = ctx.applicationContext }

    /** A poster got the focus: after a short pause (so scrolling past does not fetch everything), load its page. */
    fun focus(m: Media) {
        if (m.kind != Kind.MOVIE && m.kind != Kind.SERIES) return
        pending?.cancel()
        if (ready(m) != null) return
        pending = scope.launch {
            delay(450)
            val b = runCatching { base(m).await() }.getOrNull() ?: return@launch
            val d = Tmdb.enrich(m, b)
            put(m, d)
            // The page's pictures onto the disk too, so they show the moment the page opens.
            appCtx?.let { c ->
                val loader = coil.Coil.imageLoader(c)
                d.backdrop?.let { u ->
                    loader.enqueue(
                        coil.request.ImageRequest.Builder(c).data(u).size(1280, 720)
                            .precision(coil.size.Precision.INEXACT)
                            .memoryCachePolicy(coil.request.CachePolicy.DISABLED).build(),
                    )
                }
                d.poster?.let { u ->
                    loader.enqueue(
                        coil.request.ImageRequest.Builder(c).data(u).size(342, 513)
                            .precision(coil.size.Precision.INEXACT)
                            .memoryCachePolicy(coil.request.CachePolicy.DISABLED).build(),
                    )
                }
            }
        }
    }
}

fun openTrailer(a: Activity, id: String) {
    val url = if (id.startsWith("http")) id else "https://www.youtube.com/watch?v=$id"
    runCatching { a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        .onFailure { toast(a, tr("ما فيه تطبيق يوتيوب على التلفزيون", "No YouTube app on this TV")) }
}

/** Opens [m] in VLC, or else in the TV's chooser. False when no outside video player is installed. */
fun openExternal(a: Activity, m: Media): Boolean {
    val url = Repo.url(m, Prefs(a))
    val i = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(url), "video/*").putExtra("title", m.name)
    val vlc = Intent(i).setPackage("org.videolan.vlc")
    val pm = a.packageManager
    return when {
        vlc.resolveActivity(pm) != null -> runCatching { a.startActivity(vlc) }.isSuccess
        i.resolveActivity(pm) != null -> runCatching { a.startActivity(Intent.createChooser(i, m.name)) }.isSuccess
        else -> false
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DetailsScreen(act: Activity, m: Media) {
    val prefs = remember { Prefs(act) }
    var d by remember { mutableStateOf<Details?>(null) }
    var failed by remember { mutableStateOf(false) }
    // The pictures come from TMDB: the provider's own are not shown first and swapped later. They are used only
    // when TMDB is off, has no match, or did not answer.
    var tmdbDone by remember { mutableStateOf(!Tmdb.enabled) }
    var fav by remember { mutableStateOf(prefs.isFav(m)) }
    var season by remember { mutableIntStateOf(0) }
    var focusedEp by remember { mutableStateOf<Media?>(null) }
    var resumeTick by remember { mutableIntStateOf(0) }
    var person by remember { mutableStateOf<String?>(null) }
    /** Which part of the page holds the focus: it stays bright, the rest dims (like Netflix). */
    var area by remember { mutableStateOf("buttons") }
    var immersive by remember { mutableStateOf(false) }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val uiScope = androidx.compose.runtime.rememberCoroutineScope()
    val playFocus = remember { FocusRequester() }
    var castOpen by remember { mutableStateOf(false) }
    var similarOpen by remember { mutableStateOf(false) }
    // While the trailer plays the seasons and episodes fade out; pressing down brings them back.
    val hideA by androidx.compose.animation.core.animateFloatAsState(if (immersive) 0f else 1f, androidx.compose.animation.core.tween(600), label = "hide")
    var trailerShow by remember { mutableStateOf(false) }
    var trailerPlaying by remember { mutableStateOf(false) }
    var trailerTry by remember { mutableIntStateOf(0) }
    var clipPlaying by remember { mutableStateOf(false) }
    var screenOn by remember { mutableStateOf(true) }
    // The title block rises to the top-left while the trailer plays, so the picture is clear.
    val headMin = 430.dp // fixed: animating it re-laid the whole page every frame while the trailer started
    val headTop = 28.dp
    fun Modifier.zone(name: String) = this
        // One press of Up from the cast or "More like this" goes straight back to the top: the title and the buttons.
        .onPreviewKeyEvent { e ->
            if ((name == "cast" || name == "similar") && e.type == androidx.compose.ui.input.key.KeyEventType.KeyDown && e.key == androidx.compose.ui.input.key.Key.DirectionUp) {
                uiScope.launch { listState.scrollToItem(0); runCatching { playFocus.requestFocus() } }
                true
            } else false
        }
        .onFocusChanged { if (it.hasFocus) area = name }
        .alpha((if (area == name) 1f else 0.45f) * (if (name == "seasons" || name == "episodes" || name == "cast" || name == "similar") hideA else 1f))
    var previewKey by remember { mutableStateOf<String?>(null) }
    val preview = remember { lazy { PlayerFactory.create(act, prefs, quick = true).apply { volume = 0f; repeatMode = androidx.media3.common.Player.REPEAT_MODE_ONE } } }
    val thumbs = remember { androidx.compose.runtime.mutableStateMapOf<String, String>() }
    LaunchedEffect(focusedEp?.key) {
        previewKey = null
        if (preview.isInitialized()) preview.value.stop()
        val e = focusedEp ?: return@LaunchedEffect
        delay(1600)
        Conn.lock.lock()
        try {
            val p = preview.value
            p.setMediaItem(PlayerFactory.item(Repo.url(e, prefs)))
            p.seekTo(if (e.durationSec > 0) e.durationSec * 1000L / 4 else 240_000L)
            p.prepare()
            p.playWhenReady = true
            previewKey = e.key
            kotlinx.coroutines.awaitCancellation()
        } finally {
            if (preview.isInitialized()) preview.value.stop()
            Conn.lock.unlock()
        }
    }
    val grabber = remember {
        lazy {
            PlayerFactory.create(act, prefs, quick = true).apply {
                volume = 0f
                trackSelectionParameters = trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_AUDIO, true)
                    .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_TEXT, true)
                    .build()
            }
        }
    }
    var grabView by remember { mutableStateOf<android.view.TextureView?>(null) }
    var grabSignal by remember { mutableStateOf<kotlinx.coroutines.CompletableDeferred<Boolean>?>(null) }
    DisposableEffect(Unit) {
        onDispose {
            grabSignal?.complete(false)
            if (grabber.isInitialized()) grabber.value.release()
        }
    }

    /** Opens the episode silently, seeks a little way in, and saves the first frame it shows. */
    suspend fun grab(e: Media): String? {
        val v = grabView ?: return null
        val g = grabber.value
        g.setVideoTextureView(v)
        val first = kotlinx.coroutines.CompletableDeferred<Boolean>()
        grabSignal = first
        val l = object : androidx.media3.common.Player.Listener {
            override fun onRenderedFirstFrame() { first.complete(true) }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) { first.complete(false) }
        }
        g.addListener(l)
        val t0 = System.currentTimeMillis()
        return try {
            g.setMediaItem(PlayerFactory.item(Repo.url(e, prefs)))
            // A third of the way in: early frames are the opening titles, the same picture for every episode.
            g.seekTo(if (e.durationSec > 0) e.durationSec * 1000L * 3 / 10 else 600_000L)
            g.prepare()
            g.playWhenReady = true
            val ok = kotlinx.coroutines.withTimeoutOrNull(35_000) { first.await() } == true
            if (!ok) return null
            delay(150)
            val bmp = v.getBitmap(480, 270) ?: return null
            android.util.Log.i("Moky", "grab in ${System.currentTimeMillis() - t0} ms")
            Thumbs.save(act, e, bmp)
        } finally {
            if (grabSignal === first) grabSignal = null
            g.removeListener(l)
            g.stop()
        }
    }

    // A real frame for every episode: the open season first, then the others; one at a time, between previews.
    var thumbDone by remember { mutableIntStateOf(0) }
    var thumbTotal by remember { mutableIntStateOf(0) }
    LaunchedEffect(d, season) {
        val all = d?.seasons ?: return@LaunchedEffect
        val open = all.getOrNull(season) ?: return@LaunchedEffect
        // Episodes sharing one picture (the series poster) or having none still need a real frame; those with their own picture keep it.
        // Only the open season, and always the episode nearest to the one in focus first, so what you are looking at gets its picture
        // soonest and the TV is not kept busy with seasons nobody opened.
        val todo = open.episodes.filter { needsFrame(d!!, open, it) }
        thumbTotal = todo.size
        thumbDone = todo.count { Thumbs.cached(act, it) != null }
        delay(600)
        val left = todo.filter { Thumbs.cached(act, it) == null }.toMutableList()
        val retried = HashSet<String>()
        while (left.isNotEmpty()) {
            val at = focusedEp?.let { f -> open.episodes.indexOfFirst { it.key == f.key } }?.takeIf { it >= 0 } ?: 0
            val e = left.minByOrNull { kotlin.math.abs(open.episodes.indexOf(it) - at) } ?: break
            left.remove(e)
            // Also never while an episode plays on top of this page: the grabbing would take a share of its stream.
            while (trailerPlaying || clipPlaying || !screenOn) delay(700)
            val t = Conn.lock.withLock { grab(e) }
            if (t != null) { thumbs[e.key] = t; thumbDone++ }
            // The server's first answer for a file can take ~15 s: a miss gets one more try at the end.
            else if (e.key !in retried) { retried += e.key; left += e }
            else thumbDone++
        }
    }
    DisposableEffect(Unit) { onDispose { if (preview.isInitialized()) preview.value.release() } }

    // Refresh resume points when coming back from the player.
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) { resumeTick++; screenOn = true }
            if (e == Lifecycle.Event.ON_STOP) screenOn = false
            if (e == Lifecycle.Event.ON_STOP) {
                focusedEp = null; previewKey = null; if (preview.isInitialized()) preview.value.stop()
                // A frame being grabbed lets go of its stream too (it is tried again later).
                grabSignal?.complete(false)
                if (grabber.isInitialized()) grabber.value.stop()
            }
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }

    LaunchedEffect(m.key) {
        try {
            // A film: ask the server for the file right now, from the catalogue's own address (its first request takes
            // ~15 s, so by the time Play is pressed it is ready).
            if (m.kind == Kind.MOVIE && m.ext.isNotBlank() && !Conn.lock.isLocked) PlayerFactory.warm(Repo.url(m, prefs))
            // Loaded ahead while the poster had the focus: the page opens complete at once.
            val ahead = Prefetch.ready(m)
            if (ahead != null) {
                d = ahead; tmdbDone = true
                val cont = prefs.continueList().firstOrNull { it.seriesId == m.id }
                if (cont != null) season = ahead.seasons.indexOfFirst { it.number == cont.season }.coerceAtLeast(0)
                delay(150); runCatching { playFocus.requestFocus() }
                return@LaunchedEffect
            }
            val warm = if (Tmdb.enabled) launch { Tmdb.warm(m) } else null
            val baseJob = Prefetch.base(m)
            // The provider can take ~15 s for a title its server has not served before: TMDB's page opens meanwhile.
            var focused = false
            var base = kotlinx.coroutines.withTimeoutOrNull(2500) { baseJob.await() }
            if (base == null && Tmdb.enabled) {
                val skeleton = Details(
                    plot = m.plot, cast = emptyList(), director = "", genre = m.genre, year = m.year, duration = "", rating = m.rating,
                    backdrop = m.backdrop, poster = m.image, trailer = null, country = "", ext = m.ext.ifBlank { null },
                )
                warm?.join()
                d = kotlinx.coroutines.withTimeoutOrNull(4000) { Tmdb.enrich(m, skeleton) }?.also { tmdbDone = true } ?: skeleton
                delay(150); runCatching { playFocus.requestFocus() }; focused = true
            }
            base = base ?: baseJob.await()
            // TMDB first: the page opens with its data (up to 4 s), and falls back to the provider's.
            if (Tmdb.enabled) {
                // Never cut TMDB off: after 4 s the page opens with the provider's data and TMDB's replaces it when it arrives.
                val enriched = async { warm?.join(); Tmdb.enrich(m, base) }
                d = kotlinx.coroutines.withTimeoutOrNull(4000) { enriched.await() }?.also { tmdbDone = true; Prefetch.put(m, it) }
                    ?: base.also { launch { runCatching { enriched.await() }.getOrNull()?.let { d = it; Prefetch.put(m, it) }; tmdbDone = true } }
            } else d = base.also { Prefetch.put(m, it) }
            val cont = prefs.continueList().firstOrNull { it.seriesId == m.id }
            if (cont != null) season = d!!.seasons.indexOfFirst { it.number == cont.season }.coerceAtLeast(0)
            if (focused) return@LaunchedEffect
        } catch (e: Exception) {
            failed = true
        }
        delay(150)
        runCatching { playFocus.requestFocus() }
    }

    val details = d
    // Parental control: block playback while age rating is unknown/pending or above the age limit.
    var unlocked by remember { mutableStateOf(false) }
    val pendingGate = prefs.locked && !unlocked && details == null && !failed
    val blocked = prefs.locked && !unlocked && (details != null || failed) && !Certification.allowed(details?.age, prefs.ageLimit)
    val canPlay = !prefs.locked || unlocked || (details != null && Certification.allowed(details.age, prefs.ageLimit))
    if (blocked) PinDialog(tr("المحتوى فوق الحد العمري، أدخل رمز PIN", "Above the age limit. Enter the PIN"), prefs.pin, onDismiss = { act.finish() }) { unlocked = true }
    // Warm the file up on the server while the page is open: its first request takes ~15 s, so by the time Play is
    // pressed (a film, or the episode the button will play) it is ready and starts at once.
    LaunchedEffect(details) {
        val dd = details ?: return@LaunchedEffect
        if (Conn.lock.isLocked) return@LaunchedEffect
        val url = if (m.kind == Kind.MOVIE) Repo.url(if (dd.ext != null) m.copy(ext = dd.ext) else m, prefs)
        else {
            val eps = dd.seasons.flatMap { it.episodes }
            val cont = prefs.continueList().firstOrNull { it.seriesId == m.id }
            (cont?.let { c -> eps.firstOrNull { it.id == c.id } } ?: eps.firstOrNull())?.let { Repo.url(it, prefs) }
        } ?: return@LaunchedEffect
        PlayerFactory.warm(url)
    }

    // The parents' guide (Cohere's estimate), asked once the TMDB details are in; the keyword warnings show meanwhile.
    var guide by remember(m.key) { mutableStateOf<Map<String, Int>?>(null) }
    LaunchedEffect(details?.tmdbId) {
        val dd = details ?: return@LaunchedEffect
        if (dd.tmdbId.isBlank()) return@LaunchedEffect
        guide = ParentsGuide.classify(
            (if (m.kind == Kind.SERIES) "tv" else "movie") + dd.tmdbId, Tmdb.clean(m.name).first, dd.year, dd.plot, dd.genre, dd.age, dd.warnings,
        )
    }
    val movie = if (details?.ext != null) m.copy(ext = details.ext) else m
    val similar = remember(m.key) {
        Repo.items(m.kind).filter { it.categoryId == m.categoryId && it.key != m.key }
            .sortedByDescending { it.added }.take(24)
    }
    // The trailer behind the page: only while the buttons hold the focus, and never while the player, cast, similar or a person is open.
    val cands = remember(details?.trailer, details?.trailers) {
        (details?.trailers.orEmpty().mapNotNull(::youtubeId) + listOfNotNull(youtubeId(details?.trailer))).distinct()
    }
    // Two ways of embedding per video, then the next video; the clip of the film itself when all fail.
    val tid = cands.getOrNull(trailerTry / 2)
    val trailerFailed = trailerTry / 2 >= cands.size
    val trailerWanted = !blocked && !pendingGate && !castOpen && !similarOpen && prefs.autoTrailer && details != null && area == "buttons" && person == null && screenOn
    LaunchedEffect(cands) { trailerTry = 0 }
    LaunchedEffect(trailerWanted, tid) {
        trailerPlaying = false
        trailerShow = false
        if (!trailerWanted || tid == null) return@LaunchedEffect
        delay(maxOf(600L, prefs.trailerDelay * 1000L))
        trailerShow = true
    }
    val showY = trailerShow && !trailerFailed && tid != null
    // The trailer first plays in ExoPlayer from YouTube's own stream (hardware decoding, light on the TV);
    // YouTube's web player in a WebView only if that stream can't be found or won't play.
    var nativeFailed by remember(tid) { mutableStateOf(false) }
    var ytSrc by remember(tid) { mutableStateOf<YtStream.Src?>(null) }
    LaunchedEffect(tid, showY) {
        if (!showY || ytSrc != null || nativeFailed) return@LaunchedEffect
        val s = YtStream.resolve(tid!!)
        // No stream, or sound wanted and YouTube gave this video no audio: YouTube's own player has it.
        if (s == null || (prefs.trailerSound && !s.hasSound)) nativeFailed = true else ytSrc = s
    }
    val useNative = showY && !nativeFailed
    val useWeb = showY && nativeFailed
    val yt = remember { lazy { YtStream.player(act) } }
    var ytView by remember { mutableStateOf<android.view.TextureView?>(null) }
    DisposableEffect(Unit) { onDispose { if (yt.isInitialized()) yt.value.release() } }
    LaunchedEffect(useNative, ytSrc, ytView) {
        val src = ytSrc
        val v = ytView
        if (!useNative || src == null || v == null) { if (yt.isInitialized()) yt.value.stop(); return@LaunchedEffect }
        val p = yt.value
        p.setVideoTextureView(v)
        p.volume = if (prefs.trailerSound) 1f else 0f
        android.util.Log.i("Moky", "yt play sound=${prefs.trailerSound} audio=${src.audio != null}")
        val l = object : androidx.media3.common.Player.Listener {
            override fun onRenderedFirstFrame() { trailerPlaying = true }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == androidx.media3.common.Player.STATE_ENDED) trailerPlaying = false
            }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                android.util.Log.w("Moky", "yt play ${error.errorCodeName}")
                nativeFailed = true
            }
        }
        p.addListener(l)
        try {
            p.setMediaSource(YtStream.source(src, prefs.trailerSound))
            p.prepare()
            p.playWhenReady = true
            kotlinx.coroutines.awaitCancellation()
        } finally {
            p.removeListener(l)
            p.stop()
        }
    }
    // No trailer (or it can't be embedded): a few seconds of the film itself, silent, from the subscription.
    val clipWanted = trailerWanted && m.kind == Kind.MOVIE && (tid == null || trailerFailed)
    val clip = remember { lazy { PlayerFactory.create(act, prefs, quick = true).apply { volume = 0f; repeatMode = androidx.media3.common.Player.REPEAT_MODE_ONE } } }
    var clipView by remember { mutableStateOf<android.view.TextureView?>(null) }
    DisposableEffect(Unit) { onDispose { if (clip.isInitialized()) clip.value.release() } }
    LaunchedEffect(clipWanted, clipView) {
        clipPlaying = false
        val v = clipView
        if (!clipWanted || v == null) return@LaunchedEffect
        delay(600)
        Conn.lock.lock()
        try {
            val p = clip.value
            p.setVideoTextureView(v)
            val l = object : androidx.media3.common.Player.Listener {
                override fun onRenderedFirstFrame() { clipPlaying = true }
            }
            p.addListener(l)
            try {
                p.setMediaItem(PlayerFactory.item(Repo.url(movie, prefs)))
                p.seekTo(if (m.durationSec > 0) minOf(m.durationSec * 300L, 1_200_000L) else 480_000L)
                p.prepare()
                p.playWhenReady = true
                kotlinx.coroutines.awaitCancellation()
            } finally { p.removeListener(l) }
        } finally {
            if (clip.isInitialized()) clip.value.stop()
            Conn.lock.unlock()
        }
    }
    val trailerAlpha by androidx.compose.animation.core.animateFloatAsState(if (trailerPlaying) 1f else 0f, androidx.compose.animation.core.tween(700), label = "trailer")
    val clipAlpha by androidx.compose.animation.core.animateFloatAsState(if (clipPlaying) 1f else 0f, androidx.compose.animation.core.tween(700), label = "clip")

    // Like Netflix: once the trailer is moving, the synopsis steps aside and the picture opens up.
    LaunchedEffect(trailerPlaying, clipPlaying, area) {
        if ((trailerPlaying || clipPlaying) && area == "buttons") { delay(2500); immersive = true } else immersive = false
    }
    val gradStrength by androidx.compose.animation.core.animateFloatAsState(if (immersive) 0.4f else 1f, androidx.compose.animation.core.tween(900), label = "grad")

    BackHandler(enabled = person != null) { person = null }

    var pageH by remember { mutableIntStateOf(0) }
    Box(Modifier.fillMaxSize().background(C.bg).onSizeChanged { pageH = it.height }) {
        androidx.compose.ui.viewinterop.AndroidView(
            factory = { c -> android.view.TextureView(c).also { grabView = it } },
            modifier = Modifier.size(width = 320.dp, height = 180.dp),
        )
        Box(Modifier.fillMaxSize().background(C.bg))
        val ownPics = tmdbDone || failed || details?.tmdbId?.isNotBlank() == true
        // Until TMDB answers, the provider's backdrop: never an empty screen while waiting.
        BackdropImage(if (ownPics) details?.backdrop ?: m.backdrop ?: details?.poster ?: m.image else m.backdrop, strength = gradStrength, cache = false, video = {
            if (useNative) androidx.compose.ui.viewinterop.AndroidView(
                factory = { c -> android.view.TextureView(c).also { ytView = it } },
                onRelease = { if (ytView === it) ytView = null },
                modifier = Modifier.fillMaxSize().alpha(trailerAlpha),
            )
            if (useWeb) androidx.compose.runtime.key(tid, trailerTry) {
                TrailerLayer(
                    tid!!, prefs.trailerSound, trailerTry % 2, Modifier.fillMaxSize().alpha(trailerAlpha),
                    onPlaying = { trailerPlaying = true }, onFail = { trailerTry++ },
                )
            }
            if (clipWanted) androidx.compose.ui.viewinterop.AndroidView(
                factory = { c -> android.view.TextureView(c).also { clipView = it } },
                modifier = Modifier.fillMaxSize().alpha(clipAlpha),
            )
        })
        // Back up on the buttons: show the whole header again (the title used to stay half hidden above).
        LaunchedEffect(area, immersive) { if (area == "buttons") { delay(250); listState.scrollToItem(0) } }
        LazyColumn(state = listState, userScrollEnabled = false, contentPadding = PaddingValues(bottom = 0.dp)) {
            // Header: everything about the title, filling most of the first screen.
            item {
              // A film has no seasons below, so its block sits low over the picture (the picture breathes above);
              // a series keeps it at the top with the seasons and episodes under it.
              val film = m.kind != Kind.SERIES
              val screenH = with(androidx.compose.ui.platform.LocalDensity.current) { pageH.toDp() }
              Box(Modifier.fillMaxWidth().then(if (film && pageH > 0) Modifier.height(screenH) else if (film) Modifier.fillParentMaxHeight() else Modifier)) {
                if (film) Box(
                    Modifier.align(Alignment.BottomStart).fillMaxWidth().height(screenH * 0.55f).alpha(hideA)
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xE6070709)))),
                )
                // The poster on the left, TMDB's (the provider's only when TMDB has none).
                Box(
                    (if (film) Modifier.align(Alignment.BottomStart).padding(start = 56.dp, bottom = 44.dp).width(170.dp)
                    else Modifier.padding(start = 56.dp, top = headTop).width(150.dp)).aspectRatio(2f / 3f).alpha(hideA)
                        .clip(RoundedCornerShape(10.dp)).border(2.dp, C.red, RoundedCornerShape(10.dp)).background(C.card),
                ) {
                    // Before the details arrive: the very poster the catalogue card showed, so the box is never empty.
                    AsyncImage(if (ownPics) details?.poster ?: m.image else Tmdb.shownPoster(m), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                }
                // While the trailer plays the film's title goes to the top-left, over the picture's corner.
                val filmStart by androidx.compose.animation.core.animateDpAsState(
                    if (immersive) 56.dp else 56.dp + (if (film) 170.dp else 150.dp) + 24.dp, androidx.compose.animation.core.tween(600), label = "filmStart",
                )
                Column(
                    if (film) Modifier.fillMaxSize().padding(start = filmStart, top = if (immersive) headTop else 0.dp, bottom = 44.dp, end = 40.dp)
                    else Modifier.fillMaxWidth().heightIn(min = headMin).padding(start = filmStart, top = headTop, end = 40.dp),
                    verticalArrangement = if (film && immersive) Arrangement.Top else Arrangement.Bottom,
                ) {
                    Text(
                        if (m.kind == Kind.SERIES) tr("مسلسل", "SERIES") else tr("فيلم", "FILM"),
                        color = C.red, fontSize = 15.sp, fontWeight = FontWeight.Bold,
                    )
                    Text(m.name, color = Color.White, fontSize = 36.sp, fontWeight = FontWeight.Black, lineHeight = 40.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(end = 230.dp))
                    Gap(h = 12.dp)
                    Row(Modifier.padding(end = 230.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        (details?.year ?: m.year).takeIf { it.isNotBlank() }?.let { Text(it, color = C.muted, fontSize = 18.sp) }
                        details?.duration?.takeIf { it.isNotBlank() }?.let { Text(it, color = C.muted, fontSize = 18.sp) }
                        if (m.kind == Kind.SERIES && details != null && details.seasons.isNotEmpty()) {
                            val n = details.seasons.size
                            Text(if (n == 1) tr("موسم واحد", "1 Season") else "$n ${tr("مواسم", "Seasons")}", color = C.muted, fontSize = 18.sp)
                        }
                        details?.country?.takeIf { it.isNotBlank() }?.let { Text(it, color = C.muted, fontSize = 18.sp, maxLines = 1) }
                    }
                    Column(Modifier.alpha(hideA).padding(end = 230.dp)) {
                    val genre = details?.genre ?: m.genre
                    if (genre.isNotBlank()) {
                        Gap(h = 14.dp)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            genre.split(',', '/', '،').map { it.trim() }.filter { it.isNotEmpty() }.take(5).forEach { Chip(it) }
                        }
                    }
                    // Netflix style: a boxed age badge, then what the title contains, on one line.
                    val age = details?.age
                    val g = guide
                    // With the guide: "عنف: شديد • ألفاظ نابية: متوسط"; without it, the keyword warnings.
                    val warns = if (g != null) g.map { (k, l) -> "${Warnings.label(k)}: ${ParentsGuide.levelLabel(l)}" }
                    else details?.warnings.orEmpty().map { Warnings.label(it) }
                    if (age != null || warns.isNotEmpty()) {
                        Gap(h = 12.dp)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            if (age != null) {
                                Box(
                                    Modifier.border(2.dp, Color(Certification.color(age)), RoundedCornerShape(4.dp))
                                        .padding(horizontal = 10.dp, vertical = 3.dp),
                                ) { Text(Certification.label(age), color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold) }
                            }
                            if (warns.isNotEmpty()) {
                                Text(warns.joinToString("  •  ") + if (g != null) "  ${tr("(تقدير)", "(estimate)")}" else "", color = Color(0xFFE2E2E2), fontSize = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    Gap(h = 16.dp)
                    val plot = details?.plot?.ifBlank { null } ?: m.plot
                    Text(
                        when {
                            plot.isNotBlank() -> plot
                            details == null && !failed -> tr("جاري تحميل التفاصيل…", "Loading details…")
                            else -> tr("لا توجد نبذة.", "No synopsis available.")
                        },
                        color = Color(0xFFEDEDED), fontSize = if (film) 22.sp else 19.sp, lineHeight = if (film) 32.sp else 27.sp, maxLines = if (film) 4 else 3, overflow = TextOverflow.Ellipsis,
                    )
                    }
                    Gap(h = 28.dp)
                    val tick = resumeTick
                    LazyRow(
                        // Hidden while the trailer plays full-screen; the first key press (other than Back) brings it back.
                        modifier = Modifier.offset(x = (-36).dp).zone("buttons").alpha(hideA).onPreviewKeyEvent { e ->
                            if (immersive && e.type == androidx.compose.ui.input.key.KeyEventType.KeyDown && e.key != androidx.compose.ui.input.key.Key.Back) {
                                immersive = false; true
                            } else false
                        },
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        contentPadding = PaddingValues(vertical = 20.dp, horizontal = 36.dp),
                    ) {
                        item {
                            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                if (m.kind == Kind.MOVIE) {
                                    val pos = remember(tick) { prefs.position(movie) }
                                    if (pos > 0) {
                                        PillButton(
                                            "${tr("متابعة من", "Resume from")} ${clock(pos)}", Modifier.focusRequester(playFocus),
                                            icon = Icons.Filled.PlayArrow, primary = true,
                                        ) { if (canPlay) { Nav.markAllowed(movie.key); Nav.play(act, movie, resume = true) } }
                                        PillButton(tr("من البداية", "Start over"), icon = Icons.Filled.Refresh) {
                                            if (canPlay) { Nav.markAllowed(movie.key); Nav.play(act, movie) }
                                        }
                                    } else {
                                        PillButton(tr("تشغيل", "Play"), Modifier.focusRequester(playFocus), icon = Icons.Filled.PlayArrow, primary = true) {
                                            if (canPlay) { Nav.markAllowed(movie.key); Nav.play(act, movie) }
                                        }
                                    }
                                } else {
                                    val eps = remember(details) { details?.seasons?.flatMap { it.episodes }.orEmpty() }
                                    val cont = remember(tick, details) { prefs.continueList().firstOrNull { it.seriesId == m.id } }
                                    val target = cont?.let { c -> eps.firstOrNull { it.id == c.id } } ?: eps.firstOrNull()
                                    PillButton(
                                        if (target == null) tr("تشغيل", "Play")
                                        else if (cont != null) "${tr("متابعة", "Continue")}  ${tr("الموسم", "S")}${target.season} · ${tr("الحلقة", "E")}${target.episode}"
                                        else "${tr("تشغيل", "Play")}  ${tr("الموسم", "S")}${target.season} · ${tr("الحلقة", "E")}${target.episode}",
                                        Modifier.focusRequester(playFocus), icon = Icons.Filled.PlayArrow, primary = true,
                                    ) {
                                        if (canPlay) target?.let {
                                            eps.forEach { ep -> Nav.markAllowed(ep.key) }
                                            Nav.open(act, it, eps)
                                        }
                                    }
                                }
                                details?.trailer?.let { t ->
                                    PillButton(tr("الإعلان", "Trailer"), iconRes = R.drawable.ic_movie) { openTrailer(act, t) }
                                }
                                PillButton(
                                    if (fav) tr("في قائمتي", "In My List") else tr("أضف لقائمتي", "My List"),
                                    icon = if (fav) Icons.Filled.Check else Icons.Filled.Add,
                                ) { fav = prefs.toggleFav(m) }
                                if (similar.isNotEmpty()) PillButton(tr("أعمال مشابهة", "More like this"), icon = Icons.Filled.Menu) { similarOpen = true }
                            }
                        }
                    }
                }
                // Right panel: rating, director and the first of the cast; "See full cast" jumps to the cast row below.
                if (details != null) {
                    Box(Modifier.align(if (film) Alignment.BottomEnd else Alignment.TopEnd).padding(top = if (film) 0.dp else headTop, bottom = if (film) 44.dp else 0.dp, end = 40.dp).alpha(hideA)) {
                        InfoPanel(
                            rating = details.rating.takeIf { it > 0 } ?: m.rating,
                            director = details.director,
                            cast = details.cast.take(3),
                            hasMore = details.cast.isNotEmpty(),
                        ) { castOpen = true }
                    }
                }
              }
            }

            // Seasons and episodes
            if (m.kind == Kind.SERIES && details != null && details.seasons.isNotEmpty()) {
                item {
                    Row(Modifier.alpha(hideA), verticalAlignment = Alignment.Bottom) {
                        Section(tr("المواسم والحلقات", "Seasons & episodes"), area == "seasons" || area == "episodes")
                        if (thumbTotal > 0 && thumbDone < thumbTotal) Text(
                            "   ${tr("تجهيز صور الحلقات", "Preparing episode pictures")} $thumbDone / $thumbTotal",
                            color = C.muted, fontSize = 14.sp, modifier = Modifier.padding(bottom = 8.dp),
                        )
                    }
                }
                item {
                    LazyRow(
                        modifier = Modifier.zone("seasons"),
                        contentPadding = PaddingValues(horizontal = 56.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        itemsIndexed(details.seasons) { i, s ->
                            SeasonTab(
                                "${tr("الموسم", "Season")} ${s.number}",
                                "${s.episodes.size} ${tr("حلقة", "episodes")}",
                                i == season,
                            ) { season = i }
                        }
                    }
                }
                item {
                    val s = details.seasons.getOrNull(season)
                    val all = details.seasons.flatMap { it.episodes }
                    if (s != null) {
                        LazyRow(
                            modifier = Modifier.zone("episodes"),
                            contentPadding = PaddingValues(horizontal = 56.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(18.dp),
                        ) {
                            items(s.episodes, key = { it.key }) { e ->
                                EpisodeCard(
                                    act, prefs, e, m.name, details.backdrop, needsFrame(details, s, e),
                                    preview = if (previewKey == e.key) preview.value else null,
                                    made = thumbs[e.key],
                                    tick = resumeTick,
                                    onFocus = { focusedEp = e },
                                    onBlur = { if (focusedEp?.key == e.key) focusedEp = null },
                                ) {
                                    if (canPlay) {
                                        previewKey = null
                                        all.forEach { ep -> Nav.markAllowed(ep.key) }
                                        Nav.open(act, e, all)
                                    }
                                }
                            }
                        }
                    }
                }
                item {
                    val e = focusedEp
                    Text(
                        if (e != null && e.plot.isNotBlank()) e.plot else " ",
                        color = C.muted, fontSize = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth(0.7f).padding(start = 56.dp, top = 2.dp),
                    )
                }
            }

        }

        // The cast and "More like this" are pages of their own (buttons on this page), over the same backdrop,
        // so this page holds everything on one screen with no scrolling.
        val pageBg = if (ownPics) details?.backdrop ?: m.backdrop ?: details?.poster ?: m.image else m.backdrop
        if (castOpen && details != null) {
            val first = remember { FocusRequester() }
            LaunchedEffect(Unit) { delay(150); runCatching { first.requestFocus() } }
            BackHandler(enabled = person == null) { castOpen = false; runCatching { playFocus.requestFocus() } }
            Box(Modifier.fillMaxSize().background(C.bg)) {
                BackdropImage(pageBg, strength = 1.25f)
                Column(Modifier.padding(horizontal = 56.dp, vertical = 36.dp)) {
                    Text(tr("طاقم العمل", "Cast"), color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold)
                    Text(m.name, color = C.muted, fontSize = 16.sp, maxLines = 1)
                    Gap(h = 14.dp)
                    androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
                        columns = androidx.compose.foundation.lazy.grid.GridCells.Fixed(6),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(top = 8.dp, bottom = 20.dp),
                    ) {
                        gridItemsIndexed(details.cast) { i, name -> CastCard(name, if (i == 0) Modifier.focusRequester(first) else Modifier) { person = name } }
                    }
                }
            }
        }
        if (similarOpen) {
            val first = remember { FocusRequester() }
            LaunchedEffect(Unit) { delay(150); runCatching { first.requestFocus() } }
            BackHandler { similarOpen = false; runCatching { playFocus.requestFocus() } }
            Box(Modifier.fillMaxSize().background(C.bg)) {
                BackdropImage(pageBg, strength = 1.25f)
                Column(Modifier.padding(horizontal = 56.dp, vertical = 36.dp)) {
                    Text(tr("قد يعجبك أيضاً", "More like this"), color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold)
                    Text(m.name, color = C.muted, fontSize = 16.sp, maxLines = 1)
                    Gap(h = 14.dp)
                    androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
                        columns = androidx.compose.foundation.lazy.grid.GridCells.Fixed(7),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        contentPadding = PaddingValues(top = 10.dp, bottom = 20.dp, start = 6.dp, end = 6.dp),
                    ) {
                        gridItemsIndexed(similar) { i, s ->
                            Box(if (i == 0) Modifier.focusRequester(first) else Modifier) {
                                PosterCard(s, width = 150.dp, progress = prefs.progress(s)) { Nav.open(act, s) }
                            }
                        }
                    }
                }
            }
        }
        if (blocked) Box(Modifier.fillMaxSize().background(C.bg))
        person?.let { PersonPanel(act, it) { person = null } }
    }
}

/**
 * Whether an episode needs a frame of its own instead of its picture. TMDB's still of that very episode is a real
 * frame and is kept. When TMDB knows the series, every other episode picture is the provider's (usually the series
 * cover, under a different address for each episode, so it could not be told apart before) and gets a frame.
 * Without TMDB: no picture, or the same picture as another episode or as the series itself.
 */
private fun needsFrame(d: Details, s: Season, e: Media): Boolean {
    if (e.key in d.stills) return false
    if (e.image == null || d.tmdbId.isNotBlank()) return true
    if (e.image == d.poster || e.image == d.backdrop || e.image == s.cover) return true
    return s.episodes.count { it.image == e.image } > 1
}

/** Dark panel at the top right of the details page: the rating, the director and the first three of the cast. */
@Composable
private fun InfoPanel(rating: Double, director: String, cast: List<String>, hasMore: Boolean, onSeeCast: () -> Unit) {
    Column(
        // Smoked glass: a dark, warm, see-through tint over the picture (no blur: too heavy for the TV).
        Modifier.width(220.dp).clip(RoundedCornerShape(16.dp))
            .background(Brush.verticalGradient(listOf(Color(0x991A1512), Color(0x66120F0D))))
            .border(1.dp, Brush.verticalGradient(listOf(Color(0x44FFFFFF), Color(0x14FFFFFF))), RoundedCornerShape(16.dp)).padding(14.dp),
    ) {
        if (rating > 0) {
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(ratingText(rating), color = Color(0xFFFFC233), fontSize = 34.sp, fontWeight = FontWeight.Black)
                Text("/10", color = C.muted, fontSize = 15.sp, modifier = Modifier.padding(bottom = 5.dp))
            }
            Stars(rating, 16.dp)
            Gap(h = 10.dp)
        }
        if (director.isNotBlank()) {
            Text(tr("المخرج", "DIRECTOR"), color = Color(0xFFC9C0B6), fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
            Text(director, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Gap(h = 10.dp)
        }
        if (cast.isNotEmpty()) {
            Text(tr("الممثلون", "CAST"), color = Color(0xFFC9C0B6), fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
            Gap(h = 4.dp)
            cast.forEach { n ->
                Row(Modifier.padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MiniAvatar(n)
                    Text(n, color = Color(0xFFE2E2E2), fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (hasMore) {
            Gap(h = 10.dp)
            PillButton(tr("كل الممثلين", "See full cast"), Modifier.fillMaxWidth(), primary = true, onClick = onSeeCast)
        }
    }
}

@Composable
private fun MiniAvatar(name: String) {
    var p by remember(name) { mutableStateOf(People.cached(name)) }
    LaunchedEffect(name) { if (p == null) p = People.lookup(name) }
    Box(Modifier.size(30.dp).clip(CircleShape).background(C.cardHi), contentAlignment = Alignment.Center) {
        Text(name.trim().take(1), color = C.muted, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        p?.photo?.let { AsyncImage(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
    }
}

@Composable
private fun Section(text: String, active: Boolean = false) {
    Row(Modifier.padding(start = 44.dp, top = 14.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(width = 5.dp, height = 24.dp).clip(RoundedCornerShape(3.dp)).background(if (active) C.red else Color.Transparent))
        Gap(w = 8.dp)
        Text(text, color = if (active) Color.White else C.muted, fontSize = 22.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun SeasonTab(title: String, sub: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(14.dp)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (selected) C.red.copy(alpha = 0.18f) else Color(0x1FFFFFFF),
            contentColor = if (selected) Color.White else C.muted,
            focusedContainerColor = Color.White,
            focusedContentColor = Color.Black,
        ),
        border = ClickableSurfaceDefaults.border(
            border = if (selected) Border(androidx.compose.foundation.BorderStroke(2.dp, C.red), shape = RoundedCornerShape(14.dp)) else Border.None,
            focusedBorder = Border(androidx.compose.foundation.BorderStroke(3.dp, Color.White), shape = RoundedCornerShape(14.dp)),
        ),
        glow = ClickableSurfaceDefaults.glow(focusedGlow = androidx.tv.material3.Glow(elevationColor = Color.White.copy(alpha = 0.6f), elevation = 14.dp)),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.12f),
    ) {
        Column(Modifier.padding(horizontal = 26.dp, vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(title, fontSize = 19.sp, fontWeight = FontWeight.Bold)
            Text(sub, fontSize = 13.sp)
            Box(Modifier.padding(top = 4.dp).size(width = 28.dp, height = 3.dp).clip(RoundedCornerShape(2.dp)).background(if (selected) C.red else Color.Transparent))
        }
    }
}

/** Portrait photo and name; the photo comes from Wikipedia when the name matches a film person. */
@Composable
private fun CastCard(name: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    var p by remember(name) { mutableStateOf(People.cached(name)) }
    LaunchedEffect(name) { if (p == null) p = People.lookup(name) }
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(12.dp)
    Column(Modifier.width(150.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(
            onClick = onClick,
            modifier = modifier.size(width = 130.dp, height = 172.dp).onFocusChanged { focused = it.isFocused },
            shape = ClickableSurfaceDefaults.shape(shape),
            colors = ClickableSurfaceDefaults.colors(containerColor = C.cardHi, focusedContainerColor = C.cardHi),
            border = ClickableSurfaceDefaults.border(
                focusedBorder = Border(androidx.compose.foundation.BorderStroke(3.dp, Color.White), shape = shape),
            ),
            scale = ClickableSurfaceDefaults.scale(focusedScale = 1.08f),
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(name.trim().take(1), color = C.muted, fontSize = 40.sp, fontWeight = FontWeight.Bold)
                p?.photo?.let { AsyncImage(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
            }
        }
        Gap(h = 8.dp)
        Text(
            name, color = if (focused) Color.White else C.muted, fontSize = 14.sp, maxLines = 2,
            textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Episode card: a real frame from the episode when the server's pictures are all alike, and a silent preview after a short rest. */
@Composable
private fun EpisodeCard(
    act: Activity,
    prefs: Prefs,
    e: Media,
    seriesName: String,
    fallback: String?,
    generic: Boolean,
    preview: androidx.media3.exoplayer.ExoPlayer?,
    made: String?,
    tick: Int,
    onFocus: () -> Unit,
    onBlur: () -> Unit,
    onClick: () -> Unit,
) {
    tick.hashCode()
    var thumb by remember(e.key, generic) { mutableStateOf(if (generic) Thumbs.cached(act, e) else null) }
    var frame by remember { mutableStateOf(false) }
    Column(Modifier.width(268.dp)) {
        Surface(
            onClick = onClick,
            modifier = Modifier.width(268.dp).aspectRatio(16f / 9f).onFocusChanged { if (it.isFocused) onFocus() else onBlur() },
            shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(10.dp)),
            colors = ClickableSurfaceDefaults.colors(containerColor = C.card, focusedContainerColor = C.card),
            border = ClickableSurfaceDefaults.border(
                focusedBorder = Border(androidx.compose.foundation.BorderStroke(3.dp, Color.White), shape = RoundedCornerShape(10.dp)),
            ),
            scale = ClickableSurfaceDefaults.scale(focusedScale = 1.07f),
        ) {
            Box(Modifier.fillMaxSize()) {
                AsyncImage(made ?: thumb ?: e.image ?: fallback, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                if (preview != null) {
                    DisposableEffect(preview) {
                        val l = object : androidx.media3.common.Player.Listener {
                            override fun onRenderedFirstFrame() { frame = true }
                            override fun onPlaybackStateChanged(state: Int) { android.util.Log.i("Moky", "preview state=$state") }
                            override fun onPlayerError(error: androidx.media3.common.PlaybackException) { android.util.Log.w("Moky", "preview error ${error.errorCodeName}") }
                        }
                        preview.addListener(l)
                        onDispose { preview.removeListener(l); frame = false }
                    }
                    var tv by remember { mutableStateOf<android.view.TextureView?>(null) }
                    // Once the preview has played a few seconds, keep that frame as the episode's own thumbnail.
                    LaunchedEffect(frame) {
                        if (frame && generic) {
                            delay(3500)
                            tv?.getBitmap(480, 270)?.let { thumb = Thumbs.save(act, e, it) }
                        }
                    }
                    androidx.compose.ui.viewinterop.AndroidView(
                        factory = { c -> android.view.TextureView(c).also { preview.setVideoTextureView(it); tv = it } },
                        onRelease = { preview.clearVideoTextureView(it) },
                        modifier = Modifier.fillMaxSize().alpha(if (frame) 1f else 0f),
                    )
                }
                Box(
                    Modifier.fillMaxWidth().fillMaxHeight(0.55f).align(Alignment.BottomCenter)
                        .background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color.Transparent, Color(0xEE000000)))),
                )
                Column(Modifier.align(Alignment.BottomStart).padding(horizontal = 10.dp, vertical = 8.dp)) {
                    Text("${tr("الحلقة", "Episode")} ${e.episode}", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    if (e.durationSec > 0) Text(fmtDuration(e.durationSec), color = C.muted, fontSize = 12.sp)
                }
                val pr = prefs.progress(e)
                val seen = prefs.watched(e) && pr <= 0f
                if (pr > 0) ProgressLine(pr, Modifier.align(Alignment.BottomCenter))
                // New (added this week and not seen yet), Watched, and how much is left.
                Row(Modifier.align(Alignment.TopStart).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (e.isNew && !seen && pr <= 0f) Badge(tr("جديد", "NEW"), C.red)
                    if (seen) Badge("✓ " + tr("شوهدت", "Watched"), Color(0xFF2E7D32))
                    if (pr > 0f && e.durationSec > 0) {
                        val left = ((1f - pr) * e.durationSec / 60f).toInt().coerceAtLeast(1)
                        Badge(tr("باقي $left د", "$left min left"), Color(0xCC000000))
                    }
                }
            }
        }
        Gap(h = 6.dp)
        Text(
            e.name.removePrefix(seriesName).trim(' ', '-', '\u2013', '|').ifBlank { e.name },
            color = C.muted, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Full-screen actor page: photo, age, birthplace and bio on top, then a poster grid of the filmography; titles in the subscription come first, marked and playable. */
@Composable
private fun PersonPanel(act: Activity, name: String, onClose: () -> Unit) {
    var p by remember(name) { mutableStateOf(People.cached(name)) }
    var f by remember(name) { mutableStateOf(People.cachedFacts(p?.qid)) }
    LaunchedEffect(name) {
        if (p == null) p = People.lookup(name)
        val q = p?.qid
        if (q != null && f == null) f = People.facts(q)
    }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(80); runCatching { focus.requestFocus() } }
    // Only titles with a poster or in the subscription: a grid of blanks says nothing.
    val works = remember(f) { f?.works.orEmpty().filter { it.here != null || it.poster != null } }
    Box(Modifier.fillMaxSize().background(Color(0xFF0E0E14))) {
        androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
            columns = androidx.compose.foundation.lazy.grid.GridCells.Fixed(6),
            contentPadding = PaddingValues(horizontal = 48.dp, vertical = 32.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        PillButton(tr("رجوع", "Back"), Modifier.focusRequester(focus)) { onClose() }
                        Gap(w = 22.dp)
                        Box(Modifier.size(130.dp).clip(CircleShape).background(C.cardHi), contentAlignment = Alignment.Center) {
                            Text(name.trim().take(1), color = C.muted, fontSize = 44.sp, fontWeight = FontWeight.Bold)
                            (p?.bigPhoto ?: p?.photo)?.let { AsyncImage(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                        }
                        Gap(w = 22.dp)
                        Column(Modifier.weight(1f)) {
                            Text(name, color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Black, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            p?.about?.takeIf { it.isNotBlank() }?.let { Text(it, color = C.red, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                            val ff = f
                            if (ff != null && ff.age != null) {
                                Text(
                                    (if (ff.died.isNotBlank()) "${tr("توفي عن", "Died aged")} ${ff.age}" else "${tr("العمر", "Age")}: ${ff.age} ${tr("سنة", "")}") +
                                        "  •  ${tr("مواليد", "Born")} ${ff.born.take(4)}" + if (ff.place.isNotBlank()) "  •  ${ff.place}" else "",
                                    color = Color.White, fontSize = 16.sp,
                                )
                            }
                            if (works.isNotEmpty()) {
                                Text(
                                    "${works.count { it.here != null }} ${tr("متوفرة عندك من", "in your library of")} ${works.size}",
                                    color = C.green, fontSize = 15.sp, fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                    }
                    Gap(h = 12.dp)
                    Text(
                        when {
                            p == null -> tr("جاري البحث…", "Looking up…")
                            p!!.bio.isBlank() -> tr("ما لقينا نبذة عن هذا الاسم.", "No biography found for this name.")
                            else -> p!!.bio
                        },
                        color = Color(0xFFD0D0D8), fontSize = 16.sp, lineHeight = 23.sp, maxLines = 3, overflow = TextOverflow.Ellipsis,
                    )
                    if (p?.qid != null && f == null) Text(tr("جاري تحميل أعماله…", "Loading filmography…"), color = C.muted, fontSize = 15.sp, modifier = Modifier.padding(top = 8.dp))
                    Gap(h = 6.dp)
                }
            }
            items(works.size) { i ->
                val w = works[i]
                val here = w.here
                val img = w.poster ?: here?.image
                Column {
                    Surface(
                        onClick = { if (here != null) Nav.open(act, here) else toast(act, tr("غير متوفر في اشتراكك", "Not in your subscription")) },
                        modifier = Modifier.fillMaxWidth().aspectRatio(2f / 3f),
                        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(10.dp)),
                        colors = ClickableSurfaceDefaults.colors(containerColor = C.card, focusedContainerColor = C.card),
                        border = ClickableSurfaceDefaults.border(
                            focusedBorder = androidx.tv.material3.Border(androidx.compose.foundation.BorderStroke(3.dp, Color.White)),
                        ),
                        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.05f),
                    ) {
                        Box(Modifier.fillMaxSize().then(if (here == null) Modifier.alpha(0.5f) else Modifier)) {
                            Text(w.title, color = C.muted, fontSize = 14.sp, modifier = Modifier.align(Alignment.Center).padding(8.dp))
                            img?.let { AsyncImage(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                            if (here != null) Box(Modifier.align(Alignment.TopStart).padding(6.dp)) { Badge(tr("متاح", "Available"), Color(0xFF1E9E4A)) }
                            if (w.rating > 0) Box(Modifier.align(Alignment.TopEnd).padding(6.dp)) { Badge("★ ${ratingText(w.rating)}", Color(0xCC000000)) }
                        }
                    }
                    Text(
                        listOf(w.title, w.year).filter { it.isNotBlank() }.joinToString("  "),
                        color = if (here != null) Color.White else C.muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        }
    }
}
