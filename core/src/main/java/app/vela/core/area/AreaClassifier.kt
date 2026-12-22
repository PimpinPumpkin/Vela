package app.vela.core.area

import app.vela.core.model.Place
import app.vela.core.model.distanceTo
import java.util.Base64

object AreaClassifier {
    private val countryTokens = setOf("country")
    private val regionTokens = setOf(
        "administrative_area_level_1", "administrative_area_level_2",
        "administrative_area_level_3", "state", "province", "region",
        // The reply's own token for a US state ("Delaware, United States" decodes
        // with `us_state`): a state is a region, same as administrative_area_level_1.
        "us_state",
        // The reply's short forms for a first-level or second-level division ("Seoul" is typed `administrative_area1`, a special city that is a region).
        "administrative_area1", "administrative_area2",
    )
    private val cityTokens = setOf(
        "locality", "postal_town", "city", "town", "village", "hamlet", "municipality",
        // The reply's type for a city known by its popular name rather than a locality ("Sydney" is typed this way).
        "colloquial_city",
    )
    // Google's own types for a district inside a city (a neighborhood is an area by type, never by name).
    // "sublocality1" is the reply's own short form of sublocality_level_1 (a district such as Palermo in Buenos Aires).
    private val neighborhoodTokens = setOf("neighborhood", "sublocality", "sublocality_level_1", "sublocality1", "colloquial_area")
    private val knownTokens = countryTokens + regionTokens + cityTokens + setOf(
        "sublocality", "sublocality_level_1", "sublocality1", "neighborhood", "colloquial_area",
        "establishment", "point_of_interest", "premise", "street_address", "route",
        "political", "administrative_area_level_4", "administrative_area_level_5", "continent",
    )

    fun classify(place: Place): AreaKind =
        if (hasBusinessEvidence(place) || isPolarFacility(place)) AreaKind.OTHER else classify(place.areaType, place.category)

    /** Google types the Antarctic research stations ("Davis Station") `locality`, but nobody lives in a city
     *  south of the Antarctic Circle: a "city" there is a single facility and shows a plain place sheet. */
    fun isPolarFacility(place: Place): Boolean =
        place.location.lat < -60.0 && classify(place.areaType, place.category) == AreaKind.CITY

    fun classify(areaType: String?, category: String?): AreaKind {
        val type = normalize(areaType)
        val cat = normalize(category)
        for (token in listOf(type, cat)) {
            if (token == null) continue
            val compact = token.replace(' ', '_').replace('-', '_')
            if (compact == AreaContinents.TYPE) return AreaKind.CONTINENT
            if (compact in countryTokens) return AreaKind.COUNTRY
            if (compact in regionTokens) return AreaKind.REGION
            if (compact in cityTokens) return AreaKind.CITY
            if (compact in neighborhoodTokens) return AreaKind.NEIGHBORHOOD
            if (compact.endsWith("_province") || compact.endsWith("_prefecture")) return AreaKind.REGION // ca_province, jp_prefecture
            if (compact.contains("administrative_area_level_1")) return AreaKind.REGION
            if (compact.contains("administrative_area_level_2")) return AreaKind.REGION
            // Any other administrative division Google names (a special administrative region, a prefecture, a district level) is an area by its type.
            if (compact.startsWith("administrative_area") || compact.endsWith("_administrative_region")) return AreaKind.REGION
            if (compact == "country") return AreaKind.COUNTRY
            if (compact == "locality") return AreaKind.CITY
        }
        // Category text from Google for areas is often a plain word.
        val catText = category?.trim()?.lowercase().orEmpty()
        return when (catText) {
            "country" -> AreaKind.COUNTRY
            "continent" -> AreaKind.CONTINENT
            "state", "province", "region", "county" -> AreaKind.REGION
            "city", "town", "village", "locality" -> AreaKind.CITY
            "neighborhood", "neighbourhood" -> AreaKind.NEIGHBORHOOD
            else -> AreaKind.OTHER
        }
    }

    fun isArea(place: Place): Boolean = classify(place) != AreaKind.OTHER

    /** Area content loaded for [loadedFor] may be drawn on [place] only when [place] is an area and the content is its own. */
    fun ownsAreaContent(place: Place, loadedFor: String?): Boolean = loadedFor == place.id && isArea(place)

    /** The area type a place with no category and no type still names (exact country / state /
     *  province name, subtitle fitting), else null. A listing with a category never gets one. */
    fun inferredType(place: Place): String? =
        if (place.category.isNullOrBlank() && place.areaType.isNullOrBlank() && !hasBusinessEvidence(place) &&
            !(place.rating != null && (place.reviewCount ?: 0) > 0)
        ) osmType(place) ?: AreaContinents.typeOf(place.name) ?: AreaNames.typeOf(place.name, place.address) else null

