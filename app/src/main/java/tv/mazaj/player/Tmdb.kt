package tv.mazaj.player

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.Calendar
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * The Movie Database (TMDB), the official API: plots in Arabic and English, ratings, cast with photos,
 * biographies, ages and filmographies, and a still for every episode. Used only when a key is built in
 * (local.properties: tmdb.key=...); without one the app keeps the provider's data and Wikipedia.
 */
object Tmdb {
    private val key = BuildConfig.TMDB_KEY.trim()
    val enabled get() = key.isNotEmpty()
    private const val IMG = "https://image.tmdb.org/t/p/"

    private val http = Http.client.newBuilder()
        .connectTimeout(8, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()
    // Big enough that the catalogue's poster searches do not push out the open title's answers.
    private val json = object : android.util.LruCache<String, JSONObject>(200) {}

    /** Answers are also kept on the TV for 30 days, so a title opened before opens at once, even offline. */
    private var dir: java.io.File? = null
    private val postersReady = CompletableDeferred<Unit>()
    fun init(ctx: android.content.Context) {
        dir = ctx.cacheDir.resolve("tmdb").also { it.mkdirs() }
        Thread {
            try { loadPosters() } finally { postersReady.complete(Unit) }
        }.apply { isDaemon = true; start() }
    }

    /** The poster chosen for each catalogue title, kept on the TV so a list opens with TMDB's pictures at once after a restart. */
    private fun postersFile() = dir?.resolve("posters.tsv")
    private fun loadPosters() {
        val f = postersFile() ?: return
        if (!f.exists()) return
        if (System.currentTimeMillis() - f.lastModified() > 30L * 86400_000) { f.delete(); return }
        var lines = 0
        runCatching {
            f.bufferedReader(Charsets.UTF_8, 64 * 1024).useLines { seq ->
                seq.forEach { l ->
                    lines++
                    val i = l.indexOf('\t')
                    if (i > 0) posterMemo[l.substring(0, i)] = l.substring(i + 1)
                }
            }
            // Compact the file if duplicate lines accumulated over time.
            if (lines > posterMemo.size + 500) {
                val sb = StringBuilder(posterMemo.size * 64)
                posterMemo.forEach { (k, v) -> if (v.isNotEmpty()) sb.append(k).append('\t').append(v).append('\n') }
                saveAtomically(f, sb.toString())
            }
        }
    }
    @Synchronized private fun savePoster(key: String, url: String) {
        val f = postersFile() ?: return
        runCatching { f.appendText(key.replace('\t', ' ').replace('\n', ' ') + "\t" + url + "\n") }
    }
    private fun file(url: String) = dir?.resolve(
        java.security.MessageDigest.getInstance("SHA-1").digest(url.toByteArray()).joinToString("") { "%02x".format(it) },
    )

    /** Actor name -> TMDB person id and preferred language, learnt from the credits of the titles opened. */
    private val personIds = ConcurrentHashMap<String, Int>()
    private val personLangs = ConcurrentHashMap<Int, String>()

    private val lang get() = if (Lang.ar) "ar-SA" else "en-US"

    /** Arabic titles (Egyptian and Arabic series, films) get their text in Arabic whatever the app language is. */
    private fun isAr(s: String) = s.any { it in '؀'..'ۿ' }
    private fun plangFor(id: Int) = if (Lang.ar) "ar-SA" else personLangs[id] ?: "en-US"
    private fun other(l: String) = if (l == "ar-SA") "en-US" else "ar-SA"

    fun clearSession() {
        personIds.clear()
        personLangs.clear()
        cleanMemo.clear()
        vetMemo.clear()
        libMovies = null
        libSeries = null
        libCache = emptyList()
    }

    private fun get(path: String, vararg q: Pair<String, String>): JSONObject? {
        val url = "https://api.themoviedb.org/3/$path".toHttpUrl().newBuilder().apply {
            q.forEach { (k, v) -> addQueryParameter(k, v) }
            if (key.length < 40) addQueryParameter("api_key", key)
        }.build()
        json[url.toString()]?.let { return it }
        val f = file(url.toString())
        if (f != null && f.exists() && System.currentTimeMillis() - f.lastModified() < 30L * 86400_000) {
            runCatching { JSONObject(f.readText()) }.getOrNull()?.let { json.put(url.toString(), it); return it }
        }
        val req = Request.Builder().url(url).apply { if (key.length >= 40) header("Authorization", "Bearer $key") }.build()
        return runCatching {
            http.newCall(req).execute().use { r ->
                if (!r.isSuccessful) { android.util.Log.w("Moky", "tmdb $path: HTTP ${r.code}"); null } else (r.body?.string() ?: return null).also { s -> runCatching { f?.let { saveAtomically(it, s) } } }.let { JSONObject(it) }
            }
        }.onFailure { android.util.Log.w("Moky", "tmdb $path: $it") }.getOrNull()?.also { json.put(url.toString(), it) }
    }

    /** Written beside the file and then renamed, so a reader never sees half an answer. */
    private fun saveAtomically(f: java.io.File, s: String) {
        val tmp = java.io.File(f.path + "." + Thread.currentThread().id + ".part")
        tmp.writeText(s)
        if (!tmp.renameTo(f)) { f.delete(); if (!tmp.renameTo(f)) tmp.delete() }
    }

    private fun img(path: String?, size: String) = path?.takeIf { it.isNotBlank() && it != "null" }?.let { IMG + size + it }

    /** "AR | The Batman (2022) 4K" -> ("The Batman", "2022"). */
    private val RX_YEAR = Regex("""(?:\(|\[|\s)((?:19|20)\d{2})(?:\)|\]|\s|$)""")
    private val RX_PREFIX = Regex("""^\s*[|\[(]?\s*[A-Z]{2,3}\s*(?:\||\]|\)|\s-\s)\s*""")
    private val RX_KIND = Regex("""^\s*(?:مسلسل|فيلم|برنامج)\s+""")
    private val RX_LABEL = Regex("""[-–|]?\s*(?:متعدد(?:ة)? الترجمات|مترجم(?:ة)?|مدبلج(?:ة)?|عربي|حصري)\s*$""")
    private val RX_YEARB = Regex("""[(\[]\s*(?:19|20)\d{2}\s*[)\]]""")
    private val RX_TAGS = Regex("""\b(?:4K|UHD|FHD|HD|SD|HEVC|H\.?26[45]|1080p|720p|2160p|MULTI|SUB|DUB|VOSTFR|S\d{1,2}(?:E\d{1,3})?)\b""", RegexOption.IGNORE_CASE)
    private val RX_YEAR_END = Regex("""\s(?:19|20)\d{2}\s*$""")
    private val RX_SEP = Regex("""[|_]+""")
    private val RX_WS = Regex("""\s+""")
    private val cleanMemo = ConcurrentHashMap<String, Pair<String, String>>()

    fun clean(name: String): Pair<String, String> {
        if (cleanMemo.size > 40_000) cleanMemo.clear()
        return cleanMemo.getOrPut(name) {
            var s = name
            val year = RX_YEAR.findAll(s).lastOrNull()?.groupValues?.get(1).orEmpty()
            s = s.replace(RX_PREFIX, "")
            s = s.replace(RX_KIND, "")
            s = s.replace(RX_LABEL, " ")
            s = s.replace(RX_YEARB, " ")
            s = s.replace(RX_TAGS, " ")
            if (year.isNotEmpty()) s = s.replace(RX_YEAR_END, " ")
            s = s.replace(RX_SEP, " ").replace(RX_WS, " ").trim(' ', '-', ':', '.')
            s to year
        }
    }

    /**
     * The TMDB id of [m]. The provider's own id wins. Otherwise the search results are judged, not just taken:
     * the title must match, the year must agree, and when the provider names a director or cast they must appear
     * in TMDB's credits. No match is better than a wrong trailer, so a doubtful title gives null.
     */
    private fun find(m: Media, tv: Boolean, known: String, d: Details? = null): Int? {
        known.toIntOrNull()?.takeIf { it > 0 }?.let { return it }
        val people = d?.let { (it.cast + it.director.split(',', '،', '/')).map(::norm).filter { n -> n.length >= 3 } }.orEmpty()
        return searchHit(m, tv, people)?.optInt("id")?.takeIf { it > 0 }
    }

    private val RX_MARK = Regex("[\\u064B-\\u065F\\u0670\\u0640]")
    /** Letters and digits only, lower case, Arabic spelling variants folded together. */
    private fun norm(s: String): String = RX_MARK.replace(s.lowercase(), "")
        .replace('أ', 'ا').replace('إ', 'ا').replace('آ', 'ا').replace('ة', 'ه').replace('ى', 'ي')
        .filter { it.isLetterOrDigit() || it == ' ' }.replace(RX_WS, " ").trim()

    private fun titleScore(want: String, o: JSONObject): Int {
        val w = norm(want)
        if (w.isEmpty()) return 0
        val names = listOf("title", "name", "original_title", "original_name").map { norm(o.optString(it)) }.filter { it.isNotEmpty() }
        if (names.any { it == w }) return 100
        if (names.any { it.length >= 4 && w.length >= 4 && (it.startsWith(w) || w.startsWith(it)) }) return 45
        return 0
    }

    private fun yearScore(want: String, o: JSONObject): Int {
        val y = want.toIntOrNull() ?: return 0
        val got = (o.optString("release_date").ifBlank { o.optString("first_air_date") }).take(4).toIntOrNull() ?: return 0
        return when (kotlin.math.abs(y - got)) { 0 -> 30; 1 -> 15; else -> -60 }
    }

    /** True when the provider's director/cast names show up in this TMDB title's credits. */
    private fun peopleMatch(kind: String, id: Int, people: List<String>): Boolean {
        if (people.isEmpty()) return false
        val c = get("$kind/$id/credits") ?: return false
        val have = buildList {
            for (k in listOf("cast", "crew")) c.optJSONArray(k)?.let { a -> for (i in 0 until minOf(a.length(), 40)) add(norm(a.optJSONObject(i)?.optString("name").orEmpty())) }
        }
        return people.any { p -> have.any { it == p || (it.isNotEmpty() && p.length >= 6 && (it.contains(p) || p.contains(it))) } }
    }

    private val posterMemo = ConcurrentHashMap<String, String>()
    private val posterInFlight = ConcurrentHashMap<String, Deferred<String?>>()
    private val posterGate = kotlinx.coroutines.sync.Semaphore(12)
    private val posterScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)

