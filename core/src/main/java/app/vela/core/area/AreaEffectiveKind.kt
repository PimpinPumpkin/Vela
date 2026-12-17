package app.vela.core.area

/**
 * The kind an area sheet's city-only sections follow. Google types a big city as a region when the city is also a prefecture or
 * province (Tokyo, Seoul), so its own travel page is the proof that the sheet is a city sheet: [AreaSheetData.travelCity].
 * "Where to stay" and the Safety row read this kind, never the raw one, or those cities lose both.
 */
object AreaEffectiveKind {
    fun of(kind: AreaKind, travelCity: Boolean): AreaKind =
        if (kind == AreaKind.REGION && travelCity) AreaKind.CITY else kind

    /** "Where to stay" belongs to a city or neighborhood sheet (owner 2026-11-30), never a country, region or continent. */
    fun hasHotels(kind: AreaKind): Boolean = kind == AreaKind.CITY || kind == AreaKind.NEIGHBORHOOD

    /** The Safety entry sits on every area sheet that can have figures; a continent has none, so it never asks. */
    fun hasSafety(kind: AreaKind): Boolean = kind != AreaKind.CONTINENT && kind != AreaKind.OTHER
}
