package tv.mazaj.player

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import androidx.tv.material3.darkColorScheme
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Precision
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

object C {
    val bg = Color(0xFF0B0B0F)
    val panel = Color(0xFF15151B)
    val card = Color(0xFF1F1F27)
    val cardHi = Color(0xFF2B2B35)
    val red = Color(0xFFE50914)
    val text = Color(0xFFFFFFFF)
    val muted = Color(0xFFA9A9B5)
    val gold = Color(0xFFF5C518)
    val green = Color(0xFF2ECC71)
}

@Composable
fun MokyTheme(content: @Composable () -> Unit) {
    // Lay everything out on a 1440-unit-wide canvas whatever the TV's density, so the
    // design looks the same on every TV (a 1080p TV is only 960 dp wide by default).
    val d = androidx.compose.ui.platform.LocalDensity.current
    val px = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp * d.density
    androidx.compose.runtime.CompositionLocalProvider(
        androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(px / 1440f, d.fontScale),
    ) {
        MaterialTheme(
            colorScheme = darkColorScheme(
                primary = C.red, onPrimary = C.text, surface = C.panel, onSurface = C.text,
                background = C.bg, onBackground = C.text, surfaceVariant = C.card, onSurfaceVariant = C.muted,
            ),
            content = content,
        )
    }
}

/** Every screen follows the language chosen in the app's settings, whatever the TV's language. */
open class BaseActivity : ComponentActivity() {
    override fun attachBaseContext(base: Context) {
        val ar = Prefs(base).lang == "ar"
        Lang.ar = ar
        val c = Configuration(base.resources.configuration)
        c.setLocale(Locale(if (ar) "ar" else "en"))
        super.attachBaseContext(base.createConfigurationContext(c))
    }

    protected fun requireAccount(): Boolean {
        if (Repo.ensure(this)) return true
        startActivity(Intent(this, LoginActivity::class.java))
        finish()
        return false
    }
}

object Nav {
    private val allowedKeys = ConcurrentHashMap.newKeySet<String>()

    fun markAllowed(key: String) {
        if (allowedKeys.size > 500) allowedKeys.clear()
        allowedKeys.add(key)
    }

    fun isAllowed(key: String): Boolean = key in allowedKeys
    fun clearAllowed() { allowedKeys.clear() }

    fun open(a: Activity, m: Media, queue: List<Media> = emptyList()) {
        when (m.kind) {
            Kind.MOVIE, Kind.SERIES -> a.startActivity(withMedia(Intent(a, DetailsActivity::class.java), m))
            Kind.LIVE -> {
                Repo.playQueue = queue.filter { it.kind == Kind.LIVE }.ifEmpty { listOf(m) }
                play(a, m)
            }
            Kind.EPISODE -> {
                if (queue.isNotEmpty()) Repo.playQueue = queue
                play(a, m, resume = true)
            }
        }
    }

    fun play(a: Activity, m: Media, resume: Boolean = false) {
        // Settings › External player: films and episodes go to VLC (or the TV's chooser); live TV stays in the app.
        // With no outside player installed, the app's own player is used instead.
        if (m.kind != Kind.LIVE && Prefs(a).externalPlayer && openExternal(a, m)) return
        a.startActivity(withMedia(Intent(a, PlayerActivity::class.java), m).putExtra("resume", resume))
    }

    fun withMedia(i: Intent, m: Media): Intent = i.putExtra("media", m.toJson().toString())
    fun mediaOrNull(i: Intent): Media? = runCatching {
        i.getStringExtra("media")?.let { Media.fromJson(JSONObject(it)) }
    }.getOrNull()
    fun media(i: Intent) = mediaOrNull(i) ?: throw IllegalArgumentException("Missing media extra")
}

/** Preloads poster images at card resolution into Coil's cache ahead of scrolling. */
fun preloadPosters(ctx: Context, items: List<Media>) {
    val loader = coil.Coil.imageLoader(ctx)
    items.forEach { m ->
        val url = Tmdb.shownPoster(m) ?: return@forEach
        loader.enqueue(
            ImageRequest.Builder(ctx)
                .data(url)
                .size(240, 360)
                .precision(Precision.INEXACT)
                .build(),
        )
    }
}

fun toast(c: Context?, text: String) {
    if (c != null) Toast.makeText(c, text, Toast.LENGTH_SHORT).show()
}

