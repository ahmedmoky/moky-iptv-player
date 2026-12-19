package tv.mazaj.player

import android.app.Activity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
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
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val HALF_HOUR = 30 * 60_000L
private const val WINDOW = 3 * 60 * 60_000L

private fun floorHalfHour(t: Long) = t - t % HALF_HOUR

private fun guideTime(ms: Long) = SimpleDateFormat("h:mm a", Locale(if (Lang.ar) "ar" else "en")).format(Date(ms))

/**
 * TV Guide: a programme grid (channels down, time across) for the channels the provider has a guide for.
 * It only reads the XMLTV file ([Xmltv]); nothing plays here, so it stays light.
 */
@Composable
fun GuideScreen(act: Activity, prefs: Prefs) {
    val cats by Repo.catalogs.collectAsState()
    var guide by remember { mutableStateOf(Xmltv.data) }
    var loading by remember { mutableStateOf(Xmltv.data.isEmpty()) }
    LaunchedEffect(Unit) {
        guide = Xmltv.load(act)
        loading = false
    }
    val channels = remember(cats, guide) {
        Repo.items(Kind.LIVE).filter { it.epgId.isNotEmpty() && guide.containsKey(it.epgId) }
            .sortedBy { it.num.takeIf { n -> n > 0 } ?: Int.MAX_VALUE }
    }
    var windowStart by remember { mutableLongStateOf(floorHalfHour(System.currentTimeMillis())) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(60_000); now = System.currentTimeMillis() } }
    var selected by remember { mutableStateOf<Pair<Media, Epg>?>(null) }
    val first = remember { FocusRequester() }
    LaunchedEffect(channels.isNotEmpty()) {
        if (channels.isNotEmpty()) { delay(300); runCatching { first.requestFocus() } }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 24.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(tr("دليل البرامج", "TV Guide"), color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Black)
            Gap(w = 16.dp)
            Text("${channels.size} ${tr("قناة", "channels")}", color = C.muted, fontSize = 15.sp)
        }
        Gap(h = 12.dp)
        if (channels.isEmpty()) {
            EmptyState(
                if (loading) tr("جارٍ تحميل الدليل…", "Loading the guide…")
                else tr("لا يوجد دليل برامج من المزوّد", "The provider has no programme guide"),
            )
            return@Column
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val chW = 190.dp
            val tlW = maxWidth - chW
            val perMs = tlW / WINDOW.toFloat()
            Column {
                // Time ruler
                Row {
                    Gap(w = chW)
                    Box(Modifier.width(tlW).height(26.dp)) {
                        for (i in 0 until 6) {
                            Text(
                                guideTime(windowStart + i * HALF_HOUR), color = C.muted, fontSize = 14.sp, maxLines = 1,
                                modifier = Modifier.offset(x = perMs * (i * HALF_HOUR).toFloat()),
                            )
                        }
                    }
                }
                LazyColumn(Modifier.weight(1f)) {
                    items(channels, key = { it.key }) { ch ->
                        val list = guide[ch.epgId].orEmpty()
                        val firstRow = ch === channels.first()
                        Row(Modifier.fillMaxWidth().height(58.dp).padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                            Row(Modifier.width(chW).padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                AsyncImage(ch.image, null, contentScale = ContentScale.Fit, modifier = Modifier.size(width = 52.dp, height = 34.dp))
                                Gap(w = 8.dp)
                                Text(ch.name, color = Color.White, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                            Box(Modifier.width(tlW).fillMaxSize().clip(RoundedCornerShape(6.dp)).background(C.panel)) {
                                val end = windowStart + WINDOW
                                var attached = false
                                val visible = list.filter { it.end > windowStart && it.start < end }
                                visible.forEachIndexed { idx, e ->
                                    val s = maxOf(e.start, windowStart)
                                    val w = perMs * (minOf(e.end, end) - s).toFloat()
                                    val current = now in e.start until e.end
                                    val mod = if (firstRow && (current || idx == 0) && !attached) { attached = true; Modifier.focusRequester(first) } else Modifier
                                    val prev = if (idx == 0) list.lastOrNull { it.end <= windowStart } else null
                                    key(e.start) {
                                        Cell(
                                            e, current, w - 3.dp,
                                            mod.offset(x = perMs * (s - windowStart).toFloat())
                                                .onPreviewKeyEvent { ev ->
                                                    if (ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionLeft && prev != null) {
                                                        windowStart = floorHalfHour(prev.start)
                                                        true
                                                    } else false
                                                },
                                            onFocus = {
                                                selected = ch to e
                                                // Keep the focused programme inside the 3-hour window.
                                                if (e.end > end && e.start > windowStart) windowStart = floorHalfHour(e.start)
                                                else if (e.start < windowStart) windowStart = floorHalfHour(e.start)
                                            },
                                        ) {
                                            if (current) Nav.open(act, ch, channels)
                                            else toast(act, tr("يبدأ ${guideTime(e.start)}", "Starts ${guideTime(e.start)}"))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        // The focused programme
        Column(Modifier.fillMaxWidth().height(110.dp).padding(top = 10.dp)) {
            val s = selected
            if (s != null) {
                val (ch, e) = s
                val now = System.currentTimeMillis()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(e.title, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    Gap(w = 14.dp)
                    Text("${guideTime(e.start)} - ${guideTime(e.end)}  •  ${ch.name}", color = C.red, fontSize = 15.sp, maxLines = 1)
                }
                if (e.desc.isNotBlank()) Text(e.desc, color = C.muted, fontSize = 14.sp, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                if (now in e.start until e.end) Box(Modifier.padding(top = 6.dp).width(260.dp)) { ProgressLine(e.progress()) }
            }
        }
    }
}

@Composable
private fun Cell(e: Epg, current: Boolean, width: androidx.compose.ui.unit.Dp, modifier: Modifier, onFocus: () -> Unit, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = modifier.width(width.coerceAtLeast(4.dp)).fillMaxHeight().onFocusChanged { if (it.isFocused) onFocus() },
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(6.dp)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (current) C.red.copy(alpha = 0.30f) else C.card,
            contentColor = Color.White,
            focusedContainerColor = Color.White,
            focusedContentColor = Color.Black,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
    ) {
        Box(Modifier.fillMaxSize().padding(horizontal = 8.dp), contentAlignment = Alignment.CenterStart) {
            Text(e.title, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}
