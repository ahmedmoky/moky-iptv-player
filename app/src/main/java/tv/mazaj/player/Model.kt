package tv.mazaj.player

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

enum class Kind { LIVE, MOVIE, SERIES, EPISODE }

/** One thing in the catalogue: a channel, a movie, a series or an episode. */
data class Media(
    val kind: Kind,
    val id: String,
    val name: String,
    val image: String? = null,
    val categoryId: String = "",
    val ext: String = "",
    /** Out of 10. */
    val rating: Double = 0.0,
    /** Unix seconds when the provider added it. */
    val added: Long = 0,
    val year: String = "",
    val plot: String = "",
    val genre: String = "",
    val backdrop: String? = null,
    val num: Int = 0,
    val epgId: String = "",
    val archive: Boolean = false,
    val seriesId: String = "",
    val seriesName: String = "",
    val season: Int = 0,
    val episode: Int = 0,
    val durationSec: Int = 0,
) {
    val key: String get() = "${kind.name}_$id"
    val isNew: Boolean get() = added > 0 && System.currentTimeMillis() / 1000 - added < 7 * 86400
    val stars: Double get() = rating / 2

    fun toJson(): JSONObject = JSONObject()
        .put("k", kind.name).put("id", id).put("n", name).put("img", image ?: "")
        .put("cat", categoryId).put("ext", ext).put("r", rating).put("add", added).put("y", year)
        .put("g", genre).put("bd", backdrop ?: "").put("num", num).put("epg", epgId).put("arc", archive)
        .put("sid", seriesId).put("sn", seriesName).put("s", season).put("e", episode).put("dur", durationSec)

    companion object {
        fun fromJson(o: JSONObject) = Media(
            Kind.valueOf(o.getString("k")), o.getString("id"), o.optString("n"),
            o.optString("img").ifEmpty { null }, o.optString("cat"), o.optString("ext"),
            o.optDouble("r", 0.0), o.optLong("add"), o.optString("y"), "", o.optString("g"),
            o.optString("bd").ifEmpty { null }, o.optInt("num"), o.optString("epg"), o.optBoolean("arc"),
            o.optString("sid"), o.optString("sn"), o.optInt("s"), o.optInt("e"), o.optInt("dur"),
        )
    }
}

data class Category(val id: String, val name: String, val count: Int = 0)

data class Season(val number: Int, val name: String, val cover: String?, val episodes: List<Media>)

data class Details(
    val plot: String,
    val cast: List<String>,
    val director: String,
    val genre: String,
    val year: String,
    val duration: String,
    val rating: Double,
    val backdrop: String?,
    val poster: String?,
    val trailer: String?,
    val country: String,
    val ext: String?,
    val seasons: List<Season> = emptyList(),
    val tmdbId: String = "",
    /** Every YouTube trailer or teaser known for the title, best first: the next is tried when one can't be embedded. */
    val trailers: List<String> = emptyList(),
    /** Minimum age from the title's TMDB age rating (see [Certification]); null when it has none. */
    val age: Int? = null,
    /** Content warning keys (see [Warnings]): "violence", "sex", "drugs", "language", "scary". */
    val warnings: List<String> = emptyList(),
    /** Episodes (by key) whose picture is TMDB's own still from that episode: a real frame, never replaced. */
    val stills: Set<String> = emptySet(),
)

data class Epg(val title: String, val desc: String, val start: Long, val end: Long) {
    fun progress(now: Long = System.currentTimeMillis()) =
        if (end > start) ((now - start).toFloat() / (end - start)).coerceIn(0f, 1f) else 0f
}

private const val DEFAULTS_VERSION = 2

/** Everything the app remembers on this TV. */
class Prefs(ctx: Context) {
    private val p = ctx.applicationContext.getSharedPreferences("mazaj", Context.MODE_PRIVATE)
    private fun str(k: String, d: String = "") = p.getString(k, d) ?: d
    private fun put(k: String, v: String) = p.edit().putString(k, v).apply()
    private fun int(k: String, d: Int) = p.getInt(k, d)
    private fun putInt(k: String, v: Int) = p.edit().putInt(k, v).apply()

