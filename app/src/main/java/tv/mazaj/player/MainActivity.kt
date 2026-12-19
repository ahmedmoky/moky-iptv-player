package tv.mazaj.player

import android.app.Activity
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.focusProperties
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.DrawerValue
import androidx.tv.material3.Icon
import androidx.tv.material3.ModalNavigationDrawer
import androidx.tv.material3.NavigationDrawerItem
import androidx.tv.material3.NavigationDrawerItemDefaults
import androidx.tv.material3.Text
import androidx.tv.material3.rememberDrawerState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class Screen { HOME, LIVE, GUIDE, MOVIES, SERIES, SEARCH, FAVORITES, SETTINGS }

class MainActivity : BaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!requireAccount()) return
        setContent { MokyTheme { App(this) } }
    }
}

@Composable
fun App(act: Activity) {
    val cats by Repo.catalogs.collectAsState()
    // With a copy on disk the menu opens at once and the lists fill in within a few seconds.
    val cached = remember { Repo.hasCache(act) }
    if (cached) LaunchedEffect(Unit) {
        val fresh = Repo.cacheFresh(act)
        if (Repo.catalogs.value.size < 3) {
            val ok = runCatching { Repo.load(act, network = false) }.isSuccess
            if (!ok) runCatching { Repo.load(act, network = true) }
        }
        if (!fresh) runCatching { Repo.load(act, network = true) }
    }
    if (cats.size < 3 && !cached) Loading(act) else Shell(act)
}

/** First run: the catalogue from the server, with an animated logo and a real progress bar. */
@Composable
fun Loading(act: Activity) {
    var done by remember { mutableIntStateOf(0) }
    var steps by remember { mutableStateOf(listOf<String>()) }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(attempt) {
        error = null
        try {
            Repo.load(act, network = false) { s -> act.runOnUiThread { steps = steps + s; done++ } }
        } catch (e: Exception) {
            error = e.message ?: e.javaClass.simpleName
        }
    }
    val pulse = rememberInfiniteTransition(label = "pulse")
    val scale by pulse.animateFloat(1f, 1.06f, infiniteRepeatable(tween(900, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "s")
    val shimmer by pulse.animateFloat(-0.4f, 1.4f, infiniteRepeatable(tween(1400, easing = LinearEasing)), label = "sh")
    // Each list counts a third; inside a third the bar keeps creeping so it never looks stuck.
    val creep by pulse.animateFloat(0f, 0.3f, infiniteRepeatable(tween(6000, easing = LinearEasing), RepeatMode.Restart), label = "c")
    val target = ((done + if (done < 3) creep else 0f) / 3f).coerceIn(0.03f, 1f)
    val progress by animateFloatAsState(target, tween(600), label = "p")

    Box(Modifier.fillMaxSize().background(Brush.radialGradient(listOf(Color(0xFF2A0508), C.bg), radius = 1400f)), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.scale(scale)) { Logo(64) }
            Gap(h = 40.dp)
            if (error == null) {
                Box(Modifier.width(520.dp).height(8.dp).clip(RoundedCornerShape(4.dp)).background(Color(0xFF2A2A33))) {
                    Box(Modifier.fillMaxWidth(progress).fillMaxHeight().clip(RoundedCornerShape(4.dp)).background(C.red))
                    Box(
                        Modifier.fillMaxWidth(0.25f).fillMaxHeight()
                            .offset(x = (520 * shimmer).dp - 65.dp)
                            .background(Brush.horizontalGradient(listOf(Color.Transparent, Color(0x55FFFFFF), Color.Transparent))),
                    )
                }
                Gap(h = 16.dp)
                Text(
                    "${tr("جاري تجهيز المحتوى", "Getting your content ready")}  ${(progress * 100).toInt()}%",
                    color = C.muted, fontSize = 18.sp,
                )
                Gap(h = 8.dp)
                Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                    steps.forEach { Text(it, color = C.green, fontSize = 16.sp) }
                }
            } else {
                Text(tr("تعذر الاتصال بالسيرفر", "Could not reach the server"), color = Color.White, fontSize = 22.sp)
                Text(error ?: "", color = C.muted, fontSize = 16.sp)
                Gap(h = 20.dp)
                PillButton(tr("إعادة المحاولة", "Retry"), primary = true) { steps = emptyList(); done = 0; attempt++ }
            }
        }
    }
}