fun clock(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return if (s >= 3600) String.format(Locale.US, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
    else String.format(Locale.US, "%d:%02d", s / 60, s % 60)
}

fun ratingText(r: Double) = String.format(Locale.US, "%.1f", r)

@Composable
fun Stars(rating10: Double, size: Dp = 16.dp) {
    val full = (rating10 / 2).toFloat()
    Row(verticalAlignment = Alignment.CenterVertically) {
        for (i in 1..5) {
            val c = when {
                full >= i -> C.gold
                full >= i - 0.5f -> C.gold.copy(alpha = 0.55f)
                else -> Color(0xFF4A4A55)
            }
            Icon(Icons.Filled.Star, null, tint = c, modifier = Modifier.size(size))
        }
    }
}

@Composable
fun Chip(text: String, color: Color = C.cardHi) {
    Box(
        Modifier.clip(RoundedCornerShape(50)).background(color).padding(horizontal = 14.dp, vertical = 5.dp),
    ) { Text(text, color = C.text, fontSize = 14.sp, maxLines = 1) }
}

@Composable
fun Badge(text: String, color: Color) {
    Box(Modifier.clip(RoundedCornerShape(4.dp)).background(color).padding(horizontal = 6.dp, vertical = 2.dp)) {
        Text(text, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    }
}

/** A focusable button in the app's style: white when focused, glassy otherwise. */
@Composable
fun PillButton(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    iconRes: Int? = null,
    primary: Boolean = false,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(50)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (primary) C.red.copy(alpha = 0.85f) else Color(0x26FFFFFF),
            contentColor = Color.White.copy(alpha = 0.9f),
            focusedContainerColor = Color.White,
            focusedContentColor = Color.Black,
        ),
        glow = ClickableSurfaceDefaults.glow(focusedGlow = androidx.tv.material3.Glow(elevationColor = Color.White.copy(alpha = 0.9f), elevation = 30.dp)),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.12f),
    ) {
        Row(
            Modifier.padding(horizontal = 22.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (icon != null) Icon(icon, null, modifier = Modifier.size(20.dp))
            if (iconRes != null) Icon(androidx.compose.ui.res.painterResource(iconRes), null, modifier = Modifier.size(20.dp))
            Text(text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }
}

private val focusBorder = Border(BorderStroke(3.dp, Color.White), shape = RoundedCornerShape(10.dp))

/** Poster card 2:3 with rating, NEW badge, title and optional progress. */
@Composable
fun PosterCard(
    m: Media,
    width: Dp = 150.dp,
    progress: Float = 0f,
    onFocus: (Media) -> Unit = {},
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    Column(Modifier.width(width)) {
        Surface(
            onClick = onClick,
            onLongClick = onLongClick,
            modifier = Modifier.fillMaxWidth().aspectRatio(2f / 3f).onFocusChanged { if (it.isFocused) { onFocus(m); Prefetch.focus(m) } },
            shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(10.dp)),
            colors = ClickableSurfaceDefaults.colors(containerColor = C.card, focusedContainerColor = C.card),
            border = ClickableSurfaceDefaults.border(focusedBorder = focusBorder),
            scale = ClickableSurfaceDefaults.scale(focusedScale = 1.08f),
        ) {
            Box(Modifier.fillMaxSize()) {
                Text(
                    m.name, color = C.muted, fontSize = 13.sp, maxLines = 4,
                    modifier = Modifier.align(Alignment.Center).padding(8.dp),
                )
                // TMDB's poster when it has one; skip coroutine work completely if TMDB is off or already cached.
                val cachedPoster = if (Tmdb.enabled) Tmdb.knownPoster(m) else ""
                val tmdbPoster by if (Tmdb.enabled && cachedPoster == null) {
                    produceState<String?>(null, m.key) {
                        delay(50) // debounce fast remote scrolling before hitting TMDB
                        value = Tmdb.poster(m).orEmpty()
                    }
                } else {
                    androidx.compose.runtime.remember(m.key, cachedPoster) { androidx.compose.runtime.mutableStateOf(cachedPoster) }
                }
                val pic = when {
                    !Tmdb.enabled -> m.image
                    tmdbPoster.isNullOrEmpty() -> m.image
                    else -> tmdbPoster
                }
                val ctx = androidx.compose.ui.platform.LocalContext.current
                val req = androidx.compose.runtime.remember(pic) {
                    pic?.let {
                        ImageRequest.Builder(ctx)
                            .data(it)
                            .size(240, 360)
                            .precision(Precision.INEXACT)
                            .build()
                    }
                }
                if (req != null) AsyncImage(req, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                Box(
                    Modifier.fillMaxWidth().fillMaxHeight(0.45f).align(Alignment.BottomCenter)
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xE6000000)))),
                )
                Text(
                    m.name, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.align(Alignment.BottomStart).padding(horizontal = 8.dp, vertical = if (progress > 0) 10.dp else 6.dp),
                )
                Row(
                    Modifier.align(Alignment.TopStart).padding(6.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (m.isNew) Badge(tr("جديد", "NEW"), C.red)
                }
                if (m.rating > 0) {
                    Box(Modifier.align(Alignment.TopEnd).padding(6.dp)) { Badge("★ ${ratingText(m.rating)}", Color(0xCC000000)) }
                }
                if (progress > 0) ProgressLine(progress, Modifier.align(Alignment.BottomCenter))
            }
        }
    }
}