    /** The remembered answer for [m] without asking (null = not asked yet, empty = no match). */
    fun knownPoster(m: Media): String? = posterMemo[m.key]

    fun shownPoster(m: Media): String? = if (!enabled) m.image else posterMemo[m.key]?.ifEmpty { m.image } ?: m.image

    suspend fun poster(m: Media): String? = withContext(Dispatchers.IO) {
        if (!enabled || (m.kind != Kind.MOVIE && m.kind != Kind.SERIES)) return@withContext null
        postersReady.await()
        posterMemo[m.key]?.let { return@withContext it.ifEmpty { null } }
        val job = posterInFlight.computeIfAbsent(m.key) {
            posterScope.async {
                try {
                    posterGate.acquire()
                    try {
                        posterMemo[m.key]?.let { return@async it.ifEmpty { null } }
                        val r = runCatching { searchHit(m, m.kind == Kind.SERIES, quick = true) }
                        val url = img(r.getOrNull()?.optString("poster_path"), "w342").orEmpty()
                        posterMemo[m.key] = url
                        // Kept for next time. A miss is not (it may only be the network being down): it is asked again after a restart.
                        if (url.isNotEmpty()) savePoster(m.key, url)
                        url.ifEmpty { null }
                    } finally {
                        posterGate.release()
                    }
                } finally {
                    posterInFlight.remove(m.key)
                }
            }
        }
        job.await()
    }