@Composable
fun Logo(size: Int = 30) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("MOKY", color = C.red, fontSize = size.sp, fontWeight = FontWeight.Black)
            Text(" IPTV", color = Color.White, fontSize = size.sp, fontWeight = FontWeight.Black)
        }
    }
}

private data class NavItem(val screen: Screen, val ar: String, val en: String, val icon: ImageVector? = null, val res: Int = 0)

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun Shell(act: Activity) {
    val prefs = remember { Prefs(act) }
    // The programme guide is one small file: fetch it in the background so TV Guide opens instantly.
    LaunchedEffect(Unit) { delay(4000); runCatching { Xmltv.load(act) } }
    var screen by remember { mutableStateOf(Screen.HOME) }
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val nav = remember {
        listOf(
            NavItem(Screen.HOME, "الرئيسية", "Home", Icons.Filled.Home),
            NavItem(Screen.LIVE, "البث المباشر", "Live TV", res = R.drawable.ic_live),
            NavItem(Screen.GUIDE, "دليل البرامج", "TV Guide", Icons.Filled.DateRange),
            NavItem(Screen.MOVIES, "الأفلام", "Movies", res = R.drawable.ic_movie),
            NavItem(Screen.SERIES, "المسلسلات", "Series", res = R.drawable.ic_series),
            NavItem(Screen.SEARCH, "بحث", "Search", Icons.Filled.Search),
            NavItem(Screen.FAVORITES, "قائمتي", "My List", Icons.Filled.Favorite),
            NavItem(Screen.SETTINGS, "الإعدادات", "Settings", Icons.Filled.Settings),
        )
    }
    BackHandler(enabled = screen != Screen.HOME) { screen = Screen.HOME }
    // Entering the menu lands on the current screen's item (Home on the home screen), not on whichever item
    // happens to be nearest the focus (that was Settings, at the bottom).
    val navFocus = remember { List(nav.size) { FocusRequester() } }

    ModalNavigationDrawer(
        drawerState = drawer,
        drawerContent = { _ ->
            Column(
                Modifier.fillMaxHeight().background(C.panel).padding(horizontal = 12.dp, vertical = 20.dp)
                    .focusProperties { enter = { navFocus[nav.indexOfFirst { it.screen == screen }.coerceAtLeast(0)] } }
                    .focusGroup(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    Modifier.padding(start = 8.dp, bottom = 18.dp).size(44.dp).clip(RoundedCornerShape(12.dp)).background(C.red),
                    contentAlignment = Alignment.Center,
                ) { Text("M", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Black) }
                nav.forEachIndexed { i, item ->
                    NavigationDrawerItem(
                        selected = screen == item.screen,
                        onClick = { screen = item.screen },
                        modifier = Modifier.focusRequester(navFocus[i]),
                        leadingContent = {
                            if (item.icon != null) Icon(item.icon, null)
                            else Icon(painterResource(item.res), null, modifier = Modifier.size(24.dp))
                        },
                        colors = NavigationDrawerItemDefaults.colors(
                            selectedContainerColor = C.red.copy(alpha = 0.85f),
                            selectedContentColor = Color.White,
                            focusedContainerColor = Color.White,
                            focusedContentColor = Color.Black,
                            contentColor = C.muted,
                        ),
                    ) { Text(tr(item.ar, item.en), fontSize = 17.sp) }
                }
            }
        },
    ) {
        Box(Modifier.fillMaxSize().background(C.bg).padding(start = 76.dp)) {
            when (screen) {
                Screen.HOME -> HomeScreen(act, prefs)
                Screen.LIVE -> LiveScreen(act, prefs)
                Screen.GUIDE -> GuideScreen(act, prefs)
                Screen.MOVIES -> CatalogScreen(act, prefs, Kind.MOVIE)
                Screen.SERIES -> CatalogScreen(act, prefs, Kind.SERIES)
                Screen.SEARCH -> SearchScreen(act, prefs)
                Screen.FAVORITES -> FavoritesScreen(act, prefs)
                Screen.SETTINGS -> SettingsScreen(act, prefs)
            }
        }
    }
}

