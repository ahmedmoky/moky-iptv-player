package tv.mazaj.player

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Calendar
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** An actor or director as Wikipedia describes them; [qid] is their Wikidata id. */
data class Person(val name: String, val photo: String?, val bigPhoto: String?, val about: String, val bio: String, val qid: String? = null)

/** A film or series a person appeared in, and the matching title in the subscription if there is one. */
data class Work(val title: String, val year: String, val here: Media?, val poster: String? = null, val rating: Double = 0.0)

/** Birth date, age, birthplace and filmography from Wikidata. */
data class Facts(val born: String, val age: Int?, val died: String, val place: String, val works: List<Work>)

/**
 * Photos and biographies from Wikipedia's public summary API, and age and filmography from
 * Wikidata's public query service (no account or key; IMDb forbids scraping, Wikidata is open).
 * Only the person's name and Wikidata id are sent; results are kept for the session.
 */
object People {
    private const val AGENT = "MokyIPTVPlayer/2.4 (Android TV IPTV player)"
    private val cache = ConcurrentHashMap<String, Person>()
    private val facts = ConcurrentHashMap<String, Facts>()
    private val http = Http.client.newBuilder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()
    private val validQid = Regex("Q\\d+")

    fun clear() {
        cache.clear()
        facts.clear()
    }
    private val film = Regex(
        "actor|actress|singer|comedian|director|filmmaker|screenwriter|presenter|model|rapper|musician|" +
            "ممثل|ممثلة|مغني|مغنية|مخرج|مخرجة|فنان|فنانة|مطرب|مطربة|كوميدي|مذيع|مذيعة|كاتب سيناريو",
        RegexOption.IGNORE_CASE,
    )

    fun cached(name: String) = cache[name]
    fun cachedFacts(qid: String?) = qid?.let { facts[it] }

    suspend fun lookup(name: String): Person = withContext(Dispatchers.IO) {
        cache[name]?.let { return@withContext it }
        if (Tmdb.personId(name) != null) {
            Tmdb.person(name)?.let { t ->
                // No biography at TMDB for this name: borrow Wikipedia's text, keep TMDB's photo.
                val p = if (t.bio.isNotBlank()) t else {
                    val w = listOf("en", "ar").firstNotNullOfOrNull { l -> runCatching { summary(l, name) }.getOrNull() }
                    if (w != null) t.copy(bio = w.bio, about = t.about.ifBlank { w.about }) else t
                }
                cache[name] = p
                return@withContext p
            }
        }
        val arabic = name.any { it in '؀'..'ۿ' }
        val langs = if (arabic) listOf("ar", "en") else listOf("en", "ar")
        val found = langs.firstNotNullOfOrNull { lang ->
            runCatching { summary(lang, name) }.onFailure { android.util.Log.w("Moky", "people $lang: $it") }.getOrNull()
        }
        val p = found ?: Person(name, null, null, "", "")
        cache[name] = p
        p
    }

    private fun summary(lang: String, name: String): Person? {
        val title = URLEncoder.encode(name.trim().replace(' ', '_'), "UTF-8").replace("+", "_")
        val req = Request.Builder()
            .url("https://$lang.wikipedia.org/api/rest_v1/page/summary/$title?redirect=true")
            .header("User-Agent", AGENT)
            .build()
        http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) return null
            val o = JSONObject(r.body?.string() ?: return null)
            if (o.optString("type") != "standard") return null
            val about = o.optString("description")
            val bio = o.optString("extract")
            // Only people from film and music: a namesake (a footballer, a city) is worse than no photo.
            if (!film.containsMatchIn(about + " " + bio.take(400))) return null
            return Person(
                name,
                o.optJSONObject("thumbnail")?.optString("source")?.ifBlank { null },
                o.optJSONObject("originalimage")?.optString("source")?.ifBlank { null },
                about,
                bio,
                o.optString("wikibase_item").ifBlank { null },
            )
        }
    }

    private fun sparql(q: String): List<JSONObject> {
        val url = "https://query.wikidata.org/sparql".toHttpUrl().newBuilder()
            .addQueryParameter("format", "json").addQueryParameter("query", q).build()
        http.newCall(Request.Builder().url(url).header("User-Agent", AGENT).header("Accept", "application/sparql-results+json").build())
            .execute().use { r ->
                if (!r.isSuccessful) return emptyList()
                val a = JSONObject(r.body?.string() ?: return emptyList()).optJSONObject("results")?.optJSONArray("bindings") ?: return emptyList()
                return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
            }
    }

    private fun JSONObject.v(k: String) = optJSONObject(k)?.optString("value").orEmpty()

    /** Age, birthplace and the works they were cast in, newest first, matched against the subscription. */
    suspend fun facts(qid: String): Facts = withContext(Dispatchers.IO) {
        facts[qid]?.let { return@withContext it }
        if (qid.startsWith("tmdb:")) {
            val tid = qid.removePrefix("tmdb:").toIntOrNull()
            val f = tid?.let { Tmdb.facts(it) } ?: Facts("", null, "", "", emptyList())
            if (facts.size > 200) facts.clear()
            facts[qid] = f
            return@withContext f
        }
        if (!validQid.matches(qid)) return@withContext Facts("", null, "", "", emptyList())
        val langs = if (Lang.ar) "ar,en" else "en,ar"
        val info = runCatching {
            sparql(
                "SELECT ?b ?d ?placeLabel WHERE { OPTIONAL { wd:$qid wdt:P569 ?b } OPTIONAL { wd:$qid wdt:P570 ?d } " +
                    "OPTIONAL { wd:$qid wdt:P19 ?place } SERVICE wikibase:label { bd:serviceParam wikibase:language \"$langs\". } } LIMIT 1",
            ).firstOrNull()
        }.getOrNull()
        val rows = runCatching {
            sparql(
                "SELECT ?w ?wLabel (YEAR(MIN(?date)) AS ?y) WHERE { ?w wdt:P161 wd:$qid . OPTIONAL { ?w wdt:P577 ?date } " +
                    "SERVICE wikibase:label { bd:serviceParam wikibase:language \"$langs\". } } GROUP BY ?w ?wLabel ORDER BY DESC(?y) LIMIT 60",
            )
        }.getOrDefault(emptyList())

        val born = info?.v("b").orEmpty().take(10)
        val died = info?.v("d").orEmpty().take(10)
        val age = Tmdb.computeAge(born, died)

        // Reuse Tmdb's cached normalized library instead of rebuilding 30k+ pairs on every lookup.
        val library = Tmdb.library()
        val works = rows.mapNotNull { r ->
            val t = r.v("wLabel")
            if (t.isBlank() || t.matches(Regex("Q\\d+"))) return@mapNotNull null
            val key = searchKey(t)
            val here = if (key.length >= 3) library.firstOrNull { it.first.contains(key) }?.second else null
            Work(t, r.v("y"), here)
        }.sortedByDescending { if (it.here != null) 1 else 0 }

        val f = Facts(born, age, died, info?.v("placeLabel").orEmpty().takeUnless { it.matches(Regex("Q\\d+")) }.orEmpty(), works)
        if (facts.size > 200) facts.clear()
        facts[qid] = f
        f
    }
}
