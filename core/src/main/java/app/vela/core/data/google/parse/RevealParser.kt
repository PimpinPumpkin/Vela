package app.vela.core.data.google.parse

import app.vela.core.config.Calibration
import app.vela.core.data.google.GoogleResponse
import app.vela.core.data.google.at
import app.vela.core.data.google.dbl
import app.vela.core.data.google.str
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.distanceTo
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * Google's answer for a point: the keyless `/maps/preview/reveal` request behind Google Maps'
 * dropped-pin card (SPEC 3.1). Positions come from calibration (`revealPaths`); the defaults:
 *
 *   [0]    = [line1, line2], the card's two lines
 *   [1][0] = the full address ("55 New Montgomery St, San Francisco, CA 94105")
 *   [1][2] = [_, _, lat, lng], the point Google matched
 *   [2]    = a long list holding one JSON object whose key "184" is
 *            [[kinds...], [neighborhood, street, street, city, postal code, state, country]]
 *
 * line1 is a street address, a range between houses ("501-555 Antioch Dr"), or the name of what
 * is at the point: a business, a landmark or a water body. The street part is null for a landmark
 * with no street ("Big Ben") and for water, whose matched point can be kilometers off.
 */
object RevealParser {
    data class Answer(
        val line1: String?,
        val line2: String?,
        val address: String?,
        val matched: LatLng?,
        /** The reply carried the address parts. Without them the street is unknown. */
        val hasParts: Boolean,
        val street: String?,
    )

    /** One house number leading the street ("55 New Montgomery St"), not a range ("501-555"). */
    private val HOUSE = Regex("""^\d+[A-Za-z]?\s""")

    /** The answer in [body], or null when it names nothing. */
    fun read(body: String, paths: Map<String, List<Int>> = Calibration.DEFAULT_REVEAL_PATHS): Answer? {
        fun p(k: String): IntArray = (paths[k] ?: Calibration.DEFAULT_REVEAL_PATHS.getValue(k)).toIntArray()
        val root = runCatching { GoogleResponse.parse(body) }.getOrNull() ?: return null
        fun text(el: JsonElement?): String? = el.str()?.trim()?.takeIf { it.isNotEmpty() }
        val key = p("partsKey").singleOrNull()?.toString()
        val parts = key?.let { keyed(root.at(*p("details")), it) }?.at(*p("parts")) as? JsonArray
        val answer = Answer(
            line1 = text(root.at(*p("line1"))),
            line2 = text(root.at(*p("line2"))),
            address = text(root.at(*p("address"))),
            matched = point(root.at(*p("lat")).dbl(), root.at(*p("lng")).dbl()),
            hasParts = parts != null,
            street = text(parts.at(*p("street"))),
        )
        return answer.takeIf { it.line1 != null || it.address != null || it.street != null }
    }

    /**
     * The pin at [at] for [a]. The name is the street (less a leading place name, as Tokyo writes
     * it), else line1, else "Dropped pin". The address is the full address, less a leading place
     * name: a business's name in it would become another place's address where a tap borrows it.
     * [Place.addressAt] is the matched point when the street starts with one house number and the
     * point is [addressAtM] meters off, as for Nominatim; a range, a landmark without a street and
     * water never set it.
     */
    fun place(a: Answer, at: LatLng, addressAtM: ClosedFloatingPointRange<Double>): Place {
        // What is at the point, when Google named it by something other than its street.
        val landmark = a.line1?.takeIf { a.hasParts && it != a.street }
        val street = a.street?.let { s -> landmark?.let { s.removePrefix("$it, ") } ?: s }
        val full = a.address
        val address = when {
            landmark == null -> full ?: listOfNotNull(a.line1, a.line2).joinToString(", ").ifEmpty { null }
            full != null && full.startsWith("$landmark, ") -> full.removePrefix("$landmark, ")
            else -> a.line2 ?: full
        }
        val house = street != null && HOUSE.containsMatchIn(street)
        return Place(
            id = "pin:${at.lat},${at.lng}",
            name = street ?: a.line1 ?: "Dropped pin",
            location = at,
            address = address,
            addressAt = a.matched?.takeIf { house && it.distanceTo(at) in addressAtM },
        )
    }

    /** [read] then [place]; null when the reply names nothing. */
    fun parse(body: String, at: LatLng, addressAtM: ClosedFloatingPointRange<Double>, paths: Map<String, List<Int>> = Calibration.DEFAULT_REVEAL_PATHS): Place? =
        read(body, paths)?.let { place(it, at, addressAtM) }

    private fun point(lat: Double?, lng: Double?): LatLng? =
        if (lat == null || lng == null || lat !in -90.0..90.0 || lng !in -180.0..180.0) null else LatLng(lat, lng)

    /** The value under [key] in the first JSON object in [el] that has it, depth first. */
    private fun keyed(el: JsonElement?, key: String): JsonElement? = when (el) {
        is JsonObject -> el[key] ?: el.values.firstNotNullOfOrNull { keyed(it, key) }
        is JsonArray -> el.firstNotNullOfOrNull { keyed(it, key) }
        else -> null
    }
}
