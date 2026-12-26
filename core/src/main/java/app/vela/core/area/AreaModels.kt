package app.vela.core.area

import app.vela.core.model.Place
import kotlinx.serialization.Serializable

enum class AreaKind { NEIGHBORHOOD, CITY, REGION, COUNTRY, CONTINENT, OTHER }

enum class WeatherIconKind { SUNNY, PARTLY_CLOUDY, CLOUDY, RAIN, SNOW }

enum class ClimateSource { SEARCH, OPEN_METEO, NASA_POWER }

@Serializable
data class MonthlyClimate(
    val month: Int,
    val monthLabel: String,
    val highC: Double,
    val lowC: Double,
    val rainMm: Double? = null,
    val rainyDays: Int? = null,
    val popularity: Int? = null,
    /** Average water temperature, Celsius; null when the area has no water reading. */
    val waterC: Double? = null,
    val icon: WeatherIconKind = WeatherIconKind.CLOUDY,
)

@Serializable
data class ClimateTable(
    val rows: List<MonthlyClimate>,
    val source: ClimateSource,
    /** Years the water column averages ("2023-2025", see WaterClimate.years); null = no water column. */
    val waterCaption: String? = null,
    /** Months (1..12) Google calls peak and off season; empty when the source carries none (the Search widget never does). */
    val peakMonths: List<Int> = emptyList(),
    val offMonths: List<Int> = emptyList(),
    /** Where the figures were read when it is not the area itself ("Brussels" for a country sheet, whose table is its capital's). */
    val note: String? = null,
)

/**
 * "Jul to Oct" for the months of a season line, the way Google writes it: each run of consecutive months (wrapping the year end)
 * is "Start to End" joined by an en dash, a lone month is its name, and the pieces run in calendar order of their first month ("Oct, Dec to Feb").
 */
object AreaSeasons {
    fun range(months: List<Int>): String? {
        val set = months.filter { it in 1..12 }.toSortedSet()
        if (set.isEmpty()) return null
        if (set.size == 12) return null
        val label = { m: Int -> ClimateOrder.labelFor(m) }
        val starts = set.filter { ((it + 10) % 12 + 1) !in set }
        val pieces = starts.map { start ->
            var end = start
            while (end % 12 + 1 in set) end = end % 12 + 1
            if (end == start) label(start) else "${label(start)}\u2013${label(end)}"
        }
        return pieces.joinToString(", ")
    }
}

@Serializable
data class AreaDescription(
    val text: String,
    val sourceLabel: String? = null,
    val sourceUrl: String? = null,
)

data class HotelOffer(
    val place: Place,
    val priceText: String? = null,
    val priceAmount: Double? = null,
    val priceCurrency: String? = null,
    val starClass: String? = null,
    val starCount: Int? = null,
    val checkIn: String? = null,
    val checkOut: String? = null,
) {
    val name: String get() = place.name
    val rating: Double? get() = place.rating
    val reviewCount: Int? get() = place.reviewCount
    val photoUrl: String? get() = place.photoUrls.firstOrNull()
}

/** The weather now at [placeName], a country's capital, or at the area itself when that is null. */
data class AreaNow(val tempC: Double, val code: Int, val cloudCover: Int?, val isDay: Boolean, val placeName: String? = null)

data class AreaSheetData(
    val place: Place,
    val kind: AreaKind,
    val regionLine: String? = null,
    /** Region under the sheet title ("British Columbia"); null for a country. */
    val headerSubtitle: String? = null,
    val description: AreaDescription? = null,
    val climate: ClimateTable? = null,
    val hotels: List<HotelOffer> = emptyList(),
    val attractions: List<Place> = emptyList(),
    /** True for a place Google types as a region (Tokyo's prefecture) whose own travel page resolved: it shows the city card. */
    val travelCity: Boolean = false,
    val now: AreaNow? = null,
)

enum class AreaSection { DESCRIPTION, CLIMATE, HOTELS, ATTRACTIONS, REGION }

object AreaSheetPolicy {
    fun sections(data: AreaSheetData): List<AreaSection> {
        val out = mutableListOf<AreaSection>()
        if (!data.description?.text.isNullOrBlank()) out += AreaSection.DESCRIPTION
        // Google's neighborhood sheet has no weather and no region row: description, hotels, attractions only.
        val hood = data.kind == AreaKind.NEIGHBORHOOD
        // "When to visit" is a city card (Google's Search has no month table for a country or a state).
        if ((data.kind == AreaKind.CITY || data.travelCity || data.climate?.source == ClimateSource.NASA_POWER) && data.climate != null && data.climate.rows.size == 12) out += AreaSection.CLIMATE
        if (data.hotels.isNotEmpty()) out += AreaSection.HOTELS
        if (data.attractions.isNotEmpty()) out += AreaSection.ATTRACTIONS
        if (!hood && !data.regionLine.isNullOrBlank()) out += AreaSection.REGION
        return out
    }

    fun hasSection(data: AreaSheetData, section: AreaSection): Boolean = section in sections(data)
}
