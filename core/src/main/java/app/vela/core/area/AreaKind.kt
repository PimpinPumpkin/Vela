package app.vela.core.area

import app.vela.core.model.Place

enum class AreaKind { NEIGHBORHOOD, CITY, REGION, COUNTRY, CONTINENT, OTHER }

/**
 * Classifies a [Place] as a neighborhood, city, region, country, continent, or ordinary place
 * so [app.vela.core.safety.SafetyArea] and the place sheet show area-wide crime figures on area
 * sheets instead of a single street pin inside the area.
 */
object AreaClassifier {
    private val countryTokens = setOf("country")
    private val regionTokens = setOf(
        "administrative_area_level_1", "administrative_area_level_2",
        "administrative_area_level_3", "state", "province", "region",
        "us_state", "administrative_area1", "administrative_area2",
    )
    private val cityTokens = setOf(
        "locality", "postal_town", "city", "town", "village", "hamlet", "municipality",
        "colloquial_city",
    )
    private val neighborhoodTokens = setOf(
        "neighborhood", "sublocality", "sublocality_level_1", "sublocality1", "colloquial_area",
    )

    fun classify(place: Place): AreaKind =
        if (hasBusinessEvidence(place) || isPolarFacility(place)) AreaKind.OTHER
        else classify(place.placeType, place.category)

    fun isPolarFacility(place: Place): Boolean =
        place.location.lat < -60.0 && classify(place.placeType, place.category) == AreaKind.CITY

    fun classify(placeType: String?, category: String?): AreaKind {
        val type = normalize(placeType)
        val cat = normalize(category)
        for (token in listOf(type, cat)) {
            if (token == null) continue
            val compact = token.replace(' ', '_').replace('-', '_')
            if (compact == "continent") return AreaKind.CONTINENT
            if (compact in countryTokens) return AreaKind.COUNTRY
            if (compact in regionTokens) return AreaKind.REGION
            if (compact in cityTokens) return AreaKind.CITY
            if (compact in neighborhoodTokens) return AreaKind.NEIGHBORHOOD
            if (compact.endsWith("_province") || compact.endsWith("_prefecture")) return AreaKind.REGION
            if (compact.contains("administrative_area_level_1")) return AreaKind.REGION
            if (compact.contains("administrative_area_level_2")) return AreaKind.REGION
            if (compact.startsWith("administrative_area") || compact.endsWith("_administrative_region")) return AreaKind.REGION
            if (compact == "country") return AreaKind.COUNTRY
            if (compact == "locality") return AreaKind.CITY
        }
        return when (category?.trim()?.lowercase().orEmpty()) {
            "country" -> AreaKind.COUNTRY
            "continent" -> AreaKind.CONTINENT
            "state", "province", "region", "county" -> AreaKind.REGION
            "city", "town", "village", "locality" -> AreaKind.CITY
            "neighborhood", "neighbourhood" -> AreaKind.NEIGHBORHOOD
            else -> AreaKind.OTHER
        }
    }

    fun hasBusinessEvidence(place: Place): Boolean =
        place.hours.isNotEmpty() ||
            (!place.category.isNullOrBlank() && classify(null, place.category) == AreaKind.OTHER &&
                place.address?.any { it.isDigit() } == true)

    private fun normalize(value: String?): String? =
        value?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
}
