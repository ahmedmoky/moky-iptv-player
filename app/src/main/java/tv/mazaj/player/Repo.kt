package tv.mazaj.player

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.IOException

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
    if (keyMemo.size > 60_000) keyMemo.clear()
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
    @Volatile private var client: Xtream? = null
    val api: Xtream get() = client!!
    val catalogs = MutableStateFlow<Map<Kind, Catalog>>(emptyMap())
    @Volatile var playQueue: List<Media> = emptyList()
    private val loadLock = Mutex()

    @Synchronized
    fun ensure(ctx: Context): Boolean {
        if (client == null) {
            val p = Prefs(ctx)
            if (!p.loggedIn) return false
            client = newClient(ctx, p)
        }
        return true
    }

    /** The host in use first, then the others; a switch is remembered so the next launch starts on the host that worked. */
    private fun newClient(ctx: Context, p: Prefs): Xtream {
        val app = ctx.applicationContext
        val hosts = (p.hosts + p.server).filter { it.isNotBlank() }.distinct()
        return Xtream(hosts, p.user, p.pass, { h -> Prefs(app).server = h }, current = p.server)
    }

    /** After the host list changed in Settings: a new client with the new list, the catalogue kept. */
    @Synchronized
    fun updateHosts(ctx: Context) {
        val p = Prefs(ctx)
        if (p.loggedIn) client = newClient(ctx, p)
        PlayerFactory.clearWarmed()
    }

    @Synchronized
    fun reset() {
        client = null
        catalogs.value = emptyMap()
        playQueue = emptyList()
        keyMemo.clear()
        Prefetch.clear()
        Xmltv.clear()
        People.clear()
        Tmdb.clearSession()
        PlayerFactory.clearWarmed()
        Nav.clearAllowed()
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
                w.write(esc(m.id)); w.write('\t'.code)
                w.write(esc(m.name)); w.write('\t'.code)
                w.write(esc(m.image ?: "")); w.write('\t'.code)
                w.write(esc(m.categoryId)); w.write('\t'.code)
                w.write(esc(m.ext)); w.write('\t'.code)
                w.write(m.rating.toString()); w.write('\t'.code)
                w.write(m.added.toString()); w.write('\t'.code)
                w.write(esc(m.year)); w.write('\t'.code)
                w.write(esc(m.plot)); w.write('\t'.code)
                w.write(esc(m.genre)); w.write('\t'.code)
                w.write(esc(m.backdrop ?: "")); w.write('\t'.code)
                w.write(m.num.toString()); w.write('\t'.code)
                w.write(esc(m.epgId)); w.write('\t'.code)
                w.write(if (m.archive) '1'.code else '0'.code)
                w.write('\n'.code)
            }
        }
        if (!tmp.renameTo(f)) { f.delete(); if (!tmp.renameTo(f)) tmp.delete() }
    }

    /** Zero-split TSV reader: avoids allocating tens of thousands of temporary Lists during cold start. */
    private fun readCompact(kind: Kind, f: File): List<Media> {
        val out = ArrayList<Media>(8192)
        val seen = HashSet<String>(8192)
        val fields = arrayOfNulls<String>(14)
        f.bufferedReader(Charsets.UTF_8, 256 * 1024).useLines { lines ->
            for (l in lines) {
                var pos = 0
                var ok = true
                for (i in 0 until 13) {
                    val tab = l.indexOf('\t', pos)
                    if (tab < 0) { ok = false; break }
                    fields[i] = l.substring(pos, tab)
                    pos = tab + 1
                }
                if (!ok) continue
                fields[13] = l.substring(pos)
                val id = fields[0]!!
                if (id.isEmpty() || !seen.add(id)) continue
                out += Media(
                    kind, id, fields[1]!!, fields[2]!!.ifEmpty { null }, fields[3]!!, fields[4]!!,
                    fields[5]!!.toDoubleOrNull() ?: 0.0, fields[6]!!.toLongOrNull() ?: 0,
                    fields[7]!!, fields[8]!!, fields[9]!!, fields[10]!!.ifEmpty { null },
                    fields[11]!!.toIntOrNull() ?: 0, fields[12]!!, fields[13] == "1",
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
        loadLock.withLock {
            if (!network && catalogs.value.size == 3) return@withLock
            val errors = java.util.concurrent.CopyOnWriteArrayList<Throwable>()
            coroutineScope {
                val jobs = listOf(Kind.LIVE, Kind.MOVIE, Kind.SERIES).map { kind ->
                    async {
                        val cf = file(ctx, kind, "cats")
                        val tsv = compact(ctx, kind)
                        val label = when (kind) {
                            Kind.LIVE -> tr("القنوات", "Channels")
                            Kind.MOVIE -> tr("الأفلام", "Movies")
                            else -> tr("المسلسلات", "Series")
                        } + " ✓"
                        try {
                            val cat = if (!network && cf.exists() && tsv.exists()) {
                                val t0 = System.currentTimeMillis()
                                val c = catalog(readCompact(kind, tsv), cf.readText())
                                android.util.Log.i("Moky", "disk $kind ${c.items.size} in ${System.currentTimeMillis() - t0} ms")
                                c
                            } else {
                                val c = api.categoriesJson(kind)
                                val raw = file(ctx, kind, "items")
                                api.downloadStreams(kind, raw)
                                val items = raw.reader(Charsets.UTF_8).use { api.parseStreams(kind, it) }
                                raw.delete()
                                writeCompact(tsv, items)
                                cf.writeText(c)
                                catalog(items, c)
                            }
                            catalogs.update { it + (kind to cat) }
                            if (kind == Kind.MOVIE || kind == Kind.SERIES) k4Titles(kind)
                            onStep(label)
                            kind to cat
                        } catch (e: Throwable) {
                            if (e is kotlinx.coroutines.CancellationException) throw e
                            android.util.Log.w("Moky", "load $kind failed: $e")
                            errors += e
                            catalogs.value[kind]?.let { kind to it }
                        }
                    }
                }
                val loaded = jobs.mapNotNull { it.await() }.toMap()
                if (loaded.isEmpty() && errors.isNotEmpty()) throw errors.first()
                if (loaded.isNotEmpty()) catalogs.update { it + loaded }
            }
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
        val m = items(Kind.MOVIE).firstOrNull() ?: items(Kind.LIVE).firstOrNull()
            ?: throw IOException(tr("لا توجد قنوات أو أفلام للاختبار", "No stream available to test"))
        val req = Request.Builder().url(url(m, p)).header("User-Agent", UA).build()
        val start = System.nanoTime()
        var bytes = 0L
        api.http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            val src = r.body?.byteStream() ?: throw IOException("No body")
            val buf = ByteArray(64 * 1024)
            while (System.nanoTime() - start < 8_000_000_000L) {
                val n = src.read(buf)
                if (n < 0) break
                bytes += n
            }
        }
        val secs = ((System.nanoTime() - start) / 1e9).coerceAtLeast(0.001)
        bytes * 8 / secs / 1e6
    }
}
