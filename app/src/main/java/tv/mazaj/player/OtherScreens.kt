package tv.mazaj.player

import android.app.Activity
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val AR_KEYS = "ابتثجحخدذرزسشصضطظعغفقكلمنهويةىءئ".map { it.toString() } + (1..9).map { "$it" } + "0"
private val EN_KEYS = "abcdefghijklmnopqrstuvwxyz".map { it.toString() } + (1..9).map { "$it" } + "0"

/** Netflix-style search: an on-screen keyboard on one side, results that update as you type. */
@Composable
fun SearchScreen(act: Activity, prefs: Prefs) {
    var q by remember { mutableStateOf("") }
    var arabic by remember { mutableStateOf(Lang.ar) }
    var results by remember { mutableStateOf<Map<Kind, List<Media>>>(emptyMap()) }
    val first = remember { FocusRequester() }
    LaunchedEffect(q) {
        delay(220)
        results = withContext(Dispatchers.Default) { Repo.search(q) }
    }
    LaunchedEffect(Unit) { delay(250); runCatching { first.requestFocus() } }
    val keys = if (arabic) AR_KEYS else EN_KEYS

    Row(Modifier.fillMaxSize()) {
        Column(Modifier.width(470.dp).fillMaxHeight().background(C.panel).padding(horizontal = 22.dp, vertical = 28.dp)) {
            Text(tr("بحث", "Search"), color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Black)
            Gap(h = 14.dp)
            Box(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(C.card)
                    .border(2.dp, Color(0xFF3A3A44), RoundedCornerShape(12.dp)).padding(horizontal = 18.dp, vertical = 14.dp),
            ) {
                Text(
                    if (q.isEmpty()) tr("اسم قناة أو فيلم أو مسلسل", "Channel, movie or series") else "$q▏",
                    color = if (q.isEmpty()) C.muted else Color.White, fontSize = 22.sp, maxLines = 1,
                )
            }
            Gap(h = 16.dp)
            keys.chunked(6).forEachIndexed { r, row ->
                Row(Modifier.padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEachIndexed { c, k ->
                        Key(k, Modifier.width(62.dp).then(if (r == 0 && c == 0) Modifier.focusRequester(first) else Modifier)) { q += k }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Key(tr("مسافة", "Space"), Modifier.width(132.dp)) { q += " " }
                Key("⌫", Modifier.width(62.dp)) { q = q.dropLast(1) }
                Key(tr("مسح", "Clear"), Modifier.width(98.dp)) { q = "" }
                Key(if (arabic) "ABC" else "أبج", Modifier.width(98.dp)) { arabic = !arabic }
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxHeight(), contentPadding = PaddingValues(top = 16.dp, bottom = 60.dp)) {
            if (q.trim().length < 2) item {
                Text(
                    tr("اكتب حرفين أو أكثر… البحث يتجاهل الفرق بين أ/ا و ة/ه", "Type two letters or more…"),
                    color = C.muted, fontSize = 18.sp, modifier = Modifier.padding(start = 48.dp, top = 40.dp),
                )
            } else if (results.isEmpty()) item {
                Text(tr("لا توجد نتائج لـ «$q»", "No results for “$q”"), color = C.muted, fontSize = 18.sp, modifier = Modifier.padding(start = 48.dp, top = 40.dp))
            }
            results[Kind.MOVIE]?.let { l -> item { PosterRow("${tr("الأفلام", "Movies")} (${l.size})", l, prefs) { Nav.open(act, it) } } }
            results[Kind.SERIES]?.let { l -> item { PosterRow("${tr("المسلسلات", "Series")} (${l.size})", l, prefs) { Nav.open(act, it) } } }
            results[Kind.LIVE]?.let { l -> item { ChannelRow(act, "${tr("القنوات", "Channels")} (${l.size})", l) {} } }
        }
    }
}

@Composable
private fun Key(text: String, modifier: Modifier = Modifier, compact: Boolean = false, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = modifier.height(if (compact) 32.dp else 54.dp),
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(8.dp)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = C.card, contentColor = Color.White,
            focusedContainerColor = Color.White, focusedContentColor = Color.Black,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.1f),
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(text, fontSize = if (compact) 13.sp else 20.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
fun FavoritesScreen(act: Activity, prefs: Prefs) {
    var tick by remember { mutableIntStateOf(0) }
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(owner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) tick++ }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    val favs = remember(tick) { prefs.favorites() }
    val cont = remember(tick) { prefs.continueList() }
    if (favs.isEmpty() && cont.isEmpty()) {
        EmptyState(tr("قائمتك فاضية — اضغط مطولاً على أي فيلم أو قناة لإضافتها", "Your list is empty — long-press any title or channel to add it"))
        return
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 60.dp)) {
        item { ScreenTitle(tr("قائمتي", "My List")) }
        item { ChannelRow(act, tr("القنوات", "Channels"), favs.filter { it.kind == Kind.LIVE }) {} }
        item { PosterRow(tr("الأفلام", "Movies"), favs.filter { it.kind == Kind.MOVIE }, prefs) { Nav.open(act, it) } }
        item { PosterRow(tr("المسلسلات", "Series"), favs.filter { it.kind == Kind.SERIES }, prefs) { Nav.open(act, it) } }
        if (cont.isNotEmpty()) item {
            Column(Modifier.padding(top = 18.dp)) {
                SectionTitle(tr("متابعة المشاهدة", "Continue watching"), Modifier.padding(start = 48.dp))
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 48.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    items(cont, key = { it.key }) { m ->
                        WideCard(
                            if (m.kind == Kind.EPISODE) m.seriesName else m.name,
                            if (m.kind == Kind.EPISODE) "S${m.season} E${m.episode}" else "",
                            m.image, progress = prefs.progress(m),
                        ) { Nav.open(act, m) }
                    }
                }
            }
        }
    }
}

private enum class PinAction { SET, CHANGE, NEWPIN, LIMIT, BLOCK }

@Composable
fun SettingsScreen(act: Activity, prefs: Prefs) {
    var tick by remember { mutableIntStateOf(0) }
    var pinAction by remember { mutableStateOf<PinAction?>(null) }
    var speed by remember { mutableStateOf<String?>(null) }
    var testingSpeed by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var cacheMb by remember { mutableStateOf<Long?>(null) }
    var account by remember { mutableStateOf<Account?>(null) }
    val scope = rememberCoroutineScope()
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(250); runCatching { first.requestFocus() }
        account = runCatching { withContext(Dispatchers.IO) { Repo.api.account() } }.getOrNull()
        account?.let { prefs.expires = it.expires; prefs.maxConnections = it.maxConnections }
    }
    LaunchedEffect(tick) {
        cacheMb = withContext(Dispatchers.IO) { PlayerFactory.cacheSize(act) / (1024 * 1024) }
    }
    val buffers = listOf(10, 20, 30, 60, 120, 180, 300, 600)
    @Suppress("UNUSED_VARIABLE") val t = tick

    Box(Modifier.fillMaxSize()) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 48.dp, end = 48.dp, bottom = 60.dp)) {
        item { Box(Modifier.padding(start = 0.dp)) { ScreenTitle(tr("الإعدادات", "Settings")) } }
        item {
            val a = account
            Text(
                "${tr("الحساب", "Account")}: ${prefs.user}   •   ${tr("ينتهي", "Expires")}: ${a?.expires ?: prefs.expires}" +
                    (a?.let { "   •   ${tr("الاتصالات", "Connections")}: ${it.active}/${it.maxConnections}" } ?: ""),
                color = C.muted, fontSize = 16.sp, modifier = Modifier.padding(start = 48.dp, bottom = 16.dp),
            )
        }
        item { Header(tr("العام", "General")) }
        item {
            tick.hashCode() // re-read the values after a change
            SettingRow(tr("اللغة", "Language"), if (Lang.ar) "العربية" else "English", tr("واجهة البرنامج بالعربي أو الإنجليزي", "App interface language"), Modifier.focusRequester(first)) {
                prefs.lang = if (Lang.ar) "en" else "ar"
                act.startActivity(Intent(act, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            }
        }
        item { Header(tr("التشغيل", "Playback")) }
        item {
            tick.hashCode() // re-read the values after a change
            SettingRow(
                tr("التخزين المؤقت (Buffer)", "Buffer"), "${prefs.bufferSec} ${tr("ثانية", "s")}",
                tr("رقم أكبر = تقطيع أقل، وبداية أبطأ شوي", "Higher = fewer stalls, slightly slower start"),
            ) { prefs.bufferSec = buffers[(buffers.indexOf(prefs.bufferSec) + 1) % buffers.size]; tick++ }
        }
        item {
            tick.hashCode() // re-read the values after a change
            SettingRow(
                tr("صيغة البث المباشر", "Live stream format"), if (prefs.liveHls) "HLS (m3u8)" else "MPEG-TS",
                tr("إذا قناة ما اشتغلت أو قطّعت، جرّب الثانية", "If a channel fails or stutters, try the other"),
            ) { prefs.liveHls = !prefs.liveHls; tick++ }
        }
        item {
            tick.hashCode()
            val names = listOf(
                tr("الأبعاد الأصلية", "Original"), tr("تمديد", "Stretch"), tr("ملء مع قص", "Fill & crop"),
                tr("تكبير 115%", "Zoom 115%"), tr("تكبير 130%", "Zoom 130%"), tr("سينما سكوب", "Cinemascope"), "16:9", "4:3",
            )
            SettingRow(tr("أبعاد الصورة الافتراضية", "Default aspect ratio"), names[prefs.aspect.coerceIn(0, 7)], "") { prefs.aspect = (prefs.aspect + 1) % 8; tick++ }
        }
        item {
            tick.hashCode()
            val names = listOf(tr("صغير", "Small"), tr("متوسط", "Medium"), tr("كبير", "Large"))
            SettingRow(tr("حجم الترجمة", "Subtitle size"), names[prefs.subSize.coerceIn(0, 2)], "") { prefs.subSize = (prefs.subSize + 1) % 3; tick++ }
        }
        item {
            tick.hashCode()
            SettingRow(
                tr("تخطي المقدمة", "Skip intro button"),
                if (prefs.skipIntro) tr("مفعّل", "On") else tr("متوقف", "Off"),
                tr("يظهر زر تخطي المقدمة في أول دقائق الفيلم أو الحلقة لما تبدأه من الصفر، مش لما تكمل مشاهدة", "Shows in the first minutes of a film or episode started from the beginning, not when resuming"),
            ) { prefs.skipIntro = !prefs.skipIntro; tick++ }
            SettingRow(
                tr("تفضيل صوت Dolby / Atmos", "Prefer Dolby / Atmos audio"),
                if (prefs.preferDolby) tr("مفعّل", "On") else tr("متوقف", "Off"),
                tr("لو الفيلم فيه أكثر من مسار صوت، يختار Dolby Atmos أو Dolby Digital أولاً. يحتاج تلفزيون أو سماعة تدعمه", "Chooses the Dolby Atmos or Dolby Digital track first when a film has several. Needs a TV or sound bar that supports it"),
            ) { prefs.preferDolby = !prefs.preferDolby; tick++ }
        }
        item {
            tick.hashCode()
            SettingRow(
                tr("المشغل الخارجي", "External player"),
                if (prefs.externalPlayer) tr("مفعّل", "On") else tr("متوقف", "Off"),
                tr("تشغيل الأفلام والحلقات في VLC أو مشغل آخر بدل مشغل التطبيق", "Play films and episodes in VLC or another player instead of the app's"),
            ) { prefs.externalPlayer = !prefs.externalPlayer; tick++ }
        }
        item {
            tick.hashCode() // re-read the values after a change
            SettingRow(
                tr("تشغيل الحلقة التالية تلقائياً", "Autoplay next episode"), if (prefs.autoNext) tr("تشغيل", "On") else tr("إيقاف", "Off"), "",
            ) { prefs.autoNext = !prefs.autoNext; tick++ }
        }
        item { Header(tr("التحكم الأبوي", "Parental control")) }
        item {
            tick.hashCode()
            SettingRow(
                tr("رمز PIN", "PIN code"),
                if (prefs.pin.isEmpty()) tr("غير مضبوط", "Not set") else "••••",
                tr("رمز من 4 أرقام يفتح المحتوى فوق الحد العمري ويحمي هذه الإعدادات", "A 4-digit code that unlocks titles above the age limit and protects these settings"),
            ) {
                pinAction = if (prefs.pin.isEmpty()) PinAction.SET else PinAction.CHANGE
            }
        }
        item {
            tick.hashCode()
            SettingRow(
                tr("حجب المحتوى", "Block content"),
                if (prefs.blockOn) tr("مفعّل", "On") else tr("متوقف", "Off"),
                tr("اختياري: عند التفعيل يُطلب الرمز لفتح ما فوق الحد العمري", "Optional: when on, the PIN is asked to open anything above the age limit"),
            ) {
                if (prefs.pin.isEmpty()) toast(act, tr("اضبط رمز PIN أولاً", "Set a PIN first")) else pinAction = PinAction.BLOCK
            }
        }
        item {
            tick.hashCode()
            SettingRow(
                tr("الحد العمري", "Age limit"),
                ageLimitText(prefs.ageLimit),
                tr("الأعمال الأعلى من هذا العمر أو غير المصنّفة تطلب الرمز قبل فتحها", "Titles above this age, or with no rating, ask for the PIN before opening"),
            ) {
                if (prefs.pin.isEmpty()) toast(act, tr("اضبط رمز PIN أولاً", "Set a PIN first")) else pinAction = PinAction.LIMIT
            }
        }
        item { Header(tr("الشبكة والمحتوى", "Network & content")) }
        item {
            tick.hashCode() // re-read after coming back from the servers screen
            val hs = runCatching { Repo.api.hosts }.getOrDefault(prefs.hosts)
            val cur = runCatching { Repo.api.base }.getOrDefault(prefs.server)
            SettingRow(
                tr("السيرفرات", "Servers"),
                if (hs.size > 1) tr("${hs.size} سيرفرات · المستخدم رقم ${hs.indexOf(cur) + 1}", "${hs.size} servers · using #${hs.indexOf(cur) + 1}") else tr("سيرفر واحد", "One server"),
                tr("أضف عناوين أخرى لاشتراكك؛ لو سيرفر وقع يحوّل البرنامج للي بعده لوحده", "Add your subscription's other addresses; if one server fails the app switches to the next by itself"),
            ) { act.startActivity(Intent(act, ServersActivity::class.java)) }
        }
        item {
            tick.hashCode() // re-read the values after a change
            SettingRow(
                tr("اختبار سرعة الإنترنت", "Internet speed test"), speed ?: tr("اضغط للاختبار", "Press to test"),
                tr("يحمّل من سيرفر الاشتراك نفسه ٨ ثواني. 4K يحتاج 25+، و FHD يحتاج 10+", "Downloads from your IPTV server for 8 s. 4K needs 25+, FHD 10+ Mbps"),
            ) {
                if (testingSpeed) return@SettingRow
                testingSpeed = true
                speed = tr("جاري الاختبار…", "Testing…")
                scope.launch {
                    try {
                        speed = runCatching { Repo.speedTest(prefs) }.fold(
                            { String.format(java.util.Locale.US, "%.1f Mbps", it) },
                            { tr("فشل الاختبار", "Test failed") },
                        )
                    } finally { testingSpeed = false }
                }
            }
        }
        item {
            tick.hashCode()
            val opts = listOf(0, 6, 24, -1)
            SettingRow(
                tr("تحديث المحتوى تلقائياً", "Auto-refresh content"),
                when (prefs.refreshHours) {
                    0 -> tr("مع كل فتح", "Every launch"); 6 -> tr("كل 6 ساعات", "Every 6 hours")
                    24 -> tr("مرة كل يوم", "Once a day"); else -> tr("يدوي فقط", "Manual only")
                },
                tr("يحدّث القنوات والأفلام في الخلفية بدون ما يأخر فتح البرنامج", "Updates channels and titles in the background without slowing the launch"),
            ) { prefs.refreshHours = opts[(opts.indexOf(prefs.refreshHours) + 1) % opts.size]; tick++ }
        }
        item {
            tick.hashCode()
            val opts = listOf(60, 75, 85, 90, 105, 120)
            SettingRow(
                tr("طول تخطي المقدمة", "Skip intro length"),
                "${prefs.introSec} ${tr("ثانية", "s")}",
                tr("زر تخطي المقدمة يظهر أول 4 دقائق من الحلقة، وبيقفز بهذه المدة", "The Skip intro button shows in the first 4 minutes of an episode and jumps this far"),
            ) { prefs.introSec = opts[(opts.indexOf(prefs.introSec).coerceAtLeast(0) + 1) % opts.size]; tick++ }
        }
        item {
            tick.hashCode()
            SettingRow(
                tr("مقدمة الفيلم تلقائياً", "Auto trailer"),
                if (prefs.autoTrailer) tr("مفعّلة", "On") else tr("متوقفة", "Off"),
                tr("تشغّل إعلان الفيلم أو المسلسل خلف صفحة التفاصيل", "Plays the trailer behind the details page"),
            ) { prefs.autoTrailer = !prefs.autoTrailer; tick++ }
        }
        item {
            tick.hashCode()
            val delays = listOf(2, 5, 7, 10, 15, 20, 30)
            SettingRow(
                tr("وقت بدء المقدمة", "Trailer start time"),
                "${prefs.trailerDelay} ${tr("ثانية", "s")}",
                tr("المدة التي تنتظرها صفحة التفاصيل قبل أن يبدأ الإعلان", "How long the details page waits before the trailer starts"),
            ) { prefs.trailerDelay = delays[(delays.indexOf(prefs.trailerDelay).coerceAtLeast(0) + 1) % delays.size]; tick++ }
        }
        item {
            tick.hashCode()
            SettingRow(
                tr("صوت المقدمة", "Trailer sound"),
                if (prefs.trailerSound) tr("بصوت", "With sound") else tr("بدون صوت", "Muted"),
                tr("بدون صوت أنسب لو أحد نايم أو يتكلم", "Muted is easier when someone is talking or asleep"),
            ) { prefs.trailerSound = !prefs.trailerSound; tick++ }
        }
        item {
            tick.hashCode()
            val mbText = cacheMb?.let { "$it MB" } ?: "…"
            SettingRow(
                tr("مسح الملفات المؤقتة", "Clear stored video"), mbText,
                tr("الأفلام تُحمّل على التلفزيون وتُشغّل منه؛ تُمسح تلقائياً الأقدم أولاً عند 8 جيجا (أو ثلث المساحة الفارغة)", "Films download onto the TV and play from it; the oldest go first at 8 GB (or a third of the free space)"),
            ) {
                // The size is read again once the files are really gone.
                Thread { PlayerFactory.clearCache(act); act.runOnUiThread { toast(act, tr("تم المسح", "Cleared")); tick++ } }.start()
            }
        }
        item {
            tick.hashCode() // re-read the values after a change
            SettingRow(tr("تحديث القوائم الآن", "Refresh lists now"), "", tr("يجيب القنوات والأفلام الجديدة من السيرفر", "Fetches new channels and titles from the server")) {
                if (refreshing) return@SettingRow
                refreshing = true
                toast(act, tr("جاري التحديث…", "Refreshing…"))
                scope.launch {
                    try {
                        val ok = runCatching { Repo.load(act, network = true) }.isSuccess
                        toast(act, if (ok) tr("تم التحديث", "Updated") else tr("فشل التحديث", "Refresh failed"))
                    } finally { refreshing = false }
                }
            }
        }
        item {
            tick.hashCode() // re-read the values after a change
            SettingRow(tr("مسح سجل المشاهدة", "Clear watch history"), "", "") {
                prefs.clearHistory(); WatchNext.clear(act); toast(act, tr("تم المسح", "Cleared"))
            }
        }
        item { Header(tr("الحساب", "Account")) }
        item {
            tick.hashCode() // re-read the values after a change
            SettingRow(tr("تسجيل الخروج", "Sign out"), "", "") {
                WatchNext.clear(act)
                prefs.logout(); Repo.clearCache(act); Repo.reset()
                act.startActivity(Intent(act, LoginActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            }
        }
        item {
            Text("Moky IPTV Player ${BuildConfig.VERSION_NAME}", color = Color(0xFF55555F), fontSize = 14.sp, modifier = Modifier.padding(start = 48.dp, top = 24.dp))
        }
    }
    pinAction?.let { a ->
        androidx.compose.runtime.key(a) {
            PinDialog(
                title = when (a) {
                    PinAction.SET -> tr("اختر رمزاً من 4 أرقام", "Choose a 4-digit PIN")
                    PinAction.NEWPIN -> tr("اختر رمزاً جديداً من 4 أرقام", "Choose a new 4-digit PIN")
                    else -> tr("أدخل رمز PIN", "Enter your PIN")
                },
                expected = prefs.pin,
                confirm = a == PinAction.SET || a == PinAction.NEWPIN,
                onDismiss = { pinAction = null },
            ) { pin ->
                when (a) {
                    PinAction.SET, PinAction.NEWPIN -> { prefs.pin = pin; pinAction = null }
                    PinAction.CHANGE -> pinAction = PinAction.NEWPIN
                    PinAction.BLOCK -> {
                        val nowOn = !prefs.blockOn
                        prefs.blockOn = nowOn
                        if (nowOn) WatchNext.clear(act)
                        pinAction = null
                    }
                    PinAction.LIMIT -> {
                        prefs.ageLimit = AGE_LIMITS[(AGE_LIMITS.indexOf(prefs.ageLimit).coerceAtLeast(0) + 1) % AGE_LIMITS.size]
                        pinAction = null
                    }
                }
                tick++
            }
        }
    }
    }
}

@Composable
private fun Header(text: String) {
    Text(text, color = C.red, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 48.dp, top = 18.dp, bottom = 6.dp))
}

@Composable
private fun SettingRow(title: String, value: String, hint: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(0.75f).padding(start = 36.dp, top = 3.dp, bottom = 3.dp),
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(12.dp)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = C.card, contentColor = Color.White,
            focusedContainerColor = Color.White, focusedContentColor = Color.Black,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.02f),
    ) {
        Row(Modifier.padding(horizontal = 20.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                if (hint.isNotBlank()) Text(hint, fontSize = 13.sp, color = Color(0xFF8A8A95))
            }
            if (value.isNotBlank()) Text(value, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        }
    }
}