    /** The first TMDB search result for a title of the catalogue, or null. */
    private fun searchHit(m: Media, tv: Boolean, people: List<String> = emptyList(), quick: Boolean = false): JSONObject? {
        val (title, cleanYear) = clean(m.name)
        val year = cleanYear.ifEmpty { m.year.take(4) }
        if (title.length < 2) return null
        val kind = if (tv) "tv" else "movie"
        val yearKey = if (tv) "first_air_date_year" else "year"
        // Providers append things like " - متعدد الترجمات": for fast poster cards try only the main title (max 2 requests).
        val forms = if (quick) {
            listOf(title.substringBefore(" - ").trim(), title).filter { it.length >= 2 }.distinct().take(1)
        } else {
            listOf(title, title.substringBefore(" - "), title.substringBefore(" -"), title.substringAfter("-", "").trim(), title.substringBefore(":"))
                .map { it.trim() }.filter { it.length >= 2 }.distinct()
        }
        val tries = buildList {
            for (f in forms) {
                if (year.isNotEmpty()) add(arrayOf("query" to f, yearKey to year))
                add(arrayOf("query" to f))
            }
        }
        var firstRes: JSONObject? = null
        val seen = HashSet<Int>()
        val scored = ArrayList<Pair<Int, JSONObject>>()
        for (t in tries) {
            val want = forms.firstOrNull { f -> t.any { it.first == "query" && it.second == f } } ?: title
            val res = get("search/$kind", *t, "language" to lang)?.optJSONArray("results") ?: continue
            if (firstRes == null && res.length() > 0) firstRes = res.optJSONObject(0)
            for (r in 0 until minOf(res.length(), 6)) {
                val o = res.optJSONObject(r) ?: continue
                if (!seen.add(o.optInt("id"))) continue
                val ts = titleScore(want, o)
                if (ts == 0) continue
                val s = ts + yearScore(year, o)
                if (s > 0) scored += s to o
            }
            // The exact title (and the year, when known, agreeing): no need for the looser searches.
            if ((scored.maxOfOrNull { it.first } ?: 0) >= 100) break
        }
        val bestScore = scored.maxOfOrNull { it.first } ?: 0
        val tied = scored.filter { it.first == bestScore }
        // Two titles alike in name and year: the one whose director or cast the provider lists wins (their credits are
        // asked only in that case).
        val best = (if (people.isNotEmpty() && bestScore >= 40 && tied.size > 1) tied.firstOrNull { peopleMatch(kind, it.second.optInt("id"), people) } else null)
            ?.second ?: tied.firstOrNull()?.second
        if (bestScore >= 70) return best
        // The names differ (translated, transliterated): TMDB's own first answer, as before, unless the year contradicts it.
        val fr = firstRes
        if (fr != null && yearScore(year, fr) >= 0) return fr
        android.util.Log.i("Moky", "tmdb '${m.name}': no match (best $bestScore)")
        return null
    }

