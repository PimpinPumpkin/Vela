package app.vela.core.area

/**
 * The kind an area sheet's city-only sections follow. Google types a big city as a region when the city is also a prefecture or
 * province (Tokyo, Seoul), so its own travel page is the proof that the sheet is a city sheet: [AreaSheetData.travelCity].
 * "Where to stay" reads this kind, never the raw one, or those cities lose it.
 */
object AreaEffectiveKind {
    fun of(kind: AreaKind, travelCity: Boolean): AreaKind =
        if (kind == AreaKind.REGION && travelCity) AreaKind.CITY else kind

    /** "Where to stay" belongs to a city or neighborhood sheet , never a country, region or continent. */
    fun hasHotels(kind: AreaKind): Boolean = kind == AreaKind.CITY || kind == AreaKind.NEIGHBORHOOD

}
