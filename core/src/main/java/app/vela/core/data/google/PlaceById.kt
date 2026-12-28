package app.vela.core.data.google

import app.vela.core.gtiles.GTileRequest
import app.vela.core.model.LatLng
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/**
 * One place by Google's id, in one request: `/maps/preview/place`, what the web map asks when a pin is clicked. Its reply holds the same place record as a
 * focused search, at [6], so it is handed to the search parsers in a search reply's frame. The template is a bundle field (`placeByIdPb`); its last number is the
 * map tiles' format number ([GTileRequest.format]).
 */
object PlaceById {
    private val ID = Regex("0x[0-9a-fA-F]+:0x[0-9a-fA-F]+")

    /** [template] filled in, not yet encoded, or null for an id of another form. */
    fun pb(template: String, featureId: String, at: LatLng): String? = if (!ID.matches(featureId)) null else template
        .replace("{SPAN}", RequestShape.span(5_000.0)).replace("{LNG}", at.lng.toString()).replace("{LAT}", at.lat.toString())
        .replace("{W}", BrowserViewport.width.toString()).replace("{H}", BrowserViewport.height.toString())
        .replace("{FORMAT}", GTileRequest.format.toString()).replace("{FID}", featureId)

    /** The reply as a search that found exactly this place (`[["", [[null x 14, record]]]]`), or null when it holds no record. */
    fun asSearchReply(reply: JsonElement): JsonElement? {
        val record = reply.at(6) as? JsonArray ?: return null
        val slot = JsonArray(ArrayList<JsonElement>().apply { repeat(14) { add(JsonNull) }; add(record) }) // one element: the record is a list itself
        return JsonArray(listOf(JsonArray(listOf(JsonPrimitive(""), JsonArray(listOf(slot))))))
    }
}