    init {
        // New defaults also replace what an existing install had chosen, once per step. Add a step to do it again.
        val v = p.getInt("defaultsv", 0)
        if (v < DEFAULTS_VERSION) {
            val e = p.edit()
            if (v < 1) e.putString("lang", "en").putBoolean("skipintro", false)
                .putBoolean("trailer", true).putInt("trailerdelay", 7).putBoolean("trailersound", true)
                .putBoolean("extplayer", false).putBoolean("autonext", true).putBoolean("dolby", true)
                .putInt("refresh", 6)
            // 3.9.3: a 600 s buffer.
            if (v < 2) e.putInt("buffer", 600)
            e.putInt("defaultsv", DEFAULTS_VERSION).apply()
        }
    }

    /** The host in use now (the first that answered). */
    var server: String get() = str("server"); set(v) = put("server", v)
    /** Every host of the subscription, in the order they are tried; the app switches to the next when one fails. */
    var hosts: List<String>
        get() = str("hosts").split('\n').map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { listOfNotNull(server.ifEmpty { null }) }
        set(v) = put("hosts", v.map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString("\n"))
    var user: String get() = str("user"); set(v) = put("user", v)
    var pass: String get() = str("pass"); set(v) = put("pass", v)
    var expires: String get() = str("expires"); set(v) = put("expires", v)
    var maxConnections: String get() = str("maxcon"); set(v) = put("maxcon", v)
    val loggedIn get() = server.isNotEmpty() && user.isNotEmpty() && pass.isNotEmpty()

    /** "ar" or "en". */
    var lang: String get() = str("lang", "en"); set(v) = put("lang", v)
    var bufferSec: Int get() = int("buffer", 600); set(v) = putInt("buffer", v)
    var liveHls: Boolean get() = p.getBoolean("hls", false); set(v) = p.edit().putBoolean("hls", v).apply()
    /** 0 fit, 1 stretch, 2 zoom. */
    var aspect: Int get() = int("aspect", 0); set(v) = putInt("aspect", v)
    /** 0 small, 1 medium, 2 large. */
    var subSize: Int get() = int("subsize", 1); set(v) = putInt("subsize", v)
    /** 0 = every launch, 6 or 24 hours, -1 = only by hand. */
    var refreshHours: Int get() = int("refresh", 6); set(v) = putInt("refresh", v)
    /** Seconds the Skip intro button jumps. */
    var introSec: Int get() = int("intro", 85); set(v) = putInt("intro", v)
    /** Offer "Skip intro" when a film or episode starts from the beginning (never when resuming). */
    var skipIntro: Boolean get() = p.getBoolean("skipintro", false); set(v) = p.edit().putBoolean("skipintro", v).apply()
    /** Pick the Dolby (Atmos, Digital+, Digital) audio track first when a film offers several. */
    var preferDolby: Boolean get() = p.getBoolean("dolby", true); set(v) = p.edit().putBoolean("dolby", v).apply()
    /** The title's trailer plays behind the details page after a moment. */
    var autoTrailer: Boolean get() = p.getBoolean("trailer", true); set(v) = p.edit().putBoolean("trailer", v).apply()
    /** Seconds the details page waits before its trailer starts. */
    var trailerDelay: Int get() = p.getInt("trailerdelay", 7); set(v) = p.edit().putInt("trailerdelay", v).apply()
    var trailerSound: Boolean get() = p.getBoolean("trailersound", true); set(v) = p.edit().putBoolean("trailersound", v).apply()
    /** Live TV category ids the person pinned to the top. */
    fun favCats(): Set<String> = p.getStringSet("favcats", emptySet()) ?: emptySet()
    fun toggleFavCat(id: String): Boolean {
        val s = favCats().toMutableSet()
        val on = if (id in s) { s.remove(id); false } else { s.add(id); true }
        p.edit().putStringSet("favcats", s).apply()
        return on
    }
    /** Parental control: the oldest rating allowed without the PIN (18 = no limit) and the 4-digit PIN ("" = none). */
    var ageLimit: Int get() = int("agelimit", 18); set(v) = putInt("agelimit", v)
    var pin: String get() = str("pin"); set(v) = put("pin", v)
    /** Blocking is an option: off by default, and it only works once a PIN is set. */
    var blockOn: Boolean get() = p.getBoolean("blockon", false); set(v) = p.edit().putBoolean("blockon", v).apply()
    val locked get() = blockOn && pin.isNotEmpty() && ageLimit < 18
    /** Play films and episodes in an outside player (VLC first) instead of the app's own. */
    var externalPlayer: Boolean get() = p.getBoolean("extplayer", false); set(v) = p.edit().putBoolean("extplayer", v).apply()
    var autoNext: Boolean get() = p.getBoolean("autonext", true); set(v) = p.edit().putBoolean("autonext", v).apply()
    fun sort(kind: Kind) = int("sort_${kind.name}", 0)
    fun setSort(kind: Kind, v: Int) = putInt("sort_${kind.name}", v)

