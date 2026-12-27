package app.vela.core.area

import app.vela.core.model.Place

object AreaSheetBuilder {
    fun build(
        place: Place,
        searchClimate: ClimateTable? = null,
        openMeteoClimate: ClimateTable? = null,
        hotels: List<Place> = emptyList(),
        attractions: List<Place> = emptyList(),
        currentMonth: Int,
        waterByMonth: Map<Int, Double>? = null,
        waterYear: Int = 0,
        travel: TravelSeasons? = null,
        now: AreaNow? = null,
    ): AreaSheetData {
        val safeUrl = place.descriptionSourceUrl?.trim()?.ifBlank { null }
            ?.takeIf { it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true) }
        val description = place.editorialSummary?.trim()?.takeIf { it.isNotEmpty() }?.let { text ->
            AreaDescription(
                text = text,
                sourceLabel = place.descriptionSourceLabel,
                sourceUrl = safeUrl,
            )
        }
        val chosen = ClimatePolicy.choose(searchClimate, openMeteoClimate)
        val climate = if (chosen != null && chosen.rows.size == 12) {
            WaterClimate.applyTo(chosen.copy(rows = ClimateOrder.startingAt(chosen.rows, currentMonth)), waterByMonth, waterYear)
        } else chosen
        val seasoned = if (climate != null && climate.rows.size == 12 && travel != null) {
            climate.copy(
                rows = climate.rows.map { it.copy(popularity = travel.popularity[it.month]) },
                peakMonths = travel.peakMonths, offMonths = travel.offMonths,
            )
        } else climate
        return AreaSheetData(
            place = place,
            kind = AreaClassifier.classify(place),
            regionLine = AreaText.regionLineFor(place),
            headerSubtitle = AreaText.headerSubtitle(place, AreaClassifier.classify(place)),
            description = description,
            climate = seasoned,
            hotels = HotelParser.offers(hotels),
            attractions = AttractionRanking.rank(attractions),
            travelCity = travel != null && AreaClassifier.classify(place) == AreaKind.REGION,
            now = now,
        )
    }
}