@Composable
fun TopBar(prefs: Prefs) {
    var now by remember { mutableStateOf(Date()) }
    LaunchedEffect(Unit) { while (true) { now = Date(); delay(20_000) } }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 48.dp, vertical = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Logo(28)
        Box(Modifier.weight(1f))
        Text(
            "${prefs.user}   •   ${tr("ينتهي", "Expires")} ${prefs.expires}   •   " +
                SimpleDateFormat("h:mm a", Locale(if (Lang.ar) "ar" else "en")).format(now),
            color = C.muted, fontSize = 15.sp,
        )
    }
}

/** A row of the home screen; computed once per catalogue, never on a key press. */
private data class HomeRow(val title: String, val items: List<Media>, val wide: Boolean = false, val channels: Boolean = false)

/** Netflix-style home: the focused (or featured) title fills the top, the focused row slides up under it. */
@Composable
fun HomeScreen(act: Activity, prefs: Prefs) {
    val cats by Repo.catalogs.collectAsState()
    var version by remember { mutableIntStateOf(0) }
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(owner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) version++ }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    val featured = remember(cats[Kind.MOVIE]?.items, cats[Kind.SERIES]?.items) {
        (Repo.recent(Kind.MOVIE, 8) + Repo.recent(Kind.SERIES, 6)).filter { it.image != null }.shuffled().take(8)
    }
    val rows = remember(cats, version) {
        val favs = prefs.favorites()
        val cont = prefs.continueList()
        listOf(
            HomeRow(tr("متابعة المشاهدة", "Continue watching"), cont, wide = true),
            HomeRow(tr("قنواتي المفضلة", "Favorite channels"), favs.filter { it.kind == Kind.LIVE }, channels = true),
            HomeRow(tr("أُضيف حديثاً — أفلام", "Recently added movies"), Repo.recent(Kind.MOVIE)),
            HomeRow(tr("أُضيف حديثاً — مسلسلات", "Recently added series"), Repo.recent(Kind.SERIES)),
            HomeRow(tr("قائمتي", "My List"), favs.filter { it.kind != Kind.LIVE }),
            HomeRow(tr("الأعلى تقييماً — أفلام", "Top rated movies"), Repo.topRated(Kind.MOVIE)),
            HomeRow(tr("الأعلى تقييماً — مسلسلات", "Top rated series"), Repo.topRated(Kind.SERIES)),
        ).filter { it.items.isNotEmpty() }
    }
    LaunchedEffect(rows) {
        val top = rows.filter { !it.channels }.take(3).flatMap { it.items.take(8) }
        preloadPosters(act, top)
    }
    var hero by remember { mutableIntStateOf(0) }
    var focused by remember { mutableStateOf<Media?>(null) }
    var shownFocus by remember { mutableStateOf<Media?>(null) }
    var inRows by remember { mutableStateOf(false) }
    var focusedRow by remember { mutableIntStateOf(-1) }
    val details = remember { mutableStateMapOf<String, Details>() }
    val firstFocus = remember { FocusRequester() }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()

    LaunchedEffect(featured, inRows) {
        while (!inRows && featured.size > 1) {
            delay(8_000)
            hero = (hero + 1) % featured.size
        }
    }
    // The big backdrop follows focus only once the remote settles, so fast scrolling stays smooth.
    LaunchedEffect(focused) {
        delay(180)
        shownFocus = focused
    }
    val shown = if (inRows) shownFocus else featured.getOrNull(hero)
    LaunchedEffect(shown?.key) {
        val m = shown ?: return@LaunchedEffect
        if (m.kind == Kind.MOVIE && details[m.key] == null) {
            delay(400)
            runCatching { withContext(Dispatchers.IO) { Repo.api.movieDetails(m) } }.getOrNull()?.let { details[m.key] = it }
        }
    }
    LaunchedEffect(Unit) { delay(300); runCatching { firstFocus.requestFocus() } }

    // Sharp TMDB backdrops: fetched (and their pictures downloaded) for every featured title up front, so the hero
    // never swaps a blurry picture for a sharp one while it is on screen; for row titles, once the focus settles.
    val art = remember { mutableStateMapOf<String, String>() }
    // Only the hero on screen and the next one: all of them at once held back the rows' posters at start.
    LaunchedEffect(featured, hero) {
        val loader = coil.Coil.imageLoader(act)
        listOfNotNull(featured.getOrNull(hero), featured.getOrNull((hero + 1) % featured.size.coerceAtLeast(1))).distinct().forEach { f ->
            if (art[f.key] == null) Tmdb.backdrop(f)?.let { url ->
                // Decode at 720p RGB_565 (~1.8 MB) into memory + disk so hero switches are instantaneous.
                loader.execute(
                    coil.request.ImageRequest.Builder(act).data(url).size(1280, 720)
                        .precision(coil.size.Precision.INEXACT).build(),
                )
                art[f.key] = url
            }
        }
    }
    LaunchedEffect(shown?.key) {
        val m = shown ?: return@LaunchedEffect
        if (art[m.key] == null) { delay(350); Tmdb.backdrop(m)?.let { art[m.key] = it } }
    }

    Box(Modifier.fillMaxSize()) {
        // No crossfade: blending two full-screen backdrops on every change is what a weak TV GPU chokes on.
        val m0 = shown
        if (m0 != null) {
            val provider = details[m0.key]?.backdrop ?: m0.backdrop ?: m0.image
            BackdropImage(art[m0.key] ?: provider, light = true, under = provider)
        }
        Column(Modifier.fillMaxSize()) {
            TopBar(prefs)
            // On the hero: a tall title block. In the rows: one row only, at the bottom, and the picture fills the rest.
            // Switched, not animated: animating a height re-lays out the whole screen on every frame.
            if (inRows) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.BottomStart) {
                    HeroInfo(shown, details[shown?.key ?: ""], Modifier.padding(bottom = 6.dp))
                }
            } else {
                HeroInfo(shown, details[shown?.key ?: ""], Modifier.height(400.dp))
            }
            if (!inRows && featured.size > 1) {
                Row(Modifier.padding(start = 48.dp, top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    featured.indices.forEach { i ->
                        Box(
                            Modifier.size(width = if (i == hero) 22.dp else 8.dp, height = 8.dp).clip(CircleShape)
                                .background(if (i == hero) Color.White else Color(0x66FFFFFF)),
                        )
                    }
                }
            }
            PinnedColumn(56.dp) {
            LazyColumn(
                // In the rows the list is exactly one row tall: the focused row's title and cards, nothing more.
                (if (inRows) Modifier.height(ONE_ROW) else Modifier.weight(1f)).fillMaxWidth(),
                state = list,
                contentPadding = PaddingValues(bottom = 400.dp),
            ) {
                item(key = "buttons") {
                    val m = featured.getOrNull(hero)
                    Row(
                        Modifier.padding(start = 48.dp, top = 14.dp).alpha(if (inRows) 0f else 1f).onFocusChanged {
                            if (it.hasFocus) inRows = false
                        },
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        PillButton(
                            tr("شاهد الآن", "Watch now"), Modifier.focusRequester(firstFocus),
                            icon = Icons.Filled.PlayArrow, primary = true,
                        ) {
                            m?.let {
                                if (it.kind == Kind.MOVIE && !prefs.locked) {
                                    Nav.markAllowed(it.key)
                                    Nav.play(act, it, resume = true)
                                } else Nav.open(act, it)
                            }
                        }
                        PillButton(tr("التفاصيل", "More info"), icon = Icons.Filled.Info) { m?.let { Nav.open(act, it) } }
                        val fav = m != null && prefs.isFav(m)
                        PillButton(
                            if (fav) tr("في قائمتي", "In My List") else tr("قائمتي", "My List"),
                            icon = if (fav) Icons.Filled.Check else Icons.Filled.Add,
                        ) { m?.let { prefs.toggleFav(it); version++ } }
                    }
                }
                rows.forEachIndexed { i, row ->
                    item(key = row.title) {
                        // Only the row in focus is drawn while in the rows; the others stay focusable, so Down/Up still move.
                        Column(Modifier.padding(top = 22.dp).alpha(if (inRows && focusedRow != i) 0f else 1f)) {
                            SectionTitle(row.title, Modifier.padding(start = 48.dp))
                            PinnedRow {
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 48.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                            ) {
                                items(row.items, key = { it.key }) { m ->
                                    val onFocus = { focused = m; inRows = true; focusedRow = i }
                                    when {
                                        row.channels -> WideCard(m.name, "", m.image, width = 220.dp, fit = true, onFocus = onFocus) {
                                            Nav.open(act, m, row.items)
                                        }
                                        row.wide -> WideCard(
                                            if (m.kind == Kind.EPISODE) m.seriesName else m.name,
                                            if (m.kind == Kind.EPISODE) "S${m.season} E${m.episode} · ${m.name}" else tr("فيلم", "Movie"),
                                            m.image, progress = prefs.progress(m), onFocus = onFocus,
                                        ) { Nav.open(act, m) }
                                        else -> PosterCard(m, progress = prefs.progress(m), onFocus = { onFocus() }) { Nav.open(act, m) }
                                    }
                                }
                            }
                            }
                        }
                    }
                }
            }
            }
        }
    }
}