    /** The type of an OpenStreetMap search hit, by the geocoder's own word for it. */
    private fun osmType(place: Place): String? = place.osmKind?.takeIf { it.key == "place" || it.key == "boundary" }?.let {
        when (it.type) {
            "country" -> "country"
            "state" -> "administrative_area_level_1"
            "county" -> "administrative_area_level_2"
            "city" -> "locality"
            "district", "locality" -> "neighborhood"
            else -> null
        }
    }

    /** [place] with the inferred area type filled in when Google gave none. */
    fun withInferredType(place: Place): Place = inferredType(place)?.let { place.copy(areaType = it) } ?: place

    /** Search results for [query]: when the query is exactly an area's name and an area hit is in the
     *  list behind a business, the area leads ("Germany" never opens a shop named Germany). Any other
     *  query ("Germany restaurant") and any list that already leads with the area are returned as is. */
    fun areaFirst(query: String, places: List<Place>): List<Place> {
        val q = AreaNames.norm(query)
        if (q.isEmpty() || places.size < 2) return places
        val full = places.map { withInferredType(it) }
        val i = full.indexOfFirst { isArea(it) && AreaNames.norm(it.name) == q }
        if (i <= 0 || (isArea(places[0]) && AreaNames.norm(places[0].name) == q)) return places
        return listOf(full[i]) + places.filterIndexed { idx, _ -> idx != i }
    }

    /** True when details that just arrived ([category], [hours]) describe a business while [sel] is an
     *  area: a details search by the name "Germany" can answer with a shop of that name, and merging it
     *  would put its address and hours on the country. */
    fun rejectsDetails(sel: Place, category: String?, hours: List<String>): Boolean =
        isArea(sel) && (hours.isNotEmpty() || (!category.isNullOrBlank() && classify(null, category) == AreaKind.OTHER))

    /** Decode the base64 marker at place node [209] and return the first known type token. */
    fun decodePlaceType(raw: String?): String? {
        val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        // Already a plain token.
        if (text.lowercase() in knownTokens) return text.lowercase()
        val decoded = runCatching {
            // The reply may use the URL-safe alphabet ("-" and "_"): the MIME decoder would drop them.
            val std = text.replace('-', '+').replace('_', '/')
            val padded = std + "=".repeat((4 - std.length % 4) % 4)
            String(Base64.getMimeDecoder().decode(padded), Charsets.ISO_8859_1)
        }.getOrNull() ?: return null
        // The reply leads with the place's own display line ("Davis, CA", or for a business the
        // locality line, "Shinjuku City, Tokyo"): it is text, never a type, so it is skipped.
        val lower = leadingNameSkipped(decoded).lowercase()
        // Area tokens win over generic ones (locality+political -> locality); match on
        // identifier boundaries so "state" in "real_estate_agency" does not hit. Plain English
        // words ("city", "town", "state") are never read out of a blob: Google's tokens for those
        // are locality, postal_town and the administrative levels, and the words show up in names.
        val prio = (countryTokens + regionTokens + cityTokens).filter { it in blobTokens }.sortedByDescending { it.length } +
            (knownTokens - countryTokens - regionTokens - cityTokens).sortedByDescending { it.length }
        val hit = prio.firstOrNull { token ->
            Regex("(?<![a-z0-9_])" + Regex.escape(token) + "(?![a-z0-9_])").containsMatchIn(lower)
        }
        // A province or prefecture ("ca_province" for Ontario, "jp_prefecture" for Tokyo) is a region.
        val sub = if (hit == null || hit !in blobTokens) PROVINCE.find(lower)?.value else null
        return sub ?: hit
    }

    private val PROVINCE = Regex("(?<![a-z0-9_])[a-z]{2}_(?:province|prefecture)(?![a-z0-9_])")

    // Area tokens that may be read out of a decoded blob: the identifier forms Google emits.
    private val blobTokens = setOf(
        "country", "locality", "postal_town", "us_state", "continent", "colloquial_city",
        "administrative_area_level_1", "administrative_area_level_2", "administrative_area_level_3",
        "administrative_area1", "administrative_area2",
    )

    /** [decoded] without its leading length-prefixed string field (tag 0x0a), when it has one. */
    private fun leadingNameSkipped(decoded: String): String {
        if (decoded.length < 2 || decoded[0].code != 0x0a) return decoded
        val len = decoded[1].code
        if (len >= 0x80 || 2 + len > decoded.length) return decoded
        return decoded.substring(2 + len)
    }

    /** True when [place] carries what only a business has, whatever type token it came with: weekly
     *  opening hours, or a business category together with a street address (a house number). */
    fun hasBusinessEvidence(place: Place): Boolean =
        place.hours.isNotEmpty() ||
            (!place.category.isNullOrBlank() && classify(null, place.category) == AreaKind.OTHER &&
                place.address?.any { it.isDigit() } == true)

    private fun normalize(value: String?): String? =
        value?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
}
