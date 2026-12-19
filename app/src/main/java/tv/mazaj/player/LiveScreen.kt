package tv.mazaj.player

import android.app.Activity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.ui.PlayerView
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private fun hm(ms: Long) = SimpleDateFormat("h:mm a", Locale(if (Lang.ar) "ar" else "en")).format(Date(ms))

/** Live TV: categories | channels with what is on | preview and the next programmes. */
@Composable
fun LiveScreen(act: Activity, prefs: Prefs) {
    val cats by Repo.catalogs.collectAsState()
    var favTick by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) favTick++ }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    val categories = remember(cats, favTick) {
        val favCats = prefs.favCats()
        val all = Repo.categories(Kind.LIVE)
        virtualCategories(Kind.LIVE, prefs) +
            all.filter { it.id in favCats }.map { it.copy(name = "\u2605 ${it.name}") } +
            all.filter { it.id !in favCats }
    }
    var selected by remember {
        mutableStateOf(if (prefs.favorites().any { it.kind == Kind.LIVE }) CAT_FAV else CAT_ALL)
    }
    var pending by remember { mutableStateOf(selected) }
    val channels = remember(cats, selected, favTick) { categoryItems(Kind.LIVE, selected, prefs).sortedBy { it.num.takeIf { n -> n > 0 } ?: Int.MAX_VALUE } }
    var focused by remember { mutableStateOf<Media?>(null) }
    var previewing by remember { mutableStateOf<Media?>(null) }
    var previewPlayer by remember { mutableStateOf<androidx.media3.exoplayer.ExoPlayer?>(null) }
    val now = remember { mutableStateMapOf<String, Epg?>() }
    var schedule by remember { mutableStateOf<List<Epg>>(emptyList()) }
    var scheduleKey by remember { mutableStateOf<String?>(null) }
    val firstCat = remember { FocusRequester() }
    val listState = rememberLazyListState()

    LaunchedEffect(pending) {
        delay(250)
        if (selected != pending) {
            selected = pending
            listState.scrollToItem(0)
        }
    }
    LaunchedEffect(Unit) { delay(250); runCatching { firstCat.requestFocus() } }

    // What is on now for the focused (or previewed) channel, with XMLTV fallback.
    val infoChannel = focused ?: previewing
    LaunchedEffect(infoChannel?.key) {
        val m = infoChannel ?: return@LaunchedEffect
        delay(350)
        var list = runCatching { withContext(Dispatchers.IO) { Repo.api.epg(m.id, false) } }.getOrDefault(emptyList())
        if (list.isEmpty()) {
            runCatching { Xmltv.load(act) }
            list = Xmltv.forChannel(m)
        }
        val t = System.currentTimeMillis()
        now[m.key] = list.firstOrNull { t in it.start until it.end }
        schedule = list
        scheduleKey = m.key
    }

    Row(Modifier.fillMaxSize()) {
        // Categories
        Column(Modifier.width(270.dp).fillMaxHeight().background(C.panel)) {
            Text(
                tr("البث المباشر", "Live TV"),
                color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Black,
                modifier = Modifier.padding(start = 22.dp, top = 28.dp, bottom = 12.dp),
            )
            LazyColumn(contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)) {
                items(categories, key = { it.id }) { c ->
                    CategoryItem(
                        c, selected == c.id,
                        if (c.id == selected) Modifier.focusRequester(firstCat) else Modifier,
                        onFocus = { pending = c.id },
                        onLongClick = if (c.id.startsWith("__")) null else ({
                            val on = prefs.toggleFavCat(c.id)
                            toast(act, if (on) tr("ثُبّتت المجموعة في الأعلى", "Group pinned to the top") else tr("أُلغي تثبيت المجموعة", "Group unpinned"))
                            favTick++
                        }),
                    ) { pending = c.id; selected = c.id }
                }
            }
        }
        // Channels
        Column(Modifier.width(470.dp).fillMaxHeight().background(Color(0xFF111117))) {
            Text(
                "${channels.size} ${tr("قناة", "channels")}", color = C.muted, fontSize = 15.sp,
                modifier = Modifier.padding(start = 20.dp, top = 34.dp, bottom = 10.dp),
            )
            if (channels.isEmpty()) {
                EmptyState(
                    if (selected == CAT_FAV) tr("اضغط مطولاً على أي قناة لإضافتها للمفضلة", "Long-press any channel to add it to Favorites")
                    else tr("لا توجد قنوات", "No channels"),
                )
            }
            LazyColumn(state = listState, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                itemsIndexed(channels, key = { _, m -> m.key }) { i, m ->
                    ChannelItem(
                        i + 1, m, now[m.key], previewing?.key == m.key,
                        onFocus = { focused = m },
                        onLongClick = {
                            val on = prefs.toggleFav(m)
                            favTick++
                            toast(act, if (on) tr("أُضيفت للمفضلة", "Added to Favorites") else tr("أُزيلت من المفضلة", "Removed from Favorites"))
                        },
                    ) {
                        // Full screen: stop the preview stream synchronously first, so the player gets the single connection immediately.
                        if (previewing?.key == m.key) {
                            previewPlayer?.stop()
                            previewing = null
                            Nav.open(act, m, channels)
                        } else previewing = m
                    }
                }
            }
        }
        // Preview / schedule
        Column(Modifier.weight(1f).fillMaxHeight().padding(horizontal = 26.dp, vertical = 28.dp)) {
            val m = infoChannel
            run {
                Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(12.dp)).background(Color.Black)) {
                    val p = previewing
                    if (p != null) Preview(act, prefs, p) { previewPlayer = it }
                    else Text(
                        tr("اضغط OK على قناة لمعاينتها، ومرة ثانية لملء الشاشة", "Press OK on a channel to preview, again for full screen"),
                        color = C.muted, fontSize = 15.sp, modifier = Modifier.align(Alignment.Center).padding(20.dp),
                    )
                }
                Gap(h = 14.dp)
            }
            if (m != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    AsyncImage(m.image, null, contentScale = ContentScale.Fit, modifier = Modifier.size(width = 70.dp, height = 44.dp))
                    Gap(w = 12.dp)
                    Text(m.name, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Gap(h = 10.dp)
                val list = if (scheduleKey == m.key) schedule else emptyList()
                val t = System.currentTimeMillis()
                val upcoming = list.filter { it.end > t }.take(5)
                if (upcoming.isEmpty()) Text(tr("لا يوجد دليل برامج لهذه القناة", "No guide data for this channel"), color = C.muted, fontSize = 16.sp)
                LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    upcoming.forEach { e ->
                        item { EpgRow(e, t in e.start until e.end) }
                    }
                }
            }
        }
    }
}

