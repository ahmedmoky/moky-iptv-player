package tv.mazaj.player

import android.content.Context
import android.util.Xml
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale

/** The provider's XMLTV programme guide: one small file (about 1.5 MB) kept on disk, parsed once into memory. */
object Xmltv {
    @Volatile var data: Map<String, List<Epg>> = emptyMap()
        private set
    private var loadedAt = 0L
    private val lock = Mutex()
    private const val MAX_AGE_MS = 6 * 3600 * 1000L

    private fun file(ctx: Context) = File(ctx.cacheDir, "xmltv.xml")

    /** Programmes per XMLTV channel id (the channel's epg id); downloads again when the copy is older than 6 hours. */
    suspend fun load(ctx: Context): Map<String, List<Epg>> = withContext(Dispatchers.IO) { lock.withLock {
        val now = System.currentTimeMillis()
        if (data.isNotEmpty() && now - loadedAt < MAX_AGE_MS) return@withLock data
        val f = file(ctx)
        if (!f.exists() || now - f.lastModified() > MAX_AGE_MS) {
            runCatching { Repo.api.downloadXmltv(f) }.onFailure { android.util.Log.w("Moky", "xmltv: $it") }
        }
        if (f.exists()) {
            val t0 = System.currentTimeMillis()
            runCatching { parse(f) }.onSuccess {
                data = it
                nameMap = null
                loadedAt = now
                android.util.Log.i("Moky", "xmltv ${it.size} channels in ${System.currentTimeMillis() - t0} ms")
            }.onFailure { android.util.Log.w("Moky", "xmltv parse: $it") }
        }
        data
    }
    }

    fun clear() {
        data = emptyMap()
        nameMap = null
        loadedAt = 0L
    }

    private val quality = Regex("\\b(4K|UHD|FHD|HD|SD|HEVC|\\d{3,4}P)\\b")
    private fun norm(s: String) = s.uppercase().replace(quality, " ").replace(Regex("[^A-Z0-9\\u0600-\\u06FF]"), "")
    @Volatile private var nameMap: Map<String, String>? = null

    /**
     * The guide for one channel: by its own epg id, or else by the same channel name without the quality tag
     * (the provider lists a guide for "BEIN SPORTS 2 4K" but not for the "FHD" copy that carries the same programmes).
     */
    fun forChannel(m: Media): List<Epg> {
        val d = data
        if (d.isEmpty()) return emptyList()
        d[m.epgId]?.let { return it }
        val map = nameMap ?: Repo.items(Kind.LIVE)
            .filter { it.epgId.isNotEmpty() && d.containsKey(it.epgId) }
            .groupBy({ norm(it.name) }, { it.epgId }).mapValues { it.value.first() }
            .also { nameMap = it }
        val key = norm(m.name)
        return if (key.length >= 3) map[key]?.let { d[it] }.orEmpty() else emptyList()
    }

    private fun parse(f: File): Map<String, List<Epg>> {
        val fmtTz = SimpleDateFormat("yyyyMMddHHmmss Z", Locale.US)
        val fmtNoTz = SimpleDateFormat("yyyyMMddHHmmss", Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
        fun parseTime(raw: String?): Long {
            val s = raw?.trim().orEmpty()
            if (s.isEmpty()) return 0L
            return runCatching { fmtTz.parse(s)?.time }.getOrNull()
                ?: runCatching { fmtNoTz.parse(s.take(14))?.time }.getOrNull()
                ?: 0L
        }
        val out = HashMap<String, MutableList<Epg>>()
        val p = Xml.newPullParser()
        f.inputStream().buffered().use { s ->
            p.setInput(s, "UTF-8")
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG && p.name == "programme") {
                    val ch = p.getAttributeValue(null, "channel").orEmpty()
                    val start = parseTime(p.getAttributeValue(null, "start"))
                    val stop = parseTime(p.getAttributeValue(null, "stop"))
                    var title = ""
                    var desc = ""
                    while (true) {
                        ev = p.next()
                        if (ev == XmlPullParser.END_TAG && p.name == "programme") break
                        if (ev == XmlPullParser.END_DOCUMENT) break
                        if (ev == XmlPullParser.START_TAG) when (p.name) {
                            "title" -> title = p.nextText().trim()
                            "desc" -> desc = p.nextText().trim()
                        }
                    }
                    if (stop > start && ch.isNotEmpty()) out.getOrPut(ch) { ArrayList() }.add(Epg(title, desc, start, stop))
                }
                ev = p.next()
            }
        }
        return out.mapValues { (_, l) -> l.sortedBy { it.start }.distinctBy { it.start } }
    }
}
