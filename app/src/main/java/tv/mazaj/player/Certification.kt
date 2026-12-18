package tv.mazaj.player

import org.json.JSONObject

/**
 * Age ratings for the Middle East. TMDB keeps one rating per country (PG-13 for the US, PG15 for the UAE,
 * R15+ for Japan, 15 for the UK…); this turns every one of them into a minimum age, so the app shows one
 * familiar "+15" badge and can filter by age (parental control) whatever country the rating came from.
 */
object Certification {
    /** Gulf and Levant regulators first (the audience of this app), then the usual references. */
    private val ME = listOf("AE", "SA", "EG", "KW", "QA", "BH", "OM", "JO", "LB")
    private val FALLBACK = listOf("US", "GB", "DE", "FR", "JP")
    private val AGES = intArrayOf(0, 7, 12, 13, 15, 16, 18)

    /** Ratings that are not just a number, per country. Anything not listed is read by its number. */
    private val NAMED = mapOf(
        // US movies
        "G" to 0, "PG" to 8, "PG-13" to 13, "R" to 17, "NC-17" to 18,
        // US TV
        "TV-Y" to 0, "TV-G" to 0, "TV-Y7" to 7, "TV-Y7-FV" to 7, "TV-PG" to 10, "TV-14" to 14, "TV-MA" to 17,
        // Gulf (UAE, Saudi, Kuwait, Qatar, Bahrain, Oman): G, PG, PG12, PG13, PG15, R12, R15, R18, 21+
        "PG12" to 12, "PG-12" to 12, "PG13" to 13, "PG15" to 15, "PG-15" to 15,
        "R12" to 12, "R13" to 13, "R15" to 15, "R15+" to 15, "R18" to 18, "R18+" to 18, "R-18" to 18,
        // UK, France, Egypt, "for everyone"
        "U" to 0, "UC" to 0, "ALL" to 0, "TP" to 0, "AL" to 0, "A" to 0, "عام" to 0, "للجميع" to 0,
        "12A" to 12, "BBFC 12" to 12,
    )

    /** One rating ("PG-13", "+15", "R15+", "12A", "عام"…) as a minimum age, or null when it can't be read. */
    fun minAge(raw: String): Int? {
        val s = raw.trim().uppercase()
        if (s.isEmpty() || s == "NR" || s == "NOT RATED" || s == "UNRATED") return null
        NAMED[s]?.let { return it }
        val digits = Regex("""\d{1,2}""").find(s)?.value?.toIntOrNull() ?: return null
        return if (digits > 18) 18 else digits // "21+" is still "adults only" for the app
    }

    /** The closest standard age at or above [age]: 0, 7, 12, 13, 15, 16 or 18. */
    private fun snap(age: Int) = AGES.firstOrNull { it >= age } ?: 18

    /** "+15", or "للجميع"/"All" for every audience. */
    fun label(age: Int) = if (age <= 0) tr("للجميع", "All") else "+${snap(age)}"

    /** Colour of the badge: green for everyone, amber up to 13, orange up to 16, red for adults. */
    fun color(age: Int): Long = when {
        age <= 0 -> 0xFF2E9D57
        age <= 13 -> 0xFFD9A400
        age <= 16 -> 0xFFE8741E
        else -> 0xFFD62828
    }

    /** Is a title with this age allowed when the household limit is [limit]? An unrated title (null) is not. */
    fun allowed(age: Int?, limit: Int) = limit >= 18 || (age != null && age <= limit)

    /** Minimum age from a TMDB movie "release_dates" block, [region] countries first. */
    fun fromMovie(block: JSONObject?): Int? {
        val results = block?.optJSONArray("results") ?: return null
        val byCountry = HashMap<String, Int>()
        for (i in 0 until results.length()) {
            val c = results.optJSONObject(i) ?: continue
            val list = c.optJSONArray("release_dates") ?: continue
            // Theatrical (type 3) first, then whatever else carries a rating.
            val rated = (0 until list.length()).mapNotNull { list.optJSONObject(it) }
                .filter { it.optString("certification").isNotBlank() }
                .sortedBy { if (it.optInt("type") == 3) 0 else 1 }
            rated.firstNotNullOfOrNull { minAge(it.optString("certification")) }
                ?.let { byCountry[c.optString("iso_3166_1")] = it }
        }
        return pick(byCountry)
    }

    /** Minimum age from a TMDB series "content_ratings" block. */
    fun fromTv(block: JSONObject?): Int? {
        val results = block?.optJSONArray("results") ?: return null
        val byCountry = HashMap<String, Int>()
        for (i in 0 until results.length()) {
            val c = results.optJSONObject(i) ?: continue
            minAge(c.optString("rating"))?.let { byCountry[c.optString("iso_3166_1")] = it }
        }
        return pick(byCountry)
    }

    /** The Middle East's own rating when TMDB has one, else the first reference country that does. */
    private fun pick(byCountry: Map<String, Int>): Int? =
        (ME + FALLBACK).firstNotNullOfOrNull { byCountry[it] } ?: byCountry.values.firstOrNull()
}
