package app.vela.core.area

import app.vela.core.model.Place

/** Which suggestion rows are a city, region or country and not a business that carries its name. */
object AreaSuggest {
    /** The first of [rows] that is a city or a country named exactly [typed]: what a text sent with Enter means when the search
     *  itself lists only businesses with that word in their name. */
    fun typedAreaRow(typed: String, rows: List<Place>): Place? {
        val q = AreaNames.norm(typed)
        if (q.isEmpty()) return null
        return rows.firstOrNull { p ->
            AreaNames.norm(p.name.substringBefore(',')) == q && p.hours.isEmpty() && p.category.isNullOrBlank() &&
                (isCityRow(p) || AreaClassifier.classify(AreaClassifier.withInferredType(p)) == AreaKind.COUNTRY)
        }
    }

    /** A city or town: Google's own type, or a row with no type and no category whose second line is only a region or a
     *  country ("CA", "ON, Canada", "France"). A listing with hours, a category or a street address is never one. */
    fun isCityRow(p: Place): Boolean {
        if (AreaClassifier.classify(AreaClassifier.withInferredType(p)) == AreaKind.CITY) return true
        if (!p.category.isNullOrBlank() || !p.areaType.isNullOrBlank() || p.hours.isNotEmpty()) return false
        if (AreaNames.typeOf(p.name, p.address) != null) return false // the country or the region itself
        val parts = p.address.orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.isEmpty() || parts.size > 2) return false
        return CODE.matches(parts[0]) || AreaNames.isCountry(parts[0]) || AreaNames.isRegion(parts[0])
    }

    private val CODE = Regex("^[A-Z]{2,3}$")
}
