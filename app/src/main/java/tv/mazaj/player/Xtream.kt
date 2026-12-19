package tv.mazaj.player

import android.util.Base64
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

const val UA = "VLC/3.0.20 LibVLC/3.0.20"

private fun JSONObject.s(k: String): String = optString(k).let { if (it == "null") "" else it.trim() }
private fun JSONObject.d(k: String): Double = s(k).toDoubleOrNull() ?: 0.0
private val YEAR = Regex("\\b(19[3-9]\\d|20[0-4]\\d)\\b")

data class Account(val user: String, val expires: String, val maxConnections: String, val active: String, val status: String)

/** Client for the Xtream Codes player API (player_api.php). */
class Xtream(
    servers: List<String>,
    private val user: String,
    private val pass: String,
    private val onSwitch: (String) -> Unit = {},
    current: String = "",
) {
    constructor(server: String, user: String, pass: String) : this(listOf(server), user, pass)

    /** Every host of the subscription; [base] is the one in use, the others are tried when it fails. */
    val hosts: List<String> = servers.mapNotNull { runCatching { normalize(it) }.getOrNull() }.distinct()
        .ifEmpty { listOf(normalize(servers.firstOrNull().orEmpty())) }
    @Volatile var base: String = runCatching { normalize(current) }.getOrNull()?.takeIf { it in hosts } ?: hosts.first(); private set

    /** Runs [block] on the host in use; on a network or server error, on the other hosts in turn (the first that works stays). */
    private fun <T> failover(block: (String) -> T): T {
        val start = base
        try {
            return block(start)
        } catch (e: IOException) {
            if (hosts.size < 2) throw e
            var last: IOException = e
            for (h in hosts) {
                if (h == start) continue
                try {
                    val r = block(h)
                    switchTo(h)
                    return r
                } catch (x: IOException) { last = x }
            }
            throw last
        }
    }

    fun switchTo(h: String) {
        if (h == base || h !in hosts) return
        android.util.Log.i("Moky", "host switched to #${hosts.indexOf(h) + 1} of ${hosts.size}")
        base = h
        onSwitch(h)
    }

    private val probeHttp: OkHttpClient by lazy {
        Http.client.newBuilder().connectTimeout(6, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).callTimeout(10, TimeUnit.SECONDS).build()
    }

    /** Milliseconds for [host] to answer a sign-in check with this account, or -1 when it does not work. */
    fun probe(host: String): Long = runCatching {
        val h = normalize(host)
        val url = "$h/player_api.php".toHttpUrl().newBuilder()
            .addQueryParameter("username", user).addQueryParameter("password", pass).build()
        val t = System.currentTimeMillis()
        probeHttp.newCall(Request.Builder().url(url).header("User-Agent", UA).build()).execute().use { r ->
            if (!r.isSuccessful) return@runCatching -1L
            val o = JSONObject(r.body?.string().orEmpty())
            if (o.optJSONObject("user_info")?.s("auth") != "1") return@runCatching -1L
        }
        System.currentTimeMillis() - t
    }.getOrDefault(-1L)

    /** Checks the host in use and, if it does not answer, moves to the first other host that does. Null if none works. */
    fun pickWorking(): String? {
        if (probe(base) >= 0) return base
        for (h in hosts) if (h != base && probe(h) >= 0) { switchTo(h); return h }
        return null
    }

    val http: OkHttpClient = Http.client.newBuilder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    fun raw(vararg q: Pair<String, String>): String = failover { host ->
        val b = "$host/player_api.php".toHttpUrl().newBuilder()
            .addQueryParameter("username", user)
            .addQueryParameter("password", pass)
        q.forEach { b.addQueryParameter(it.first, it.second) }
        val req = Request.Builder().url(b.build()).header("User-Agent", UA).build()
        http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            r.body?.string() ?: ""
        }
    }

    private fun arr(s: String) = try { JSONArray(s) } catch (e: Exception) { JSONArray() }

    fun account(): Account {
        val o = try { JSONObject(raw()) } catch (e: org.json.JSONException) {
            throw IOException(tr("هذا العنوان ليس سيرفر Xtream", "This address is not an Xtream server"))
        }
        val ui = o.optJSONObject("user_info")
            ?: throw IOException(tr("هذا العنوان ليس سيرفر Xtream", "This address is not an Xtream server"))
        if (ui.s("auth") != "1") throw IOException(tr("اسم المستخدم أو كلمة السر غير صحيحة", "Wrong username or password"))
        val exp = ui.s("exp_date").toLongOrNull()
        val expText = if (exp == null || exp <= 0L) tr("غير محدد", "Unlimited")
        else SimpleDateFormat("yyyy/MM/dd", Locale.US).format(Date(exp * 1000))
        return Account(ui.s("username"), expText, ui.s("max_connections"), ui.s("active_cons"), ui.s("status"))
    }

    fun categoriesJson(kind: Kind) = raw(
        "action" to when (kind) {
            Kind.LIVE -> "get_live_categories"; Kind.MOVIE -> "get_vod_categories"; else -> "get_series_categories"
        },
    )

    /** Streams the (often 10–20 MB) list straight into [file], never holding it in memory. */
    fun downloadStreams(kind: Kind, file: java.io.File) {
        val action = when (kind) {
            Kind.LIVE -> "get_live_streams"; Kind.MOVIE -> "get_vod_streams"; else -> "get_series"
        }
        failover { host -> downloadStreamsFrom(host, action, file) }
    }

    private fun downloadStreamsFrom(host: String, action: String, file: java.io.File) {
        val url = "$host/player_api.php".toHttpUrl().newBuilder()
            .addQueryParameter("username", user).addQueryParameter("password", pass)
            .addQueryParameter("action", action).build()
        http.newCall(Request.Builder().url(url).header("User-Agent", UA).build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            val tmp = java.io.File(file.path + ".part")
            r.body!!.byteStream().use { input -> tmp.outputStream().use { input.copyTo(it, 256 * 1024) } }
            if (!tmp.renameTo(file)) { file.delete(); if (!tmp.renameTo(file)) tmp.delete() }
        }
    }

    fun parseCategories(json: String): List<Category> {
        val a = arr(json)
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
            .map { Category(it.s("category_id"), it.s("category_name")) }
            .filter { it.id.isNotEmpty() }
            .distinctBy { it.id }
    }

    private val wanted = setOf(
        "name", "stream_id", "series_id", "stream_icon", "cover", "category_id", "added", "last_modified", "num",
        "epg_channel_id", "tv_archive", "container_extension", "rating", "rating_5based", "year", "genre",
        "releaseDate", "release_date", "plot",
    )

    /** Streaming parse: fast and light on a TV with little memory. */
    fun parseStreams(kind: Kind, reader: java.io.Reader): List<Media> {
        val out = ArrayList<Media>(8192)
        val seen = HashSet<String>(8192)
        android.util.JsonReader(reader.buffered(256 * 1024)).use { jr ->
            jr.isLenient = true
            if (jr.peek() != android.util.JsonToken.BEGIN_ARRAY) return out
            jr.beginArray()
            val o = HashMap<String, String>(32)
            while (jr.hasNext()) {
                if (jr.peek() != android.util.JsonToken.BEGIN_OBJECT) { jr.skipValue(); continue }
                o.clear()
                var backdrop: String? = null
                jr.beginObject()
                while (jr.hasNext()) {
                    val k = jr.nextName()
                    when (jr.peek()) {
                        android.util.JsonToken.STRING, android.util.JsonToken.NUMBER ->
                            if (k in wanted) o[k] = jr.nextString().trim() else jr.skipValue()
                        android.util.JsonToken.BOOLEAN ->
                            if (k in wanted) o[k] = jr.nextBoolean().toString() else jr.skipValue()
                        android.util.JsonToken.BEGIN_ARRAY -> if (k == "backdrop_path") {
                            jr.beginArray()
                            while (jr.hasNext()) {
                                if (backdrop == null && jr.peek() == android.util.JsonToken.STRING) backdrop = jr.nextString() else jr.skipValue()
                            }
                            jr.endArray()
                        } else jr.skipValue()
                        else -> jr.skipValue()
                    }
                }
                jr.endObject()
                val m = build(kind, o, backdrop?.takeIf { it.isNotBlank() })
                if (m.id.isNotEmpty() && seen.add(m.id)) out += m
            }
        }
        return out
    }

    private fun build(kind: Kind, o: Map<String, String>, backdrop: String?): Media {
        fun g(k: String) = o[k].orEmpty().let { if (it == "null") "" else it }
        val name = g("name")
        val rating = (g("rating").toDoubleOrNull() ?: 0.0).takeIf { it > 0 }
            ?: ((g("rating_5based").toDoubleOrNull() ?: 0.0) * 2)
        return when (kind) {
            Kind.LIVE -> Media(
                Kind.LIVE, g("stream_id"), name, g("stream_icon").ifBlank { null }, g("category_id"),
                added = g("added").toLongOrNull() ?: 0, num = g("num").toIntOrNull() ?: 0,
                epgId = g("epg_channel_id"), archive = g("tv_archive") == "1",
            )
            Kind.MOVIE -> Media(
                Kind.MOVIE, g("stream_id"), name, g("stream_icon").ifBlank { null }, g("category_id"),
                ext = g("container_extension").ifBlank { "mp4" }, rating = rating.coerceAtMost(10.0),
                added = g("added").toLongOrNull() ?: 0,
                year = g("year").ifBlank { YEAR.find(name)?.value ?: "" }, genre = g("genre"),
            )
            else -> Media(
                Kind.SERIES, g("series_id"), name, g("cover").ifBlank { null }, g("category_id"),
                rating = rating.coerceAtMost(10.0), added = g("last_modified").toLongOrNull() ?: 0,
                year = g("releaseDate").ifBlank { g("release_date") }.take(4).ifBlank { YEAR.find(name)?.value ?: "" },
                plot = g("plot").take(500), genre = g("genre"), backdrop = backdrop,
            )
        }
    }

    private fun list(s: String) = s.split(',').map { it.trim() }.filter { it.isNotEmpty() }

    fun movieDetails(m: Media): Details {
        val o = JSONObject(raw("action" to "get_vod_info", "vod_id" to m.id))
        val info = o.optJSONObject("info") ?: JSONObject()
        val bd = info.optJSONArray("backdrop_path")?.optString(0)?.takeIf { it.isNotBlank() && it != "null" }
        val secs = info.s("duration_secs").toIntOrNull() ?: 0
        return Details(
            plot = info.s("plot").ifBlank { info.s("description") },
            cast = list(info.s("cast").ifBlank { info.s("actors") }),
            director = info.s("director"),
            genre = info.s("genre"),
            year = info.s("releasedate").ifBlank { info.s("release_date") }.take(4).ifBlank { m.year },
            duration = if (secs > 0) fmtDuration(secs) else hmsToText(info.s("duration")),
            rating = info.d("rating").takeIf { it > 0 } ?: m.rating,
            backdrop = bd ?: info.s("cover_big").ifBlank { null },
            poster = info.s("movie_image").ifBlank { null } ?: m.image,
            trailer = info.s("youtube_trailer").ifBlank { null },
            country = info.s("country"),
            ext = o.optJSONObject("movie_data")?.s("container_extension")?.ifBlank { null },
            tmdbId = info.s("tmdb_id").ifBlank { info.s("tmdb") },
        )
    }

    fun seriesDetails(series: Media): Details {
        val o = JSONObject(raw("action" to "get_series_info", "series_id" to series.id))
        val info = o.optJSONObject("info") ?: JSONObject()
        val covers = HashMap<Int, String>()
        val names = HashMap<Int, String>()
        o.optJSONArray("seasons")?.let { a ->
            for (i in 0 until a.length()) a.optJSONObject(i)?.let { s ->
                val n = s.s("season_number").toIntOrNull() ?: return@let
                s.s("cover_big").ifBlank { s.s("cover") }.takeIf { it.isNotBlank() }?.let { covers[n] = it }
                s.s("name").takeIf { it.isNotBlank() }?.let { names[n] = it }
            }
        }
        val seasons = ArrayList<Season>()
        fun parse(a: JSONArray, fallback: Int) {
            val eps = (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { e ->
                val ei = e.optJSONObject("info")
                val sn = e.s("season").toIntOrNull() ?: fallback
                Media(
                    Kind.EPISODE, e.s("id"), e.s("title"),
                    ei?.s("movie_image")?.ifBlank { null } ?: series.backdrop ?: series.image,
                    ext = e.s("container_extension").ifBlank { "mp4" }, rating = ei?.d("rating") ?: 0.0,
                    plot = ei?.s("plot") ?: "", seriesId = series.id, seriesName = series.name,
                    season = sn, episode = e.s("episode_num").toIntOrNull() ?: 0,
                    durationSec = ei?.s("duration_secs")?.toIntOrNull() ?: 0,
                    added = e.s("added").toLongOrNull() ?: 0L,
                )
            }
            if (eps.isNotEmpty()) {
                val n = eps.first().season
                seasons += Season(n, names[n] ?: "", covers[n], eps.sortedBy { it.episode })
            }
        }
        when (val eps = o.opt("episodes")) {
            is JSONObject -> eps.keys().asSequence().toList().forEach { k -> eps.optJSONArray(k)?.let { parse(it, k.toIntOrNull() ?: 0) } }
            is JSONArray -> for (i in 0 until eps.length()) eps.optJSONArray(i)?.let { parse(it, i + 1) }
        }
        seasons.sortBy { it.number }
        val bd = info.optJSONArray("backdrop_path")?.optString(0)?.takeIf { it.isNotBlank() && it != "null" }
        val run = info.s("episode_run_time").toIntOrNull()
        return Details(
            plot = info.s("plot").ifBlank { series.plot },
            cast = list(info.s("cast")),
            director = info.s("director"),
            genre = info.s("genre").ifBlank { series.genre },
            year = info.s("releaseDate").ifBlank { info.s("release_date") }.take(4).ifBlank { series.year },
            duration = if (run != null && run > 0) "$run ${tr("د", "min")}" else "",
            rating = info.d("rating").takeIf { it > 0 } ?: series.rating,
            backdrop = bd ?: series.backdrop,
            poster = info.s("cover").ifBlank { null } ?: series.image,
            trailer = info.s("youtube_trailer").ifBlank { null },
            country = info.s("country"),
            ext = null,
            seasons = seasons,
            tmdbId = info.s("tmdb_id").ifBlank { info.s("tmdb") },
        )
    }

    fun epg(streamId: String, full: Boolean): List<Epg> {
        val o = JSONObject(
            if (full) raw("action" to "get_simple_data_table", "stream_id" to streamId)
            else raw("action" to "get_short_epg", "stream_id" to streamId, "limit" to "6"),
        )
        val a = o.optJSONArray("epg_listings") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { e ->
            Epg(
                b64(e.s("title")), b64(e.s("description")),
                (e.s("start_timestamp").toLongOrNull() ?: 0) * 1000,
                (e.s("stop_timestamp").toLongOrNull() ?: 0) * 1000,
            )
        }.filter { it.end > it.start }.distinctBy { it.start }.sortedBy { it.start }
    }

    /** The whole programme guide (XMLTV) for every channel that has one: a single small file. */
    fun downloadXmltv(dest: java.io.File) = failover { host -> downloadXmltvFrom(host, dest) }

    private fun downloadXmltvFrom(host: String, dest: java.io.File) {
        val url = "$host/xmltv.php".toHttpUrl().newBuilder()
            .addQueryParameter("username", user).addQueryParameter("password", pass).build()
        val req = Request.Builder().url(url).header("User-Agent", UA).build()
        val tmp = java.io.File(dest.path + ".tmp")
        http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            r.body!!.byteStream().use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
        }
        if (!tmp.renameTo(dest)) { dest.delete(); if (!tmp.renameTo(dest)) tmp.delete() }
    }

    private fun b64(s: String) = try {
        String(Base64.decode(s, Base64.DEFAULT), Charsets.UTF_8).trim()
    } catch (e: Exception) {
        s
    }

    private fun streamUrl(section: String, file: String): String = base.toHttpUrl().newBuilder()
        .addPathSegment(section)
        .addPathSegment(user)
        .addPathSegment(pass)
        .addPathSegment(file)
        .build().toString()

    fun liveUrl(id: String, hls: Boolean) = streamUrl("live", "$id.${if (hls) "m3u8" else "ts"}")
    fun movieUrl(id: String, ext: String) = streamUrl("movie", "$id.${ext.ifBlank { "mp4" }}")
    fun episodeUrl(id: String, ext: String) = streamUrl("series", "$id.${ext.ifBlank { "mp4" }}")

    companion object {
        /** Accepts «host:port», «http://host:port/» or a full get.php link; keeps scheme://host[:port][/subpath]. */
        fun normalize(input: String): String {
            val t = input.trim().let { if (it.contains("://")) it else "http://$it" }
            val u = t.toHttpUrlOrNull() ?: throw IOException(tr("عنوان السيرفر غير صحيح", "Invalid server address"))
            val host = if (u.host.contains(':')) "[${u.host}]" else u.host
            val defaultPort = (u.scheme == "http" && u.port == 80) || (u.scheme == "https" && u.port == 443)
            val portPart = if (defaultPort) "" else ":${u.port}"
            val segs = u.pathSegments.filter { it.isNotEmpty() }.let { s ->
                if (s.lastOrNull()?.endsWith(".php", ignoreCase = true) == true) s.dropLast(1) else s
            }
            val path = if (segs.isEmpty()) "" else "/" + segs.joinToString("/")
            return "${u.scheme}://$host$portPart$path"
        }
    }
}

fun fmtDuration(sec: Int): String {
    val h = sec / 3600
    val m = sec / 60 % 60
    return if (h > 0) tr("${h}س ${m}د", "${h}h ${m}m") else tr("${m} د", "${m} min")
}

/** «01:46:28» → «1h 46m»; any other text is kept as it is. */
fun hmsToText(s: String): String {
    val p = s.split(':').map { it.trim().toIntOrNull() }
    if (p.size == 3 && p.all { it != null }) return fmtDuration(p[0]!! * 3600 + p[1]!! * 60 + p[2]!!)
    return s
}