    private val vetMemo = ConcurrentHashMap<String, Boolean>()

    /**
     * The provider's own trailer link is often a different film's. It is kept only when the YouTube video's
     * title mentions this work's name; otherwise it is dropped (no trailer beats a wrong one).
     */
    private fun trailerFits(ref: String?, names: List<String>): Boolean {
        val vid = youtubeId(ref) ?: ref?.takeIf { it.length == 11 } ?: return false
        val wants = names.map(::norm).filter { it.length >= 3 }
        if (wants.isEmpty()) return false
        if (vetMemo.size > 500) vetMemo.clear()
        return vetMemo.getOrPut(vid + "|" + wants.joinToString(",")) {
            runCatching {
                val u = "https://www.youtube.com/oembed?format=json&url=" + java.net.URLEncoder.encode("https://www.youtube.com/watch?v=$vid", "UTF-8")
                http.newBuilder().callTimeout(3, TimeUnit.SECONDS).build().newCall(Request.Builder().url(u).build()).execute().use { r ->
                    if (!r.isSuccessful) false else {
                        val t = norm(JSONObject(r.body?.string().orEmpty()).optString("title"))
                        wants.any { t.contains(it) }
                    }
                }
            }.getOrDefault(false)
        }
    }

    private fun mainCall(kind: String, id: Int, l: String) =
        get("$kind/$id", "language" to l, "append_to_response" to "credits,videos,keywords," + (if (kind == "tv") "content_ratings" else "release_dates"), "include_video_language" to "ar,en,tr,null,fr,es,de,it,pt,ru,hi,ko,ja,zh,fa,ur")

    /** Started together with the provider's request, so the answer is already cached when the details arrive. */
    suspend fun warm(m: Media) = withContext(Dispatchers.IO) {
        if (!enabled) return@withContext
        runCatching {
            val tv = m.kind == Kind.SERIES
            val id = find(m, tv, "") ?: return@runCatching
            mainCall(if (tv) "tv" else "movie", id, if (Lang.ar || isAr(m.name)) "ar-SA" else "en-US")
        }
    }