/** Height of the home list while in the rows: the 56 dp the focused row is pinned at (its title) + a poster + its focus zoom. */
private val ONE_ROW = 300.dp

@Composable
fun ChannelRow(act: Activity, title: String, list: List<Media>, onFocus: (Media) -> Unit) {
    if (list.isEmpty()) return
    Column(Modifier.padding(top = 18.dp)) {
        SectionTitle(title, Modifier.padding(start = 48.dp))
        LazyRow(
            contentPadding = PaddingValues(horizontal = 48.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            items(list, key = { it.key }) { m ->
                WideCard(m.name, "", m.image, width = 220.dp, fit = true, onFocus = { onFocus(m) }) { Nav.open(act, m, list) }
            }
        }
    }
}

/** Title, rating, year, genre and plot of the title in focus. */
@Composable
fun HeroInfo(m: Media?, d: Details?, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth(0.62f).padding(horizontal = 48.dp), verticalArrangement = Arrangement.Bottom) {
        if (m == null) return@Column
        Text(
            if (m.kind == Kind.SERIES) tr("مسلسل", "SERIES") else if (m.kind == Kind.LIVE) tr("قناة", "CHANNEL") else tr("فيلم", "FILM"),
            color = C.red, fontSize = 14.sp, fontWeight = FontWeight.Bold,
        )
        Text(
            if (m.kind == Kind.EPISODE) m.seriesName else m.name,
            color = Color.White, fontSize = 38.sp, fontWeight = FontWeight.Black, maxLines = 2, overflow = TextOverflow.Ellipsis,
            lineHeight = 42.sp,
        )
        Gap(h = 8.dp)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            val r = d?.rating ?: m.rating
            if (r > 0) {
                Stars(r)
                Text("${ratingText(r)}/10", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            }
            (d?.year ?: m.year).takeIf { it.isNotBlank() }?.let { Text(it, color = C.muted, fontSize = 16.sp) }
            d?.duration?.takeIf { it.isNotBlank() }?.let { Text(it, color = C.muted, fontSize = 16.sp) }
            (d?.genre ?: m.genre).takeIf { it.isNotBlank() }?.let {
                Text(it, color = C.muted, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Gap(h = 10.dp)
        val plot = d?.plot?.ifBlank { null } ?: m.plot
        if (plot.isNotBlank()) Text(
            plot, color = Color(0xFFDDDDDD), fontSize = 16.sp, maxLines = 3, overflow = TextOverflow.Ellipsis, lineHeight = 22.sp,
        )
    }
}

@Composable
fun EmptyState(text: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text, color = C.muted, fontSize = 20.sp)
    }
}

@Composable
fun ScreenTitle(text: String, extra: String = "") {
    Row(Modifier.padding(start = 48.dp, top = 28.dp, bottom = 14.dp, end = 48.dp), verticalAlignment = Alignment.Bottom) {
        Text(text, color = Color.White, fontSize = 32.sp, fontWeight = FontWeight.Black)
        if (extra.isNotBlank()) Text("   $extra", color = C.muted, fontSize = 16.sp)
    }
}
