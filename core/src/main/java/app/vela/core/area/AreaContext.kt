package app.vela.core.area

import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo

/**
 * What the app knows about where an area label was tapped, and the two rules that keep a name-based source from answering for a
 * famous namesake: QUALIFY the query with the containing city, region and country of the tap, and VERIFY an answer against the
 * tap before it is shown.
 */
object AreaContext {
    /**
     * The "City, Region, Country" tail of a reverse-geocoded [address] ("1 Main St, Pittsburgh, PA 15212, USA" gives
     * "Pittsburgh, PA, USA"): street parts and zip codes dropped. Null when fewer than two named parts are left.
     */
    fun fromAddress(address: String?): String? {
        val parts = address.orEmpty().split(',').map { it.trim() }.map { p ->
            // "PA 15212" and "M1 4BT" end a part with a postal code: keep the leading region word only.
            p.replace(Regex("[ ]+[A-Z0-9]{2,4}[ ]?[0-9][A-Z0-9]{1,3}$"), "").trim()
        }.filter { it.isNotEmpty() && it.first().isLetter() }
        // "Wellington, Wellington, New Zealand" (city and region of one name) reads once.
        val tail = parts.fold(ArrayList<String>()) { acc, p -> if (acc.lastOrNull().equals(p, ignoreCase = true)) acc else acc.apply { add(p) } }.takeLast(3)
        return tail.joinToString(", ").takeIf { tail.size >= 2 }
    }

    /** How far from the tap an entity of [kind] may sit and still be the tapped place, meters. */
    fun reachMeters(kind: AreaKind): Double = when (kind) {
        AreaKind.NEIGHBORHOOD -> 15_000.0
        AreaKind.CITY, AreaKind.OTHER -> 80_000.0
        AreaKind.REGION -> 250_000.0
        AreaKind.COUNTRY -> 700_000.0
        AreaKind.CONTINENT -> 2_500_000.0
    }

    /** True when an answer at [at] may be shown for a tap at [tap]; an answer with no position cannot be checked here and passes. */
    fun verified(kind: AreaKind, tap: LatLng, at: LatLng?): Boolean = at == null || at.distanceTo(tap) <= reachMeters(kind)
}
