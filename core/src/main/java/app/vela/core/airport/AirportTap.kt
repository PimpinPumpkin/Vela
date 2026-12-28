package app.vela.core.airport

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.distanceTo
import java.util.Locale

/**
 * What a tapped airport on the map opens (SPEC 5.5). The basemap marks an airport with its codes and a class, often a name in the
 * local script, and a point in the middle of the airfield, 1 to 5 km from where the listing sits. So it is searched by name and
 * code over a wide area, and the answer is an airport's own listing, never the parking lot, hotel or station that carries its name.
 */
object AirportTap {
    /** How far from the tapped point the listing of a large airport can sit. */
    const val CAP_M = 6_000.0
    const val SEARCH_SPAN_M = 8_000.0

    data class Hint(val code: String?)

    fun parseKind(poiKind: String?): Hint? {
        val raw = poiKind?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val lower = raw.lowercase(Locale.ROOT)
        if (lower == "airport" || lower == "aerodrome" || lower == "international_airport") return Hint(null)
        if (lower.startsWith("airport:") || lower.startsWith("aerodrome:")) {
            val code = raw.substringAfter(':').trim().uppercase(Locale.ROOT).takeIf { it.length in 3..4 && it.all(Char::isLetterOrDigit) }
            return Hint(code)
        }
        return null
    }

    private val AIRPORT_WORDS = Regex(
        """airport|aerodrome|airfield|heliport|""" +
            """國際機場|国际机场|機場|机场|空港|飛行場|공항|مطار|""" +
            """a[ée]roport|aeropuerto|aeroporto|flughafen|luchthaven|havaliman|""" +
            """аэропорт|аеропорт|lotnisko|port lotniczy|สนามบิน|ท่าอากาศยาน|""" +
            """sân bay|שדה תעופה|נמל תעופה|αεροδρόμιο|αερολιμένας|हवाई अड्डा|""" +
            """bandara|lapangan terbang|flygplats|lufthavn|flyplass|lentoasema|""" +
            """letiště|letisko|repülőtér|aeroport""",
        RegexOption.IGNORE_CASE,
    )

    /** Businesses at an airport that carry its name or the word itself. */
    private val NOT_AIRPORT = Regex(
        """parking|garage|hotel|motel|inn\b|resort|hostel|lounge|shuttle|taxi|cab\b|""" +
            """car rental|rental|transfer|bus\b|bus stop|train|subway|metro|tram|rail|station|""" +
            """cargo|freight|logistics|flight school|academy|museum|restaurant|cafe|café|coffee|""" +
            """shop|store|bar\b|pub\b|spa\b|duty free|currency|exchange|atm\b|bank\b|""" +
            """clinic|pharmacy|police|fire|post office|chapel|church|mosque|""" +
            """停車場|停车场|酒店|飯店|旅館|車站|车站|站$|駐車場|ホテル|駅$|주차장|호텔|역$|버스|バス|巴士|موقف|فندق|محطة""",
        RegexOption.IGNORE_CASE,
    )

    fun isAirportCategory(category: String?): Boolean {
        val c = category?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        return AIRPORT_WORDS.containsMatchIn(c) && !NOT_AIRPORT.containsMatchIn(c)
    }

    fun isAirportName(name: String?): Boolean {
        val n = name?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        return AIRPORT_WORDS.containsMatchIn(n) && !NOT_AIRPORT.containsMatchIn(n)
    }

    /** Ordered search queries to resolve the tapped airport: name+IATA, bare name, IATA+airport, then plain "airport". */
    fun queries(name: String, code: String?): List<String> {
        val clean = name.trim()
        val c = code?.trim()?.uppercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
        val out = LinkedHashSet<String>()
        if (clean.isNotEmpty()) {
            if (c != null && !clean.uppercase(Locale.ROOT).contains(c)) out += "$clean $c"
            out += clean
        }
        if (c != null) out += "$c airport"
        out += "airport"
        return out.toList()
    }

    private fun tokenize(s: String): Set<String> =
        s.lowercase(Locale.ROOT)
            .split(Regex("[^\\p{L}\\p{N}]+"))
            .filter { it.length >= 2 && it !in GENERIC_AIRPORT_TOKENS }
            .toSet()

    private val GENERIC_AIRPORT_TOKENS = setOf(
        "airport", "international", "intl", "regional", "domestic", "municipal", "national",
        "aeropuerto", "aeroporto", "aeroport", "flughafen", "havalimani", "internacional", "internationale",
        "de", "du", "la", "le", "the", "of", "am", "im",
    )

    private fun nameMatches(tappedName: String, code: String?, candidateName: String): Boolean {
        if (code != null && Regex("\\b${Regex.escape(code)}\\b", RegexOption.IGNORE_CASE).containsMatchIn(candidateName)) return true
        val a = tokenize(tappedName)
        val b = tokenize(candidateName)
        if (a.isEmpty() || b.isEmpty()) return false
        return a.any { it in b }
    }

    /** Picks the primary live airport listing within [CAP_M] of the tapped airfield coordinate. */
    fun pick(tappedName: String, code: String?, tappedAt: LatLng, candidates: List<Place>): Place? {
        val near = candidates.filter { it.location.distanceTo(tappedAt) <= CAP_M }
        if (near.isEmpty()) return null
        val live = near.filterNot { it.permanentlyClosed }.ifEmpty { near }

        val byCat = live.filter { isAirportCategory(it.category) }
        val pool = byCat.ifEmpty {
            live.filter { isAirportName(it.name) && !NOT_AIRPORT.containsMatchIn(it.category.orEmpty()) }
        }
        if (pool.isEmpty()) return null

        val named = pool.filter { nameMatches(tappedName, code, it.name) }
        val ranked = named.ifEmpty { pool }

        // The main airport listing almost always carries hundreds or thousands of reviews (vs minor FBO/gate pins).
        return ranked.sortedWith(
            compareByDescending<Place> { (it.reviewCount ?: 0) >= 20 }
                .thenByDescending { it.reviewCount ?: 0 }
                .thenBy { it.location.distanceTo(tappedAt) },
        ).firstOrNull()
    }
}
