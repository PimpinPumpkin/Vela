package app.vela.core.hospital

import app.vela.core.model.LatLng
import java.util.Locale
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Traffic-light class for emergency room wait times: green under 1 h, amber 1–3 h, red over 3 h. */
enum class ErWaitSeverity {
    GREEN, AMBER, RED, UNKNOWN;

    companion object {
        fun ofMinutes(minutes: Int?): ErWaitSeverity = when {
            minutes == null -> UNKNOWN
            minutes < 60 -> GREEN
            minutes <= 180 -> AMBER
            else -> RED
        }
    }
}

/**
 * Live or modeled emergency / urgent-care wait time for a hospital place.
 * [waitMinutes] is the headline wait in minutes (null when closed or unavailable).
 * [isEstimate] is true when the feed explicitly marks the value as a model prediction rather than live telemetry.
 */
data class HospitalWait(
    val hospitalName: String,
    val waitMinutes: Int?,
    val waitMinMinutes: Int? = null,
    val waitMaxMinutes: Int? = null,
    val patientsWaiting: Int? = null,
    val category: String? = null,
    val statusLabel: String? = null,
    val statusSeverity: ErWaitSeverity? = null,
    val isClosed: Boolean = false,
    val isEstimate: Boolean = false,
    val note: String? = null,
    val sourceName: String,
    val sourceUrl: String,
    val fetchedAtMs: Long,
) {
    val severity: ErWaitSeverity
        get() = when {
            isClosed -> ErWaitSeverity.UNKNOWN
            statusSeverity != null -> statusSeverity
            else -> ErWaitSeverity.ofMinutes(waitMinutes ?: waitMaxMinutes ?: waitMinMinutes)
        }

    val hasData: Boolean
        get() = isClosed || waitMinutes != null || waitMinMinutes != null || waitMaxMinutes != null || patientsWaiting != null || !statusLabel.isNullOrBlank()
}

/** One facility record parsed from a live wait-time feed, before matching to a specific [app.vela.core.model.Place]. */
data class HospitalFeedEntry(
    val name: String,
    val location: LatLng?,
    val wait: HospitalWait,
)

/** True when a place's category, Google placeType, or name indicates a hospital, ER, or urgent care clinic. */
fun isHospitalPlace(name: String, category: String? = null, placeType: String? = null): Boolean {
    val type = placeType?.lowercase(Locale.US).orEmpty()
    if (type.contains("hospital") || type.contains("emergency") || type.contains("urgent_care")) return true
    val cat = category?.lowercase(Locale.US).orEmpty()
    if (HOSPITAL_KEYWORDS.any { cat.contains(it) }) return true
    val n = name.lowercase(Locale.US)
    return HOSPITAL_NAME_KEYWORDS.any { n.contains(it) }
}

private val HOSPITAL_KEYWORDS = listOf(
    "hospital", "emergency room", "emergency care", "urgent care", "a&e",
    "accident and emergency", "medical center", "medical centre", "health centre",
    "health center", "infirmary", "children's hospital", "emergency department",
)

private val HOSPITAL_NAME_KEYWORDS = listOf(
    "hospital", "medical centre", "medical center", "urgent care",
    "infirmary", "emergency department", "health centre", "health center",
)

/** Formats a wait in minutes for display ("45 min", "1 hr 15 min", "5 hr"). */
fun formatErWaitMinutes(minutes: Int): String {
    val clamped = minutes.coerceAtLeast(0)
    val h = clamped / 60
    val m = clamped % 60
    return when {
        h == 0 -> "$m min"
        m == 0 -> "$h hr"
        else -> "$h hr $m min"
    }
}

private val HR_RE = Regex("""(\d+)\s*(?:hr|hrs|hour|hours|h)\b""", RegexOption.IGNORE_CASE)
private val MIN_RE = Regex("""(\d+)\s*(?:min|mins|minute|minutes|m)\b""", RegexOption.IGNORE_CASE)
private val BARE_NUM_RE = Regex("""^\s*(\d+)\s*$""")

/** Parses duration strings such as `"5 hr 3 min"`, `"45 min"`, `"2 hours"`, or `"90"` into minutes. */
internal fun parseErDurationMinutes(raw: String?): Int? {
    val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val h = HR_RE.find(text)?.groupValues?.get(1)?.toIntOrNull()
    val m = MIN_RE.find(text)?.groupValues?.get(1)?.toIntOrNull()
    if (h != null || m != null) {
        val total = (h ?: 0) * 60 + (m ?: 0)
        return total.takeIf { it in 0..(48 * 60) }
    }
    return BARE_NUM_RE.find(text)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 0..(48 * 60) }
}

private val NON_ALNUM = Regex("""[^a-z0-9]+""")
private val STOP_WORDS = setOf(
    "the", "of", "and", "at", "in", "hospital", "centre", "center", "health",
    "medical", "emergency", "department", "room", "er", "ed", "care", "urgent",
    "general", "regional", "community", "clinic", "nhs", "trust", "campus",
)

internal fun hospitalNameTokens(name: String): Set<String> =
    name.lowercase(Locale.US)
        .replace('\'', ' ')
        .split(NON_ALNUM)
        .filter { it.length >= 2 && it !in STOP_WORDS }
        .toSet()

internal fun haversineMeters(a: LatLng, b: LatLng): Double {
    val r = 6_371_000.0
    val dLat = Math.toRadians(b.lat - a.lat)
    val dLng = Math.toRadians(b.lng - a.lng)
    val lat1 = Math.toRadians(a.lat)
    val lat2 = Math.toRadians(b.lat)
    val h = sin(dLat / 2).pow(2) + cos(lat1) * cos(lat2) * sin(dLng / 2).pow(2)
    return 2 * r * asin(sqrt(h.coerceIn(0.0, 1.0)))
}

/**
 * Matches a place to the best facility in [entries] by proximity and name similarity.
 * Accepts a coordinate match within 350 m outright, or within 2 km when at least one distinctive name token overlaps.
 */
fun matchHospitalEntry(
    placeName: String,
    placeLocation: LatLng,
    entries: List<HospitalFeedEntry>,
): HospitalWait? {
    val placeTokens = hospitalNameTokens(placeName)
    var best: Pair<Double, HospitalWait>? = null
    for (entry in entries) {
        if (!entry.wait.hasData) continue
        val dist = entry.location?.let { haversineMeters(placeLocation, it) } ?: Double.POSITIVE_INFINITY
        val entryTokens = hospitalNameTokens(entry.name)
        val overlap = if (placeTokens.isNotEmpty() && entryTokens.isNotEmpty()) {
            placeTokens.intersect(entryTokens).size
        } else 0
        val exactNorm = placeName.trim().equals(entry.name.trim(), ignoreCase = true)
        val noCoordMatch = entry.location == null && overlap >= 2
        val matched = exactNorm || noCoordMatch || dist <= 350.0 || (dist <= 2_000.0 && overlap > 0)
        if (!matched) continue
        // Prefer closer + higher name overlap; live data beats modeled estimates on a tie.
        val score = dist - overlap * 250.0 - (if (exactNorm) 1_000.0 else 0.0) + (if (entry.wait.isEstimate) 150.0 else 0.0)
        if (best == null || score < best.first) best = score to entry.wait
    }
    return best?.second
}