@Composable
fun ProgressLine(p: Float, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(4.dp).background(Color(0x66FFFFFF))) {
        Box(Modifier.fillMaxWidth(p.coerceIn(0f, 1f)).fillMaxHeight().background(C.red))
    }
}

/** Landscape card for continue-watching, episodes and channels. */
@Composable
fun WideCard(
    title: String,
    subtitle: String,
    image: String?,
    width: Dp = 260.dp,
    progress: Float = 0f,
    fit: Boolean = false,
    onFocus: () -> Unit = {},
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = Modifier.width(width).aspectRatio(16f / 9f).onFocusChanged { if (it.isFocused) onFocus() },
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(10.dp)),
        colors = ClickableSurfaceDefaults.colors(containerColor = C.card, focusedContainerColor = C.card),
        border = ClickableSurfaceDefaults.border(focusedBorder = focusBorder),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.07f),
    ) {
        Box(Modifier.fillMaxSize()) {
            val ctx = androidx.compose.ui.platform.LocalContext.current
            val req = androidx.compose.runtime.remember(image, fit) {
                image?.let {
                    ImageRequest.Builder(ctx)
                        .data(it)
                        .size(if (fit) 220 else 420, if (fit) 124 else 236)
                        .precision(Precision.INEXACT)
                        .build()
                }
            }
            if (req != null) AsyncImage(
                req, null, contentScale = if (fit) ContentScale.Fit else ContentScale.Crop,
                modifier = Modifier.fillMaxSize().padding(if (fit) 18.dp else 0.dp),
            )
            Box(
                Modifier.fillMaxWidth().fillMaxHeight(0.6f).align(Alignment.BottomCenter)
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xEE000000)))),
            )
            Column(Modifier.align(Alignment.BottomStart).padding(horizontal = 10.dp, vertical = if (progress > 0) 10.dp else 7.dp)) {
                Text(title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (subtitle.isNotBlank()) Text(subtitle, color = C.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (progress > 0) ProgressLine(progress, Modifier.align(Alignment.BottomCenter))
        }
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = modifier.padding(bottom = 10.dp))
}

/** A titled horizontal row of posters. */
@Composable
fun PosterRow(
    title: String,
    items: List<Media>,
    prefs: Prefs,
    onFocus: (Media) -> Unit = {},
    onClick: (Media) -> Unit,
) {
    if (items.isEmpty()) return
    Column(Modifier.padding(top = 18.dp)) {
        SectionTitle(title, Modifier.padding(start = 48.dp))
        LazyRow(
            contentPadding = PaddingValues(horizontal = 48.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            items(items, key = { it.key }) { m ->
                PosterCard(m, progress = prefs.progress(m), onFocus = onFocus) { onClick(m) }
            }
        }
    }
}

/** Full-screen backdrop that fades into the background on the reading side and the bottom. */
@Composable
fun BackdropImage(url: String?, modifier: Modifier = Modifier, strength: Float = 1f, cache: Boolean = true, light: Boolean = false, under: String? = null, video: @Composable () -> Unit = {}) {
    if (light) return LightBackdrop(url, under, modifier)
    val rtl = Lang.ar
    // One offscreen layer: the picture and its two gradients are blended once, then the TV only blits the result
    // while the rows above scroll (three full-screen blends per frame were too much for a weak GPU).
    // Never with a video on top (the trailer's WebView): an offscreen layer around it makes every video frame re-render the whole stack.
    Box(modifier.fillMaxSize().then(if (cache) Modifier.graphicsLayer(compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen) else Modifier)) {
        val ctx = androidx.compose.ui.platform.LocalContext.current
        val req = androidx.compose.runtime.remember(url) {
            url?.let { ImageRequest.Builder(ctx).data(it).size(1280, 720).precision(Precision.INEXACT).build() }
        }
        if (req != null) AsyncImage(req, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        video()
        val side = listOf(C.bg.copy(alpha = (0.98f * strength).coerceIn(0f, 1f)), C.bg.copy(alpha = (0.75f * strength).coerceIn(0f, 1f)), Color.Transparent)
        Box(
            Modifier.fillMaxSize().background(
                Brush.horizontalGradient(if (rtl) side.reversed() else side),
            ),
        )
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(listOf(C.bg.copy(alpha = 0.85f), Color.Transparent, Color.Transparent, C.bg)),
            ),
        )
    }
}

