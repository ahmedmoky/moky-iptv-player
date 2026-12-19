package tv.mazaj.player

import android.app.Activity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Calendar

const val CAT_ALL = "__all"
const val CAT_RECENT = "__recent"
const val CAT_TOP = "__top"
const val CAT_FAV = "__fav"
const val CAT_CONT = "__cont"
const val CAT_RECENT_LIVE = "__recent_live"
const val CAT_4K = "__4k"


/** A film or series is "4K" when its name (or its provider category) says 4K / UHD / 2160. */
private val K4 = Regex("""(^|[^a-z0-9])(4k|uhd|2160p?)([^a-z0-9]|$)""")

fun is4k(m: Media, k4Cats: Set<String>): Boolean =
    m.categoryId in k4Cats || K4.containsMatchIn(m.name.lowercase())

private fun k4Categories(kind: Kind): Set<String> =
    Repo.categories(kind).filter { K4.containsMatchIn(it.name.lowercase()) }.map { it.id }.toSet()

/** The 4K titles of a catalogue, found once per catalogue (a scan of every name), not on every return to the screen. */
private class K4Info(val items: List<Media>, val titles: List<Media>)
private val k4Memo = java.util.concurrent.ConcurrentHashMap<Kind, K4Info>()
fun k4Titles(kind: Kind): List<Media> {
    val items = Repo.items(kind)
    k4Memo[kind]?.takeIf { it.items === items }?.let { return it.titles }
    val cats = k4Categories(kind)
    return items.filter { is4k(it, cats) }.also { k4Memo[kind] = K4Info(items, it) }
}
/** The categories a section shows first, before the provider's own. */
fun virtualCategories(kind: Kind, prefs: Prefs): List<Category> {
    val items = Repo.items(kind)
    val favs = prefs.favorites().count { it.kind == kind }
    val l = mutableListOf(Category(CAT_ALL, tr("الكل", "All"), items.size))
    if (kind == Kind.LIVE) {
        l.add(0, Category(CAT_FAV, tr("المفضلة", "Favorites"), favs))
        l.add(1, Category(CAT_RECENT_LIVE, tr("شاهدتها مؤخراً", "Recently watched"), prefs.recentLive().size))
    } else {
        l += Category(CAT_RECENT, tr("أُضيف حديثاً", "Recently added"), minOf(items.size, 200))
        l += Category(CAT_TOP, tr("الأعلى تقييماً", "Top rated"), items.count { it.rating >= 7 })
        l += Category(CAT_FAV, tr("قائمتي", "My List"), favs)
        val cont = prefs.continueList().count { it.kind == kind || (kind == Kind.SERIES && it.kind == Kind.EPISODE) }
        if (cont > 0) l.add(0, Category(CAT_CONT, tr("متابعة المشاهدة", "Continue watching"), cont))
        val n4 = k4Titles(kind).size
        if (n4 > 0) l.add(l.indexOfFirst { it.id == CAT_ALL } + 1, Category(CAT_4K, "4K", n4))
    }
    return l
}

fun categoryItems(kind: Kind, catId: String, prefs: Prefs): List<Media> {
    val items = Repo.items(kind)
    return when (catId) {
        CAT_ALL -> items
        CAT_4K -> k4Titles(kind).sortedByDescending { it.added }
        CAT_RECENT -> items.sortedByDescending { it.added }.take(200)
        CAT_TOP -> items.filter { it.rating >= 7 }.sortedByDescending { it.rating }
        CAT_FAV -> prefs.favorites().filter { it.kind == kind }
        CAT_RECENT_LIVE -> prefs.recentLive()
        CAT_CONT -> {
            val keys = prefs.continueList()
            if (kind == Kind.SERIES) {
                val ids = keys.mapNotNull { it.seriesId.ifBlank { null } }.toSet()
                items.filter { it.id in ids }
            } else keys.filter { it.kind == kind }
        }
        else -> items.filter { it.categoryId == catId }
    }
}

private val RATINGS = listOf(0, 5, 6, 7, 8)