/** The Search screen's on-screen keyboard as a small panel, for searching inside one section. */
@Composable
fun KeyboardPanel(q: String, onChange: (String) -> Unit, onDone: () -> Unit) {
    var arabic by remember { mutableStateOf(Lang.ar) }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(80); runCatching { first.requestFocus() } }
    val keys = if (arabic) AR_KEYS else EN_KEYS
    Column(
        Modifier.width(246.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xF71C1C24))
            .border(1.dp, Color(0xFF3A3A46), RoundedCornerShape(12.dp)).padding(8.dp),
    ) {
        Box(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(C.card).padding(horizontal = 10.dp, vertical = 6.dp),
        ) {
            Text(if (q.isEmpty()) tr("اكتب الاسم\u2026", "Type a name\u2026") else "$q\u258F", color = if (q.isEmpty()) C.muted else Color.White, fontSize = 14.sp, maxLines = 1)
        }
        Gap(h = 6.dp)
        keys.chunked(6).forEachIndexed { r, row ->
            Row(Modifier.padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                row.forEachIndexed { c, k ->
                    Key(k, Modifier.width(34.dp).then(if (r == 0 && c == 0) Modifier.focusRequester(first) else Modifier), compact = true) { onChange(q + k) }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Key(tr("مسافة", "Space"), Modifier.width(62.dp), compact = true) { onChange("$q ") }
            Key("\u232B", Modifier.width(34.dp), compact = true) { onChange(q.dropLast(1)) }
            Key(tr("مسح", "Clear"), Modifier.width(44.dp), compact = true) { onChange("") }
            Key(if (arabic) "ABC" else "\u0623\u0628\u062C", Modifier.width(36.dp), compact = true) { arabic = !arabic }
            Key(tr("تم", "Done"), Modifier.width(40.dp), compact = true) { onDone() }
        }
    }
}