/**
 * The home hero's backdrop, like the big streaming apps: the picture stays clear over most of the screen; only the
 * reading side (where the title and plot sit) and the bottom (where the rows sit) fade into the background.
 */
@Composable
private fun LightBackdrop(url: String?, under: String?, modifier: Modifier) {
    val rtl = Lang.ar
    fun side(p: Float) = if (rtl) 1f - p else p
    val sideStops = listOf(
        0f to C.bg.copy(alpha = 0.92f), 0.28f to C.bg.copy(alpha = 0.72f), 0.5f to C.bg.copy(alpha = 0.25f), 0.62f to Color.Transparent,
    ).map { (p, c) -> side(p) to c }.sortedBy { it.first }.toTypedArray()
    val vertStops = arrayOf(
        0f to C.bg.copy(alpha = 0.55f), 0.16f to Color.Transparent, 0.58f to Color.Transparent, 0.8f to C.bg.copy(alpha = 0.85f), 1f to C.bg,
    )
    Box(modifier.fillMaxSize().graphicsLayer(compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen)) {
        val ctx = androidx.compose.ui.platform.LocalContext.current
        val underReq = androidx.compose.runtime.remember(under) {
            under?.let { ImageRequest.Builder(ctx).data(it).size(1280, 720).precision(Precision.INEXACT).build() }
        }
        val urlReq = androidx.compose.runtime.remember(url) {
            url?.let { ImageRequest.Builder(ctx).data(it).size(1280, 720).precision(Precision.INEXACT).build() }
        }
        // The provider's picture underneath, so the hero is never black while the sharp one decodes.
        if (underReq != null && under != url) AsyncImage(underReq, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        if (urlReq != null) AsyncImage(urlReq, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(*sideStops)))
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(*vertStops)))
    }
}

@Composable
fun Gap(w: Dp = 0.dp, h: Dp = 0.dp) = Spacer(Modifier.width(w).height(h))

/** A button that opens a list to choose from (sort order, rating, year…). */
@Composable
fun <T> DropDown(label: String, options: List<T>, selected: T, text: (T) -> String, onSelect: (T) -> Unit) {
    var open by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    val density = androidx.compose.ui.platform.LocalDensity.current
    Box {
        PillButton("$label: ${text(selected)}  ▾") { open = true }
        if (open) {
            androidx.compose.ui.window.Popup(
                alignment = Alignment.TopStart,
                offset = androidx.compose.ui.unit.IntOffset(0, with(density) { 58.dp.roundToPx() }),
                onDismissRequest = { open = false },
                properties = androidx.compose.ui.window.PopupProperties(focusable = true),
            ) {
                val first = androidx.compose.runtime.remember { androidx.compose.ui.focus.FocusRequester() }
                androidx.compose.runtime.LaunchedEffect(Unit) {
                    kotlinx.coroutines.delay(60)
                    runCatching { first.requestFocus() }
                }
                Column(
                    Modifier.width(320.dp).clip(RoundedCornerShape(14.dp)).background(Color(0xF71C1C24))
                        .androidx_border()
                        .padding(8.dp),
                ) {
                    options.forEach { o ->
                        Surface(
                            onClick = { onSelect(o); open = false },
                            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)
                                .then(if (o == selected) Modifier.focusRequester(first) else Modifier),
                            shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(10.dp)),
                            colors = ClickableSurfaceDefaults.colors(
                                containerColor = if (o == selected) C.red.copy(alpha = 0.8f) else Color.Transparent,
                                contentColor = Color.White, focusedContainerColor = Color.White, focusedContentColor = Color.Black,
                            ),
                            scale = ClickableSurfaceDefaults.scale(focusedScale = 1.02f),
                        ) {
                            Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(text(o), fontSize = 17.sp, modifier = Modifier.weight(1f))
                                if (o == selected) Text("✓", fontSize = 17.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun Modifier.androidx_border() = this.then(
    Modifier.border(1.dp, Color(0xFF3A3A46), RoundedCornerShape(14.dp)),
)

/**
 * Netflix-style focus: the scroll keeps the focused item at a fixed distance from the start
 * instead of nudging it just into view, so rows and cards always land in the same place.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private class PinSpec(private val leadPx: Float) : androidx.compose.foundation.gestures.BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = offset - leadPx
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun PinnedColumn(lead: Dp, content: @Composable () -> Unit) {
    val px = with(androidx.compose.ui.platform.LocalDensity.current) { lead.toPx() }
    androidx.compose.runtime.CompositionLocalProvider(
        androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides androidx.compose.runtime.remember(px) { PinSpec(px) },
        content = content,
    )
}

/** Same for a horizontal row: the focused card stays at the row's start, like Netflix. */
@Composable
fun PinnedRow(content: @Composable () -> Unit) = PinnedColumn(48.dp, content)