@Composable
private fun EpgRow(e: Epg, current: Boolean) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
            .background(if (current) C.cardHi else Color.Transparent).padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Row {
            Text(hm(e.start), color = if (current) C.red else C.muted, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(90.dp))
            Text(e.title, color = Color.White, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (current) {
            if (e.desc.isNotBlank()) Text(e.desc, color = C.muted, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Box(Modifier.padding(top = 6.dp)) { ProgressLine(e.progress()) }
        }
    }
}

@Composable
private fun ChannelItem(
    num: Int,
    m: Media,
    now: Epg?,
    playing: Boolean,
    onFocus: () -> Unit,
    onLongClick: () -> Unit,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp).onFocusChanged { if (it.isFocused) onFocus() },
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(10.dp)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (playing) C.red.copy(alpha = 0.35f) else Color.Transparent,
            contentColor = Color.White,
            focusedContainerColor = C.cardHi,
            focusedContentColor = Color.White,
        ),
        border = ClickableSurfaceDefaults.border(
            focusedBorder = androidx.tv.material3.Border(androidx.compose.foundation.BorderStroke(2.dp, Color.White), shape = RoundedCornerShape(10.dp)),
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.02f),
    ) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("$num", color = C.muted, fontSize = 14.sp, modifier = Modifier.width(38.dp))
            Box(Modifier.size(width = 58.dp, height = 36.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xFF26262E)), contentAlignment = Alignment.Center) {
                AsyncImage(m.image, null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(3.dp))
            }
            Gap(w = 12.dp)
            Column(Modifier.weight(1f)) {
                Text(m.name, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (now != null) {
                    Text(now.title, color = C.muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Box(Modifier.padding(top = 4.dp).width(160.dp)) { ProgressLine(now.progress()) }
                }
            }
            if (m.archive) Text("⟲", color = C.muted, fontSize = 16.sp)
        }
    }
}

/** Small live player in the side panel, released when the channel changes or the screen closes. */
@Composable
private fun Preview(act: Activity, prefs: Prefs, m: Media, onPlayer: (androidx.media3.exoplayer.ExoPlayer?) -> Unit) {
    val player = remember { PlayerFactory.create(act, prefs, quick = true) }
    LaunchedEffect(m.key) {
        onPlayer(player)
        player.setMediaItem(PlayerFactory.item(Repo.url(m, prefs)))
        player.prepare()
        player.playWhenReady = true
    }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_STOP) player.stop()
            if (e == Lifecycle.Event.ON_START && player.mediaItemCount > 0) { player.seekToDefaultPosition(); player.prepare(); player.playWhenReady = true }
        }
        owner.lifecycle.addObserver(obs)
        onDispose {
            owner.lifecycle.removeObserver(obs)
            onPlayer(null)
            player.release()
        }
    }
    AndroidView(
        factory = { c ->
            PlayerView(c).apply {
                useController = false
                this.player = player
                setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS)
            }
        },
        modifier = Modifier.fillMaxSize(),
    )
}
