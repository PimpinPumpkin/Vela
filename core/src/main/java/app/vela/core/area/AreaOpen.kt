package app.vela.core.area

import app.vela.core.model.Place

/** Reads a place that arrived with no area type (a suggestion, a recent place, an OpenStreetMap boundary) as the area it names. */
object AreaOpen {
    private val ADMIN_WORDS = setOf("administrative", "boundary", "political", "country", "state", "province", "region", "territory")

    /**
     * [p] typed as the country, region or city it names, or null when it already is an area, is a business, or names none.
     * A country or state is read by its exact name and the line under it ([AreaNames.typeOf]), a continent by its name, and a
     * city by a line that is only a region or a country ("France").
     */
    fun typed(p: Place): Place? {
        if (AreaClassifier.isArea(p) || AreaClassifier.hasBusinessEvidence(p) || p.rating != null || !p.areaType.isNullOrBlank()) return null
        if (p.id.startsWith("pin:")) return null
        val cat = p.category?.trim()?.lowercase()
        if (!cat.isNullOrBlank() && cat !in ADMIN_WORDS) return null
        val bare = if (cat.isNullOrBlank()) p else p.copy(category = null)
        val type = AreaClassifier.inferredType(bare) ?: AreaNames.typeOf(p.name, p.address)
            ?: "locality".takeIf { cat.isNullOrBlank() && AreaSuggest.isCityRow(bare) } ?: return null
        return p.copy(areaType = type)
    }
}
