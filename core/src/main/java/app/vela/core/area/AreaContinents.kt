package app.vela.core.area

/**
 * The seven continents as areas. A continent is an area (no pin, no drive time, no Start), classified by Google's own type or
 * category ("continent" / "Continent") first; the exact name only fills the gap when Google gave neither.
 */
object AreaContinents {
    const val TYPE = "continent"

    private val names = setOf("europe", "asia", "africa", "north america", "south america", "antarctica", "oceania")

    fun isContinentName(name: String?): Boolean = name != null && AreaNames.norm(name) in names

    /** The first of [rows] when it is the continent, country or city [query] names exactly (Google's own type or the exact name):
     *  a typed and submitted "Asia" or "Lisbon" opens that area's sheet, not a list of businesses with the word in the name. */
    fun exactLead(query: String, rows: List<app.vela.core.model.Place>): app.vela.core.model.Place? {
        val top = rows.firstOrNull() ?: return null
        val named = AreaNames.norm(top.name) == AreaNames.norm(query)
        return top.takeIf {
            named && AreaClassifier.classify(AreaClassifier.withInferredType(it)).let { k -> k == AreaKind.CONTINENT || k == AreaKind.COUNTRY || k == AreaKind.CITY }
        }
    }

    /** "continent" for an exact continent name, else null: Google's reply with no type and no category. */
    fun typeOf(name: String?): String? = if (isContinentName(name)) TYPE else null
}
