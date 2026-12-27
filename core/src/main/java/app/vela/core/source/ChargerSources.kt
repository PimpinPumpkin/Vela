package app.vela.core.source

import app.vela.core.data.LowDataMode
import app.vela.core.model.Place
import app.vela.core.model.distanceTo
import app.vela.core.source.SourceText.at
import app.vela.core.source.SourceText.number
import app.vela.core.source.SourceText.rows
import app.vela.core.source.SourceText.text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray

/** ChargePoint's map: its own posts and its roaming partners'. */
internal object ChargerDefaults {
    val ALL = mapOf(
        "chargepoint" to mapOf(
            "breaker" to "CHARGEPOINT", "label" to "ChargePoint", "hosts" to "mc.chargepoint.com", "boxes" to "18,-170,72,-52;43,-5,55,18", "digits" to "3", "reach" to "0.004", "meters" to "60",
            "kinds" to "charging station,charging point,ev charg,charger,ladestation,ladesäule,borne de recharge,station de recharge,stazione di ricarica,laadpaal,laadstation",
            "url" to "https://mc.chargepoint.com/map-prod/v2?%7B%22station_list%22%3A%7B%22screen_width%22%3A800%2C%22screen_height%22%3A800%2C%22ne_lat%22%3A{N}%2C%22ne_lon%22%3A{E}%2C%22sw_lat%22%3A{S}%2C%22sw_lon%22%3A{W}" +
                "%2C%22page_size%22%3A50%2C%22page_offset%22%3A%22%22%2C%22sort_by%22%3A%22distance%22%2C%22include_map_bound%22%3Atrue%7D%7D",
            "mark" to "\"station_list\"", "rows" to "station_list.stations", "lat" to "lat", "lng" to "lon", "address" to "address1", "network" to "network_display_name", "name" to "name1",
            "ports" to "ports", "state" to "status_v2", "free" to "available", "taken" to "in_use", "kw" to "available_power", "kind" to "port_type", "kinds2" to "3=J1772", "level" to "display_level",
        ),
    )
}

/** Plugs of one kind at a station: [free] of [known] when [ChargerNow.live], or [known] total plugs (0 when only presence is tagged) when static. */
data class ChargerPlugs(val plug: String, val kw: Double, val free: Int, val known: Int)

class ChargerNow(val label: String, val plugs: List<ChargerPlugs>, val atMs: Long, val live: Boolean = true)

/** Whether [place]'s category is an EV charging station. */
internal fun LiveSources.isChargerPlace(place: Place): Boolean =
    rules("chargepoint").list("kinds").any { place.category?.contains(it, ignoreCase = true) == true }

/** Whether [place] is a charging station that may be asked about: nothing is sent. */
fun LiveSources.hasCharger(place: Place, enabled: (String) -> Boolean): Boolean =
    serves("chargepoint", place.location, enabled) && isChargerPlace(place)

/** The plugs of the charging station [place]: live availability from ChargePoint when known, else static plug types and power from OpenStreetMap. */
suspend fun LiveSources.charger(place: Place, enabled: (String) -> Boolean): ChargerNow? = withContext(Dispatchers.IO) {
    if (LowDataMode.enabled || !isChargerPlace(place)) return@withContext null
    if (serves("chargepoint", place.location, enabled)) {
        ask("chargepoint", place.category) {
            val r = rules
            reply(url("url", place.location), KEEP_MS) { body, at ->
                val top = SourceText.json(body)
                if (top.at("station_list") == null) return@reply null
                val near = (top.at(r.text("rows")) as? JsonArray).orEmpty().mapNotNull { s -> LiveText.point(s, r)?.distanceTo(place.location)?.let { s to it } }
                    .filter { it.second <= r.number("meters", 60L) }.sortedBy { it.second }
                // At this street and number, or this company's post on this spot; then every post the company has at that address.
                val mine = near.firstOrNull { (s, _) ->
                    PlaceMatcher.sameStreet(place.address, s.text(r.text("address"))) || listOf(s.text(r.text("network"))?.substringBefore(" Network"), s.text(r.text("name"))).any {
                        it != null && PlaceMatcher.normalizeName(it).let { n -> n.length > 3 && n in PlaceMatcher.normalizeName(place.name) }
                    }
                }?.first
                val posts = near.map { it.first }.filter { mine != null && it.text(r.text("address")) == mine.text(r.text("address")) && it.text(r.text("network")) == mine.text(r.text("network")) }
                val plugs = posts.flatMap { s ->
                    s.rows(r.text("ports")).map { p ->
                        val kind = LiveText.plain(p, r.text("kind"))
                        val plug = r.list("kinds2").firstOrNull { it.substringBefore('=') == kind }?.substringAfter('=') ?: s.text(r.text("level")) ?: "AC"
                        (plug to (p.number(r.text("kw")) ?: 0.0)) to p.text(r.text("state"))
                    }
                }.groupBy({ it.first }, { it.second }).mapNotNull { (plug, states) ->
                    val known = states.filter { it == r.text("free") || it == r.text("taken") }
                    if (known.isEmpty()) null else ChargerPlugs(plug.first, plug.second, known.count { it == r.text("free") }, known.size)
                }
                listOf(ChargerNow(r.text("label"), plugs, at).takeIf { plugs.isNotEmpty() && now() - at < FRESH_MS })
            }?.first()
        }?.let { return@withContext it }
    }
    osmChargers(place)
}

private const val KEEP_MS = 55_000L
private const val FRESH_MS = 600_000L