    /**
     * A sharp landscape picture for the home hero: TMDB's backdrop at full size (the provider's are often small
     * or a cropped poster). Uses the same request as the details page, so opening the title afterwards is instant.
     */
    suspend fun backdrop(m: Media): String? = withContext(Dispatchers.IO) {
        if (!enabled || (m.kind != Kind.MOVIE && m.kind != Kind.SERIES)) return@withContext null
        runCatching {
            val tv = m.kind == Kind.SERIES
            val id = find(m, tv, "") ?: return@runCatching null
            val o = mainCall(if (tv) "tv" else "movie", id, if (Lang.ar || isAr(m.name)) "ar-SA" else "en-US") ?: return@runCatching null
            // w1280: sharp on the TV's 1080p screen, a fraction of the original's (often 4K) size.
            img(o.optString("backdrop_path"), "w1280")
        }.getOrNull()
    }

    /** The provider's details, filled in and corrected from TMDB. Never fails: on any problem [d] comes back as it was. */
    suspend fun enrich(m: Media, d: Details): Details = withContext(Dispatchers.IO) {
        if (!enabled) return@withContext d
        runCatching { enrichOrThrow(m, d) }.onFailure { android.util.Log.w("Moky", "tmdb enrich: $it") }.getOrDefault(d)
    }

