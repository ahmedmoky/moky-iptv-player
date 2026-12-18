package tv.mazaj.player

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.util.Locale

/** The two languages; every visible text goes through [tr]. */
object Lang {
    @Volatile var ar: Boolean = false
}

fun tr(ar: String, en: String) = if (Lang.ar) ar else en

/** Arabic-insensitive search key: أ/إ/آ → ا, ة → ه, ى → ي, lower case. */
private val keyMemo = java.util.concurrent.ConcurrentHashMap<String, String>()

/** A name folded for loose matching (case, أ/ا, ة/ه, ى/ي). Memoised: sorting and searching 30k titles calls it constantly. */
fun searchKey(s: String): String {
    if (s.length > 100) return foldKey(s)
    return keyMemo.getOrPut(s) { foldKey(s) }
}

private fun foldKey(s: String): String {
    val sb = StringBuilder(s.length)
    for (c in s) sb.append(
        when (c) {
            'أ', 'إ', 'آ' -> 'ا'
            'ة' -> 'ه'
            'ى' -> 'ي'
            else -> c.lowercaseChar()
        },
    )
    return sb.toString()
}

enum class Sort(val ar: String, val en: String) {
    DEFAULT("الافتراضي", "Default"),
    NEWEST("الأحدث إضافة", "Recently added"),
    AZ("الاسم أ - ي", "Name A-Z"),
    ZA("الاسم ي - أ", "Name Z-A"),
    RATING("الأعلى تقييماً", "Top rated"),
    YEAR("سنة الإنتاج", "Release year");

    val label get() = tr(ar, en)
}

data class Catalog(val categories: List<Category>, val items: List<Media>)

/** The account's catalogue, kept in memory and on disk so the app opens instantly. */
object Repo {
    private var client: Xtream? = null
    val api: Xtream get() = client!!
    val catalogs = MutableStateFlow<Map<Kind, Catalog>>(emptyMap())
    var playQueue: List<Media> = emptyList()
    private const val MAX_AGE_MS = 6 * 3600 * 1000L

    fun ensure(ctx: Context): Boolean {
        if (client == null) {
            val p = Prefs(ctx)
            if (!p.loggedIn) return false
            client = Xtream(p.server, p.user, p.pass)
        }
        return true
    }

    fun reset() {
        client = null
        catalogs.value = emptyMap()
    }

    fun items(kind: Kind) = catalogs.value[kind]?.items.orEmpty()
    fun categories(kind: Kind) = catalogs.value[kind]?.categories.orEmpty()

    private fun dir(ctx: Context) = File(ctx.filesDir, "catalog").apply { mkdirs() }
    private fun file(ctx: Context, kind: Kind, what: String) = File(dir(ctx), "${kind.name}_$what.json")

    fun clearCache(ctx: Context) {
        dir(ctx).listFiles()?.forEach { it.delete() }
    }

    private fun compact(ctx: Context, kind: Kind) = File(dir(ctx), "${kind.name}.tsv")

    fun hasCache(ctx: Context) = listOf(Kind.LIVE, Kind.MOVIE, Kind.SERIES).all { compact(ctx, it).exists() && file(ctx, it, "cats").exists() }

    /** True when every list is on disk and fresh. */
    fun cacheFresh(ctx: Context): Boolean {
        val h = Prefs(ctx).refreshHours
        if (h < 0) return true
        val age = h * 3600 * 1000L
        return listOf(Kind.LIVE, Kind.MOVIE, Kind.SERIES).all {
            val f = compact(ctx, it)
            f.exists() && System.currentTimeMillis() - f.lastModified() < age
        }
    }

    private fun esc(s: String) = s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')

    /** Our own one-line-per-title copy: reads in a fraction of the time of the server's JSON. */
    private fun writeCompact(f: File, items: List<Media>) {
        val tmp = File(f.path + ".part")
        tmp.bufferedWriter(Charsets.UTF_8, 256 * 1024).use { w ->
            for (m in items) {
                w.write(
                    listOf(
                        m.id, m.name, m.image ?: "", m.categoryId, m.ext, m.rating.toString(), m.added.toString(), m.year,
                        m.plot, m.genre, m.backdrop ?: "", m.num.toString(), m.epgId, if (m.archive) "1" else "0",
                    ).joinToString("\t") { esc(it) },
                )
                w.write("\n")
            }
        }
        tmp.renameTo(f)
    }

    private fun readCompact(kind: Kind, f: File): List<Media> {
        val out = ArrayList<Media>(8192)
        f.bufferedReader(Charsets.UTF_8, 256 * 1024).useLines { lines ->
            for (l in lines) {
                val p = l.split('\t')
                if (p.size < 14) continue
                out += Media(
                    kind, p[0], p[1], p[2].ifEmpty { null }, p[3], p[4], p[5].toDoubleOrNull() ?: 0.0,
                    p[6].toLongOrNull() ?: 0, p[7], p[8], p[9], p[10].ifEmpty { null }, p[11].toIntOrNull() ?: 0, p[12], p[13] == "1",
                )
            }
        }
        return out
    }

