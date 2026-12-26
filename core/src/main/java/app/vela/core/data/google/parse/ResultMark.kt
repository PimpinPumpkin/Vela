package app.vela.core.data.google.parse

import app.vela.core.data.google.arr
import app.vela.core.data.google.at
import app.vela.core.data.google.int
import app.vela.core.data.google.str
import kotlinx.serialization.json.JsonElement

/**
 * The sign Google's own map draws for a search result, read out of its entry in the reply: the type in `[1][88]` (`[1]` its name,
 * `[4][2]` the number of its pin, 188 for the plain dot). A practice that is a doctor's has a house with a cross on the map, a clinic
 * a plain dot, though both are "health" by their category (SPEC 5.6).
 */
object ResultMark {
    /** `SearchResult.TYPE_*` to the sign of the pin (`PoiIcons`). */
    private const val TYPES = "AIRPORT airport CAFE cafe CHURCH church COFFEE cafe CONVENIENCE_STORE storefront DOCTOR doctor ELECTRIC_VEHICLE_CHARGING_STATION ev " +
        "EVENT_VENUE venue FIRE emergency FOOD_AND_DRINK food GAS_STATION fuel HISTORICAL castle HOSPITAL health LODGING lodging MUSEUM museum PARK park PEAK mountain " +
        "RESTAURANT food SCHOOL edu SHOPPING shop SHOPPING_CENTER shop SPORTING_GOODS shop STADIUM stadium TOURIST_DESTINATION culture"
    private val signs: Map<String, String> = TYPES.split(' ').chunked(2).associate { (type, sign) -> type to sign }
    private const val PLAIN_PIN = 188

    /** Every sign a reply can name; the app draws each (test). "transit": a station or stop, which has a type and no number. */
    val allSigns: Set<String> = signs.values.toSet() + "transit" + "default"

    /** The sign of the pin; null when the reply names none, or a kind nobody has met. */
    fun icon(entry: JsonElement): String? {
        val mark = entry.at(1, 88)
        val kind = mark.at(1).str().orEmpty().removePrefix("SearchResult.TYPE_")
        return signs[kind] ?: when {
            kind.endsWith("_STATION") || kind.endsWith("_STOP") -> "transit"
            kind.endsWith("_RESTAURANT") -> "food"
            mark.at(4, 2).int() == PLAIN_PIN -> "default"
            else -> null
        }
    }

    /** What stands under the name on the map: a review's words in their quotation marks (`[1][142]`), or a hotel's class
     *  ("3-star hotel", `[1][64][3]`). */
    fun note(entry: JsonElement): String? =
        (entry.at(1, 142, 1, 0, 1, 0, 0).str() ?: entry.at(1, 64, 3).str())?.replace(BREAKS, " ")?.takeIf { it.isNotBlank() }
    private val BREAKS = Regex("[\\n\\r\\t]")

    /** Start and end of the words of [note] that answer the search, which Google writes bolder; empty for none. */
    fun noteBold(entry: JsonElement): List<Int> {
        val at = entry.at(1, 142, 1, 0, 1, 0, 1, 0).arr() ?: return emptyList()
        return listOfNotNull(at.at(0).int(), at.at(1).int()).takeIf { it.size == 2 && it[0] in 0 until it[1] }.orEmpty()
    }
}