    private suspend fun enrichOrThrow(m: Media, d: Details): Details = coroutineScope {
        val tv = m.kind == Kind.SERIES
        val kind = if (tv) "tv" else "movie"
        val id = find(m, tv, d.tmdbId, d)
        android.util.Log.i("Moky", "tmdb '${m.name}' -> ${clean(m.name)} -> id $id")
        if (id == null) return@coroutineScope if (d.trailer.isNullOrBlank() || trailerFits(d.trailer, listOf(clean(m.name).first))) d else d.copy(trailer = null)
        val L = if (Lang.ar || isAr(m.name)) "ar-SA" else "en-US"
        val o = mainCall(kind, id, L) ?: return@coroutineScope d
        // An Arabic page with no overview yet: the English one.
        val overview = o.optString("overview").ifBlank {
            get("$kind/$id", "language" to other(L))?.optString("overview").orEmpty()
        }
        val credits = o.optJSONObject("credits")
        val castArr = credits?.optJSONArray("cast")
        val cast = (0 until (castArr?.length() ?: 0)).mapNotNull { castArr?.optJSONObject(it) }.take(15).map { c ->
            val n = c.optString("name")
            val pid = c.optInt("id")
            if (pid > 0) {
                if (personIds.size > 2000) { personIds.clear(); personLangs.clear() }
                personIds[n] = pid
                personLangs[pid] = L
            }
            n
        }
        val crew = credits?.optJSONArray("crew")
        val director = (0 until (crew?.length() ?: 0)).mapNotNull { crew?.optJSONObject(it) }
            .filter { it.optString("job") == "Director" }.joinToString(", ") { it.optString("name") }
            .ifBlank {
                val cb = o.optJSONArray("created_by")
                (0 until (cb?.length() ?: 0)).mapNotNull { cb?.optJSONObject(it)?.optString("name")?.takeIf { s -> s.isNotBlank() } }.joinToString(", ")
            }
        val genresArr = o.optJSONArray("genres")
        val genres = genresArr?.let { g -> (0 until g.length()).mapNotNull { g.optJSONObject(it)?.optString("name")?.takeIf { s -> s.isNotBlank() } }.joinToString(", ") }.orEmpty()
        val vids = o.optJSONObject("videos")?.optJSONArray("results")
        val trailerList = (0 until (vids?.length() ?: 0)).mapNotNull { vids?.optJSONObject(it) }
            .filter { it.optString("site") == "YouTube" }
            .sortedWith(
                compareByDescending<JSONObject> { if (it.optString("type") == "Trailer") 2 else if (it.optString("type") == "Teaser") 1 else 0 }
                    .thenByDescending { when (it.optString("iso_639_1")) { "ar" -> 2; "en" -> 1; else -> 0 } },
            )
            .map { it.optString("key") }.filter { it.isNotBlank() }.distinct().take(4)
        val trailer = trailerList.firstOrNull()
        val date = o.optString(if (tv) "first_air_date" else "release_date")
        val runtime = if (tv) o.optJSONArray("episode_run_time")?.optInt(0) ?: 0 else o.optInt("runtime")
        val country = o.optJSONArray("production_countries")?.optJSONObject(0)?.optString("name").orEmpty()

        // A still, a name and a plot for every episode, all seasons at once.
        val stills = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val vetJob = async {
            trailer == null && !d.trailer.isNullOrBlank() &&
                trailerFits(d.trailer, listOf(clean(m.name).first, o.optString("name"), o.optString("title"), o.optString("original_name"), o.optString("original_title")))
        }
        val seasons = if (!tv) d.seasons else d.seasons.map { s ->
            async {
                val so = get("tv/$id/season/${s.number}", "language" to L)
                if (so == null) { android.util.Log.i("Moky", "tmdb season ${s.number} of $id: no answer"); return@async s }
                val ea = so.optJSONArray("episodes")
                android.util.Log.i("Moky", "tmdb season ${s.number} of $id: ${ea?.length() ?: 0} episodes, ours ${s.episodes.size} (first no. ${s.episodes.firstOrNull()?.episode})")
                val byNum = (0 until (ea?.length() ?: 0)).mapNotNull { ea?.optJSONObject(it) }.associateBy { it.optInt("episode_number") }
                // Some series carry one promo picture as the "still" of every episode: that is not a still.
                val shared = byNum.values.map { it.optString("still_path") }.filter { it.isNotBlank() && it != "null" }
                    .groupingBy { it }.eachCount().filterValues { it > 1 }.keys
                s.copy(
                    cover = s.cover ?: img(so.optString("poster_path"), "w342"),
                    episodes = s.episodes.map { e ->
                        val te = byNum[e.episode] ?: return@map e
                        val still = if (te.optString("still_path") in shared) null else img(te.optString("still_path"), "w500")
                        if (still != null) stills += e.key
                        e.copy(
                            image = still ?: e.image,
                            plot = e.plot.ifBlank { te.optString("overview") },
                            rating = if (e.rating > 0) e.rating else te.optDouble("vote_average", 0.0),
                            durationSec = if (e.durationSec > 0) e.durationSec else te.optInt("runtime") * 60,
                        )
                    },
                )
            }
        }.awaitAll()

        // Warm the first actors' pages in the background so tapping a name opens at once.
        launch(Dispatchers.IO) { cast.take(8).forEach { n -> personIds[n]?.let { pid -> get("person/$pid", "language" to L, "append_to_response" to "combined_credits") } } }
        d.copy(
            plot = overview.ifBlank { d.plot },
            cast = cast.ifEmpty { d.cast },
            director = director.ifBlank { d.director },
            genre = genres.ifBlank { d.genre },
            year = date.take(4).ifBlank { d.year },
            duration = d.duration.ifBlank { if (runtime > 0) fmtDuration(runtime * 60) else "" },
            rating = o.optDouble("vote_average", 0.0).takeIf { it > 0 } ?: d.rating,
            backdrop = img(o.optString("backdrop_path"), "w1280") ?: d.backdrop,
            poster = img(o.optString("poster_path"), "w500") ?: d.poster,
            trailer = trailer ?: d.trailer?.takeIf { vetJob.await() },
            trailers = trailerList,
            country = d.country.ifBlank { country },
            seasons = seasons,
            stills = stills.toSet(),
            tmdbId = id.toString(),
            age = (if (tv) Certification.fromTv(o.optJSONObject("content_ratings")) else Certification.fromMovie(o.optJSONObject("release_dates"))) ?: d.age,
            warnings = run {
                val kw = o.optJSONObject("keywords")?.let { it.optJSONArray(if (tv) "results" else "keywords") }
                val words = (0 until (kw?.length() ?: 0)).mapNotNull { kw?.optJSONObject(it)?.optString("name") }
                val gids = (0 until (genresArr?.length() ?: 0)).mapNotNull { genresArr?.optJSONObject(it)?.optInt("id") }
                Warnings.detect(words, gids)
            },
        )
    }

    @Volatile private var libMovies: List<Media>? = null
    @Volatile private var libSeries: List<Media>? = null
    @Volatile private var libCache: List<Pair<String, Media>> = emptyList()

