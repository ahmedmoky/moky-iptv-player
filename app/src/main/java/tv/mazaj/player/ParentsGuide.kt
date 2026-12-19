package tv.mazaj.player

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * A Parents' guide worked out by Cohere's model from what TMDB says about the title (plot, genres, age rating,
 * keywords): each of five categories gets a level 0 none, 1 mild, 2 moderate, 3 severe. It is an estimate, not an
 * official rating. Needs cohere.key in local.properties; without it the app keeps the keyword warnings.
 * One answer per title, kept on the TV for 90 days, so a title costs one call, once.
 */
object ParentsGuide {
    private val key = BuildConfig.COHERE_KEY.trim()
    val enabled get() = key.isNotEmpty()
    private const val MODEL = "command-a-03-2025"
    private val CATS = listOf("sex", "violence", "drugs", "language", "scary")

    private val http = Http.client.newBuilder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
    private var dir: java.io.File? = null
    private val mem = HashMap<String, Map<String, Int>>()
    fun init(ctx: android.content.Context) { dir = ctx.cacheDir.resolve("guide").also { it.mkdirs() } }

    fun levelLabel(l: Int) = when (l) {
        1 -> tr("خفيف", "Mild")
        2 -> tr("متوسط", "Moderate")
        else -> tr("شديد", "Severe")
    }

    /** Categories at level 1 or more, worst first. Null when no answer is available. */
    suspend fun classify(id: String, name: String, year: String, plot: String, genre: String, age: Int?, hints: List<String>): Map<String, Int>? {
        if (!enabled || id.isBlank()) return null
        synchronized(mem) { mem[id] }?.let { return it }
        return withContext(Dispatchers.IO) {
            val f = dir?.resolve("$id.json")
            if (f != null && f.exists() && System.currentTimeMillis() - f.lastModified() < 90L * 86400_000) {
                runCatching { parse(JSONObject(f.readText())) }.getOrNull()?.let { synchronized(mem) { mem[id] = it }; return@withContext it }
            }
            runCatching {
                val prompt = """
                    Rate the content of this title for a parents' guide, like the one on IMDb.
                    Title: $name ($year)
                    Genres: $genre
                    Official minimum age: ${age ?: "unknown"}
                    Content hints from keywords: ${hints.joinToString().ifEmpty { "none" }}
                    Plot: ${plot.take(900)}

                    For each category give an integer: 0 none, 1 mild, 2 moderate, 3 severe.
                    Categories: sex (sex and nudity), violence (violence and gore), drugs (alcohol, drugs and smoking),
                    language (profanity), scary (frightening and intense scenes).
                    Be conservative: if you do not know the title, judge only from the genres, plot, hints and age.
                    Answer with JSON only, exactly like: {"sex":0,"violence":0,"drugs":0,"language":0,"scary":0}
                """.trimIndent()
                val body = JSONObject()
                    .put("model", MODEL)
                    .put("temperature", 0)
                    .put("response_format", JSONObject().put("type", "json_object"))
                    .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", prompt)))
                val req = Request.Builder().url("https://api.cohere.com/v2/chat")
                    .header("Authorization", "Bearer $key")
                    .post(body.toString().toRequestBody("application/json".toMediaType())).build()
                http.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) { android.util.Log.w("Moky", "guide ${r.code}"); return@runCatching null }
                    val text = JSONObject(r.body!!.string()).getJSONObject("message").getJSONArray("content").getJSONObject(0).getString("text")
                    val a = text.indexOf('{')
                    val z = text.lastIndexOf('}')
                    if (a < 0 || z < a) return@runCatching null
                    val o = JSONObject(text.substring(a, z + 1))
                    val res = parse(o)
                    runCatching {
                        f?.let { target ->
                            val tmp = java.io.File(target.path + ".part")
                            tmp.writeText(o.toString())
                            if (!tmp.renameTo(target)) { target.delete(); if (!tmp.renameTo(target)) tmp.delete() }
                        }
                    }
                    synchronized(mem) { mem[id] = res }
                    res
                }
            }.onFailure { android.util.Log.w("Moky", "guide: $it") }.getOrNull()
        }
    }

    private fun parse(o: JSONObject): Map<String, Int> =
        CATS.associateWith { o.optInt(it, 0).coerceIn(0, 3) }.filterValues { it > 0 }
            .entries.sortedByDescending { it.value }.associate { it.key to it.value }
}
