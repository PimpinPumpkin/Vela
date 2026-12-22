package app.vela.core.area

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.distanceTo
import app.vela.core.util.PlaceNames

/**
 * A tap on a place-name label of the basemap (a city, state, country, neighborhood, island, lake,
 * sea). The label carries its OpenMapTiles class, which says what kind of Google row answers it:
 * "Juba" with class `city` is the CITY row named Juba nearest the label, never a business of that
 * name, and a country label is the COUNTRY row even when Google's center sits hundreds of
 * kilometers from where the label is drawn.
 */
object LabelTap {
    /** Area kind a basemap place class stands for, or null when the class is not an area label. */
    fun kindFor(placeClass: String?): AreaKind? = when (placeClass?.trim()?.lowercase()) {
        "continent" -> AreaKind.CONTINENT
        "country" -> AreaKind.COUNTRY
        "state", "province", "region", "county" -> AreaKind.REGION
        "city", "town", "village", "hamlet", "locality", "municipality", "isolated_dwelling" -> AreaKind.CITY
        "suburb", "quarter", "neighbourhood", "neighborhood", "borough" -> AreaKind.NEIGHBORHOOD
        else -> null
    }

    /** Named natural features that have no [AreaKind]: islands and water bodies. */
    private val FEATURE_RADIUS_M = mapOf(
        "island" to 100_000.0, "islet" to 50_000.0, "archipelago" to 250_000.0,
        "lake" to 100_000.0, "bay" to 250_000.0, "sea" to 1_000_000.0, "ocean" to 2_000_000.0,
    )

    private fun cls(placeClass: String?) = placeClass?.trim()?.lowercase()

    /** True when [placeClass] names a place-name label (area or natural feature). */
    fun isNameLabel(placeClass: String?): Boolean = kindFor(placeClass) != null || cls(placeClass) in FEATURE_RADIUS_M

    /** How far from the label point the answer may sit, meters. */
    fun radiusMeters(placeClass: String?): Double =
        kindFor(placeClass)?.let { AreaSearchWindow.radiusMeters(it) } ?: FEATURE_RADIUS_M[cls(placeClass)] ?: 30_000.0

    /** The request window height for the lookup (the search call clamps it to its own cap). */
    fun spanMeters(placeClass: String?): Double = radiusMeters(placeClass) * 2.0

    /** Google place-type token for an area of [kind], so a label that stays a stub still reads as
     *  an area (no Start, no drive time). */
    fun typeToken(kind: AreaKind): String? = when (kind) {
        AreaKind.COUNTRY -> "country"
        AreaKind.REGION -> "administrative_area_level_1"
        AreaKind.CITY -> "locality"
        AreaKind.NEIGHBORHOOD -> "neighborhood"
        AreaKind.CONTINENT -> AreaContinents.TYPE
        AreaKind.OTHER -> null
    }

    private val FEATURE_WORDS = listOf("island", "lake", "sea", "ocean", "bay", "water", "reservoir", "archipelago", "strait", "gulf", "channel")

    /** An island or water row: no opening hours, and a category (when it has one) that names such a feature.
     *  Not [AreaClassifier.hasBusinessEvidence]: an island's address line ("New York, NY 10044") has digits. */
    private fun isFeatureRow(p: Place): Boolean =
        p.hours.isEmpty() && p.category.let { c -> c.isNullOrBlank() || FEATURE_WORDS.any { c.lowercase().contains(it) } }

    private fun nameAgrees(label: String, rowName: String): Boolean = PlaceNames.same(label, rowName) || exactName(label, rowName)

    /** The same name letter for letter (accents and case ignored), or with Google's administrative word. */
    private fun exactName(label: String, rowName: String): Boolean {
        val a = AreaNames.norm(label)
        if (a.isEmpty()) return false
        val b = AreaNames.norm(rowName.substringBefore(','))
        // Google's own name for a city can carry its administrative word ("Taipei City", "City of London").
        return a == b || b == "$a city" || b == "$a municipality" || b == "city of $a"
    }

    /**
     * The row a tapped label opens: of [rows] (Google's answer to a search for [name] around [at]),
     * the nearest one whose name agrees with the label and whose type is an area of the label's
     * kind (or, for an island or water label, any non-business row), within the class radius.
     * Null when Google has no such row.
     */
    fun pick(placeClass: String?, name: String, at: LatLng, rows: List<Place>): Place? {
        val kind = kindFor(placeClass)
        if (kind == null && !isNameLabel(placeClass)) return null
        val reach = radiusMeters(placeClass)
        val near = rows.asSequence()
            .map { AreaClassifier.withInferredType(it) }
            .filter { it.location.distanceTo(at) <= reach }
            .filter { if (kind != null) kindFits(kind, AreaClassifier.classify(it)) else isFeatureRow(it) }
            .toList()
        val named = near.filter { nameAgrees(name, it.name) }
        // Google files some areas under another administrative level than the basemap draws them (Hong Kong, Macau and Singapore are
        // cities on the map and countries or regions to Google). Only when no row of the label's own kind agrees, a same-named row of
        // another administrative level, nearest to the tap and inside the class reach, is the label's place. The name must agree
        // (never "the first row"), and the reach still bounds it, so a same-named place far away stays refused.
        if (named.isEmpty() && kind != null && kind in ADMIN_LEVELS) {
            val level = rows.asSequence().map { AreaClassifier.withInferredType(it) }
                .filter { it.location.distanceTo(at) <= reach }
                .filter { AreaClassifier.classify(it) in ADMIN_LEVELS && nameAgrees(name, it.name) }
                .minByOrNull { it.location.distanceTo(at) }
            if (level != null) return level
        }
        // Google's reply names no type for some cities (Taipei, Turin, Kuala Lumpur). The label's own class then says what the row
        // is: an untyped, non-business row of the same name, nearest the tap and inside the class reach, takes the label's kind.
        if (named.isEmpty() && kind != null) {
            val untyped = rows.asSequence()
                .filter { it.areaType.isNullOrBlank() && it.category.isNullOrBlank() && !AreaClassifier.hasBusinessEvidence(it) }
                .filter { it.location.distanceTo(at) <= reach && exactName(name, it.name) }
                .minByOrNull { it.location.distanceTo(at) }
            if (untyped != null) return untyped.copy(areaType = typeToken(kind))
        }
        // A label in its own script ("서울특별시") never spells the row's name (Google answers in the app language), so the
        // search by that name, near the label, is the identity: the nearest row of the label's kind. A Latin name must agree.
        if (named.isNotEmpty()) return named.minByOrNull { it.location.distanceTo(at) }
        // Google ranks by the query, so its first area row of the kind is the label's own, never the nearer neighbor town.
        return if (isLatin(name)) null else near.firstOrNull()
    }

    private val ADMIN_LEVELS = setOf(AreaKind.COUNTRY, AreaKind.REGION, AreaKind.CITY)

    /** A city label also takes the region-typed row of a big city that is a prefecture or province (Tokyo, Seoul). */
    private fun kindFits(label: AreaKind, row: AreaKind): Boolean = row == label || (label == AreaKind.CITY && row == AreaKind.REGION)

    /** True when [name] has a Latin letter, so a row named in the app's language can be compared with it. */
    fun isLatin(name: String): Boolean = name.any { it.isLetter() && Character.UnicodeScript.of(it.code) == Character.UnicodeScript.LATIN }
}