    /** The subscription's titles keyed for matching; built once per catalogue, not per actor. */
    fun library(): List<Pair<String, Media>> {
        val m = Repo.items(Kind.MOVIE)
        val s = Repo.items(Kind.SERIES)
        if (m !== libMovies || s !== libSeries) {
            libCache = (m + s).map { searchKey(clean(it.name).first) to it }
            libMovies = m
            libSeries = s
        }
        return libCache
    }

    fun computeAge(born: String, died: String): Int? {
        val bp = born.take(10).split('-')
        val by = bp.getOrNull(0)?.toIntOrNull() ?: return null
        val bm = bp.getOrNull(1)?.toIntOrNull() ?: 1
        val bd = bp.getOrNull(2)?.toIntOrNull() ?: 1
        val cal = Calendar.getInstance()
        val dp = died.take(10).split('-')
        val ey = dp.getOrNull(0)?.toIntOrNull() ?: cal.get(Calendar.YEAR)
        val em = dp.getOrNull(1)?.toIntOrNull() ?: (cal.get(Calendar.MONTH) + 1)
        val ed = dp.getOrNull(2)?.toIntOrNull() ?: cal.get(Calendar.DAY_OF_MONTH)
        var age = ey - by
        if (em < bm || (em == bm && ed < bd)) age--
        return age.takeIf { it >= 0 }
    }

    fun personId(name: String) = personIds[name]

    /** Photo and biography of a person in the cast of a title opened this session (Arabic biography, else English). */
    fun person(name: String): Person? {
        val id = personIds[name] ?: return null
        val pl = plangFor(id)
        val o = get("person/$id", "language" to pl, "append_to_response" to "combined_credits") ?: return null
        val bio = o.optString("biography").ifBlank {
            get("person/$id", "language" to other(pl))?.optString("biography").orEmpty()
        }
        val dept = when (o.optString("known_for_department")) {
            "Acting" -> tr("ممثل", "Actor")
            "Directing" -> tr("مخرج", "Director")
            "Writing" -> tr("كاتب", "Writer")
            "" -> ""
            else -> o.optString("known_for_department")
        }
        return Person(name, img(o.optString("profile_path"), "w185"), img(o.optString("profile_path"), "h632"), dept, bio, "tmdb:$id")
    }

    /** Age, birthplace and filmography (newest first, titles in the subscription first). */
    fun facts(id: Int): Facts? {
        val o = get("person/$id", "language" to plangFor(id), "append_to_response" to "combined_credits") ?: return null
        val born = o.optString("birthday").takeUnless { it == "null" }.orEmpty()
        val died = o.optString("deathday").takeUnless { it == "null" }.orEmpty()
        val ca = o.optJSONObject("combined_credits")?.optJSONArray("cast")
        val library = library()
        val works = (0 until (ca?.length() ?: 0)).mapNotNull { ca?.optJSONObject(it) }
            .distinctBy { it.optInt("id") }
            // Talk shows and news appearances ("as himself") only clutter the filmography.
            .filter { c -> val g = c.optJSONArray("genre_ids"); (0 until (g?.length() ?: 0)).none { g!!.optInt(it) == 10767 || g.optInt(it) == 10763 } }
            .map { c ->
                val title = c.optString("title").ifBlank { c.optString("name") }
                val original = c.optString("original_title").ifBlank { c.optString("original_name") }
                val year = c.optString("release_date").ifBlank { c.optString("first_air_date") }.take(4)
                val keys = listOf(title, original).map { searchKey(it) }.filter { it.length >= 3 }.distinct()
                val here = library.firstOrNull { (k, _) -> keys.any { it == k } }?.second
                    ?: library.firstOrNull { (k, _) -> keys.any { k.contains(it) && it.length >= 5 } }?.second
                Work(title, year, here, img(c.optString("poster_path"), "w342"), c.optDouble("vote_average", 0.0)) to c.optDouble("popularity", 0.0)
            }
            .filter { it.first.title.isNotBlank() }
            .sortedWith(compareByDescending<Pair<Work, Double>> { if (it.first.here != null) 1 else 0 }.thenByDescending { it.first.year })
            .take(80).map { it.first }
        return Facts(born, computeAge(born, died), died, o.optString("place_of_birth").takeUnless { it == "null" }.orEmpty(), works)
    }
}
