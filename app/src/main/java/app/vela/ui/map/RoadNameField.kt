package app.vela.ui.map

/** Street type and its short form, replaced only as a whole word after a space. */
private val ROAD_TYPE_SHORT = listOf(
    "Street" to "St", "Avenue" to "Ave", "Road" to "Rd", "Drive" to "Dr", "Boulevard" to "Blvd",
    "Lane" to "Ln", "Court" to "Ct", "Place" to "Pl", "Crescent" to "Cres", "Parkway" to "Pkwy",
    "Highway" to "Hwy", "Circle" to "Cir", "Freeway" to "Fwy", "Expressway" to "Expy", "Trail" to "Trl",
)

private val ROAD_DIR_SHORT = listOf("North" to "N", "South" to "S", "East" to "E", "West" to "W",
    "Northeast" to "NE", "Northwest" to "NW", "Southeast" to "SE", "Southwest" to "SW")
/** After a direction these make it the street's own name ("North Ave", "West Way"). */
private val ROAD_TYPE_WORDS = ROAD_TYPE_SHORT.map { it.second } + listOf("Way", "Terrace", "Square", "Trail", "Row", "End")

/**
 * A street name with ONE street type shortened and a leading or trailing direction with it, as a style
 * expression over [name] (the label text for the "Names on the map" setting): "West Covell Boulevard" reads
 * "W Covell Blvd", "East 8th Street" "E 8th St", and "North Street" keeps its name, as
 * [app.vela.core.util.RoadNameShort] does for the bubbles and the pill. For a reader in English only: the
 * words are English.
 *
 * MapLibre has no string replace, so the word is found with `index-of`, checked to end at the end of the name
 * or at a space ("Streetsville" stays whole), and spliced out with `slice`. A type word at the END of the name
 * wins ("Sutter Avenue Court" reads "Sutter Avenue Ct"), then one followed by a space ("Main Street North"
 * reads "Main St N").
 *
 * It is ONE flat `case` over one `let`. MapLibre does not remember a `let`: every `var` evaluates its
 * expression again. Twelve nested ones, each read several times by the next, made a tree of about 10^10 nodes
 * that held the render thread for minutes. Never nest `let` in a loop.
 */
internal fun shortRoadNameJson(name: String): String {
    val b = """["var","b"]"""
    val sp = """["index-of"," ",$b]"""
    val first = """["slice",$b,0,$sp]"""
    val lead = """["match",$first,${ROAD_DIR_SHORT.joinToString(",") { (w, a) -> "\"$w\",\"$a\"" }},$first]"""
    val sb = StringBuilder()
    for (atEnd in listOf(true, false)) {
        ROAD_TYPE_SHORT.forEach { (word, abbr) ->
            val len = word.length + 1
            val ib = """["index-of"," $word",$b]"""
            val after = """["slice",$b,["+",$ib,$len],["+",$ib,${len + 1}]]"""
            sb.append("""["all",[">=",$ib,0],["==",$after,"${if (atEnd) "" else " "}"]],""")
            val rest = """["slice",$b,["+",$ib,$len]]"""
            val tail = if (atEnd) "" else ",[\"match\",$rest,${ROAD_DIR_SHORT.joinToString(",") { (w, a) -> "\" $w\",\" $a\"" }},$rest]"
            sb.append("""["concat",["case",["<",$sp,$ib],$lead,$first],["slice",$b,$sp,$ib]," $abbr"$tail],""")
        }
    }
    // No type word to shorten ("North Broadway", "East 8th St"): the leading direction alone.
    val after1 = """["slice",$b,$sp]"""
    sb.append("""["all",[">",$sp,0],["match",$first,[${ROAD_DIR_SHORT.joinToString(",") { "\"${it.first}\"" }}],true,false],""")
    sb.append("""["match",$after1,[${ROAD_TYPE_WORDS.joinToString(",") { "\" $it\"" }}],false,true]],["concat",$lead,$after1],""")
    return """["let","b",$name,["case",$sb$b]]"""
}