/** Movies or series: categories on the side, a poster grid with sort and filters. */
@Composable
fun CatalogScreen(act: Activity, prefs: Prefs, kind: Kind) {
    val cats by Repo.catalogs.collectAsState()
    // Re-read the watch history when coming back from the player, so "Continue watching" is always current.
    var historyTick by remember { mutableIntStateOf(0) }
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(owner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) historyTick++ }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    val categories = remember(cats, historyTick) { virtualCategories(kind, prefs) + Repo.categories(kind) }
    // Opens on "Continue watching" when there is something to continue.
    val startCat = remember { if (categories.any { it.id == CAT_CONT }) CAT_CONT else CAT_ALL }
    var selected by remember { mutableStateOf(startCat) }
    var pending by remember { mutableStateOf(startCat) }
    var sort by remember { mutableStateOf(Sort.entries[prefs.sort(kind).coerceIn(0, Sort.entries.size - 1)]) }
    var minRating by remember { mutableIntStateOf(0) }
    val years = remember {
        val y = Calendar.getInstance().get(Calendar.YEAR)
        listOf("", "$y", "${y - 1}", "2020s", "2010s", "older")
    }
    var year by remember { mutableIntStateOf(0) }
    val first = remember { FocusRequester() }
    val grid = rememberLazyGridState()

    LaunchedEffect(pending) {
        delay(250)
        if (selected != pending) {
            selected = pending
            grid.scrollToItem(0)
        }
    }
    LaunchedEffect(Unit) { delay(250); runCatching { first.requestFocus() } }

    var query by remember { mutableStateOf("") }
    var typing by remember { mutableStateOf(false) }
    val shown = remember(cats, selected, sort, minRating, year, query, historyTick) {
        var l = if (query.isNotBlank()) Repo.items(kind) else categoryItems(kind, selected, prefs)
        val qk = searchKey(query.trim())
        if (qk.isNotEmpty()) l = l.filter { searchKey(it.name).contains(qk) }
        if (minRating > 0) l = l.filter { it.rating >= minRating }
        val yv = years[year]
        if (yv.isNotEmpty()) l = l.filter {
            val y = it.year.toIntOrNull() ?: 0
            when (yv) {
                "2020s" -> y in 2020..2029
                "2010s" -> y in 2010..2019
                "older" -> y in 1..2009
                else -> it.year == yv
            }
        }
        Repo.sorted(l, sort)
    }

    // Preload visible and upcoming posters ahead of scrolling (TMDB lookups + image decoding in parallel).
    LaunchedEffect(grid.firstVisibleItemIndex, shown) {
        if (shown.isEmpty()) return@LaunchedEffect
        val start = grid.firstVisibleItemIndex.coerceIn(0, shown.size - 1)
        val end = (start + 24).coerceAtMost(shown.size)
        val batch = shown.subList(start, end)
        preloadPosters(act, batch)
        if (Tmdb.enabled) {
            coroutineScope {
                batch.forEach { m ->
                    if (Tmdb.knownPoster(m) == null) {
                        launch(Dispatchers.IO) {
                            Tmdb.poster(m)?.let { url ->
                                coil.Coil.imageLoader(act).enqueue(
                                    coil.request.ImageRequest.Builder(act)
                                        .data(url)
                                        .size(240, 360)
                                        .precision(coil.size.Precision.INEXACT)
                                        .build(),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    Row(Modifier.fillMaxSize()) {
        // Categories
        Column(Modifier.width(300.dp).fillMaxHeight().background(C.panel)) {
            Text(
                if (kind == Kind.MOVIE) tr("الأفلام", "Movies") else tr("المسلسلات", "Series"),
                color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Black,
                modifier = Modifier.padding(start = 24.dp, top = 28.dp, bottom = 12.dp),
            )
            LazyColumn(contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
                items(categories, key = { it.id }) { c ->
                    CategoryItem(
                        c, selected == c.id,
                        if (c.id == startCat) Modifier.focusRequester(first) else Modifier,
                        onFocus = { pending = c.id },
                    ) { pending = c.id; selected = c.id }
                }
            }
        }
        // Grid
        Column(Modifier.weight(1f).fillMaxHeight()) {
            Row(
                Modifier.fillMaxWidth().padding(start = 28.dp, end = 36.dp, top = 22.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box {
                    PillButton(if (query.isBlank()) "\uD83D\uDD0D  ${tr("بحث", "Search")}" else "\uD83D\uDD0D  $query", primary = query.isNotBlank()) { typing = true }
                    if (typing) androidx.compose.ui.window.Popup(
                        alignment = Alignment.TopStart,
                        offset = androidx.compose.ui.unit.IntOffset(0, with(androidx.compose.ui.platform.LocalDensity.current) { 58.dp.roundToPx() }),
                        onDismissRequest = { typing = false },
                        properties = androidx.compose.ui.window.PopupProperties(focusable = true),
                    ) {
                        KeyboardPanel(query, { query = it }, onDone = { typing = false })
                    }
                }
                DropDown(tr("الترتيب", "Sort"), Sort.entries, sort, { it.label }) {
                    sort = it
                    prefs.setSort(kind, it.ordinal)
                }
                DropDown(tr("التقييم", "Rating"), RATINGS, minRating, { if (it == 0) tr("الكل", "All") else "$it+ ★" }) { minRating = it }
                DropDown(tr("السنة", "Year"), years.indices.toList(), year, { i ->
                    when (years[i]) {
                        "" -> tr("الكل", "All")
                        "older" -> tr("أقدم من 2010", "Before 2010")
                        else -> years[i]
                    }
                }) { year = it }
                Box(Modifier.weight(1f))
                Text("${shown.size} ${tr("عنوان", "titles")}", color = C.muted, fontSize = 16.sp)
            }
            if (shown.isEmpty()) {
                EmptyState(tr("لا يوجد شيء هنا", "Nothing here"))
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(150.dp),
                    state = grid,
                    contentPadding = PaddingValues(start = 28.dp, end = 36.dp, top = 14.dp, bottom = 60.dp),
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                    verticalArrangement = Arrangement.spacedBy(22.dp),
                ) {
                    items(shown, key = { it.key }) { m ->
                        PosterCard(
                            m, progress = prefs.progress(m),
                            onLongClick = {
                                val on = prefs.toggleFav(m)
                                historyTick++
                                toast(act, if (on) tr("أُضيف لقائمتي", "Added to My List") else tr("أُزيل من قائمتي", "Removed from My List"))
                            },
                        ) { Nav.open(act, m) }
                    }
                }
            }
        }
    }
}

@Composable
fun CategoryItem(
    c: Category,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onFocus: () -> Unit = {},
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = modifier.fillMaxWidth().padding(vertical = 2.dp).onFocusChanged { if (it.isFocused) onFocus() },
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(10.dp)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (selected) C.cardHi else Color.Transparent,
            contentColor = if (selected) Color.White else C.muted,
            focusedContainerColor = Color.White,
            focusedContentColor = Color.Black,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.02f),
    ) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(c.name, fontSize = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text("${c.count}", fontSize = 14.sp)
        }
    }
}