    private fun catalog(items: List<Media>, catsJson: String): Catalog {
        val counts = items.groupingBy { it.categoryId }.eachCount()
        val cats = api.parseCategories(catsJson).map { it.copy(count = counts[it.id] ?: 0) }.filter { it.count > 0 }
        return Catalog(cats, items)
    }

    /** Loads the three lists: from disk when [network] is false and a copy exists, else from the server. */
    suspend fun load(ctx: Context, network: Boolean, onStep: (String) -> Unit = {}) = withContext(Dispatchers.IO) {
        coroutineScope {
            val jobs = listOf(Kind.LIVE, Kind.MOVIE, Kind.SERIES).map { kind ->
                async {
                    val cf = file(ctx, kind, "cats")
                    val tsv = compact(ctx, kind)
                    if (!network && cf.exists() && tsv.exists()) {
                        val t0 = System.currentTimeMillis()
                        val c = catalog(readCompact(kind, tsv), cf.readText())
                        android.util.Log.i("Moky", "disk $kind ${c.items.size} in ${System.currentTimeMillis() - t0} ms")
                        catalogs.update { it + (kind to c) }
                        kind to c
                    } else {
                        val c = api.categoriesJson(kind)
                        val raw = file(ctx, kind, "items")
                        api.downloadStreams(kind, raw)
                        val items = raw.reader(Charsets.UTF_8).use { api.parseStreams(kind, it) }
                        raw.delete()
                        writeCompact(tsv, items)
                        cf.writeText(c)
                        val cat = catalog(items, c)
                        catalogs.update { it + (kind to cat) }
                        onStep(
                            when (kind) {
                                Kind.LIVE -> tr("القنوات", "Channels"); Kind.MOVIE -> tr("الأفلام", "Movies"); else -> tr("المسلسلات", "Series")
                            } + " ✓",
                        )
                        kind to cat
                    }
                }
            }
            catalogs.value = jobs.map { it.await() }.toMap()
            // The 4K scan of every name, here off the main thread, so the catalogue screens only read the result.
            k4Titles(Kind.MOVIE); k4Titles(Kind.SERIES)
        }
    }

    fun url(m: Media, p: Prefs): String = when (m.kind) {
        Kind.LIVE -> api.liveUrl(m.id, p.liveHls)
        Kind.MOVIE -> api.movieUrl(m.id, m.ext)
        Kind.EPISODE -> api.episodeUrl(m.id, m.ext)
        Kind.SERIES -> ""
    }

    fun sorted(list: List<Media>, sort: Sort): List<Media> = when (sort) {
        Sort.DEFAULT -> list
        Sort.NEWEST -> list.sortedByDescending { it.added }
        Sort.AZ -> list.sortedBy { searchKey(it.name) }
        Sort.ZA -> list.sortedByDescending { searchKey(it.name) }
        Sort.RATING -> list.sortedByDescending { it.rating }
        Sort.YEAR -> list.sortedByDescending { it.year }
    }

    fun recent(kind: Kind, n: Int = 40) = items(kind).sortedByDescending { it.added }.take(n)
    fun topRated(kind: Kind, n: Int = 40) = items(kind).filter { it.rating >= 7 }.sortedByDescending { it.rating }.take(n)

    fun search(q: String): Map<Kind, List<Media>> {
        val key = searchKey(q.trim())
        if (key.length < 2) return emptyMap()
        return listOf(Kind.LIVE, Kind.MOVIE, Kind.SERIES).associateWith { k ->
            items(k).filter { searchKey(it.name).contains(key) }.take(60)
        }.filterValues { it.isNotEmpty() }
    }

    /** Downloads from the server for ~8 s and returns megabits per second. */
    suspend fun speedTest(p: Prefs): Double = withContext(Dispatchers.IO) {
        val m = items(Kind.MOVIE).firstOrNull() ?: items(Kind.LIVE).first()
        val req = Request.Builder().url(url(m, p)).header("User-Agent", UA).build()
        val start = System.nanoTime()
        var bytes = 0L
        api.http.newCall(req).execute().use { r ->
            val src = r.body?.byteStream() ?: return@use
            val buf = ByteArray(64 * 1024)
            while (System.nanoTime() - start < 8_000_000_000L) {
                val n = src.read(buf)
                if (n < 0) break
                bytes += n
            }
        }
        val secs = (System.nanoTime() - start) / 1e9
        bytes * 8 / secs / 1e6
    }
}