    private fun list(k: String): MutableList<Media> = try {
        val a = JSONArray(p.getString(k, "[]"))
        MutableList(a.length()) { Media.fromJson(a.getJSONObject(it)) }
    } catch (e: Exception) {
        mutableListOf()
    }

    private fun saveList(k: String, l: List<Media>) {
        val a = JSONArray()
        l.forEach { a.put(it.toJson()) }
        put(k, a.toString())
        synchronized(cacheLock) { listCache[k] = l.toList() }
    }

    private fun cachedList(k: String): List<Media> = synchronized(cacheLock) {
        listCache[k] ?: list(k).also { listCache[k] = it }
    }

    fun favorites(): List<Media> = cachedList("favs")
    fun isFav(m: Media): Boolean = favorites().any { it.key == m.key }

    /** Returns true when the item is now a favourite. */
    fun toggleFav(m: Media): Boolean {
        val l = favorites().toMutableList()
        val had = l.removeAll { it.key == m.key }
        if (!had) l.add(0, m)
        saveList("favs", l)
        return !had
    }

    fun position(m: Media) = p.getLong("pos_${m.key}", 0L)
    fun progress(m: Media): Float {
        val d = p.getLong("dur_${m.key}", 0L)
        return if (d > 0) (position(m).toFloat() / d).coerceIn(0f, 1f) else 0f
    }

    fun watched(m: Media) = p.getBoolean("seen_${m.key}", false)

    fun savePosition(m: Media, pos: Long, dur: Long) {
        val l = continueList().toMutableList()
        l.removeAll { it.key == m.key || (m.seriesId.isNotEmpty() && it.seriesId == m.seriesId) }
        val done = dur > 0 && pos > dur * 0.95
        if (!done && pos > 30_000) l.add(0, m)
        p.edit().putLong("pos_${m.key}", if (done) 0 else pos).putLong("dur_${m.key}", dur).apply { if (done) putBoolean("seen_${m.key}", true) }.apply()
        saveList("continue", l.take(30))
    }

    fun continueList(): List<Media> = cachedList("continue")

    fun recentLive(): List<Media> = cachedList("recent_live")
    fun addRecentLive(m: Media) {
        val l = recentLive().toMutableList()
        l.removeAll { it.key == m.key }
        l.add(0, m)
        saveList("recent_live", l.take(20))
    }

    fun clearHistory() {
        val e = p.edit().putString("continue", "[]").putString("recent_live", "[]")
        p.all.keys.forEach { k ->
            if (k.startsWith("pos_") || k.startsWith("dur_") || k.startsWith("seen_")) e.remove(k)
        }
        e.apply()
        synchronized(cacheLock) {
            listCache.remove("continue")
            listCache.remove("recent_live")
        }
    }

    fun logout() {
        val keep = lang
        p.edit().clear().putInt("defaultsv", DEFAULTS_VERSION).putString("lang", keep).apply()
        synchronized(cacheLock) { listCache.clear() }
    }

    companion object {
        private val cacheLock = Any()
        private val listCache = HashMap<String, List<Media>>()
    }
}
