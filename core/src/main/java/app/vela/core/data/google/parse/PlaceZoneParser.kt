package app.vela.core.data.google.parse

import app.vela.core.config.Calibration
import app.vela.core.data.google.at
import app.vela.core.data.google.dbl
import app.vela.core.data.google.str
import app.vela.core.util.PlaceZone
import app.vela.core.util.PlaceZones
import kotlinx.serialization.json.JsonElement

/**
 * Reads the place's own time zone out of a search reply into [PlaceZones]: the IANA id on every result's
 * place node (`[1][30]`, "Europe/London") and, on a focused result, the zone's rules block at the reply root
 * (`[0][5][1][0]`, see [PlaceZone.fromBlock]). Paths come from the calibration `zone` / `zoneRules` keys when
 * a remote file sets them.
 */
internal object PlaceZoneParser {
    private val ZONE = listOf(1, 30)
    private val RULES = listOf(0, 5, 1, 0)

    fun learn(root: JsonElement, entries: List<JsonElement>, paths: Map<String, List<Int>>) {
        val zonePath = (paths["zone"] ?: ZONE).toIntArray()
        val fidPath = (paths["featureId"] ?: Calibration.DEFAULT_PATHS["featureId"])?.toIntArray()
        val latPath = (paths["lat"] ?: Calibration.DEFAULT_PATHS["lat"])?.toIntArray()
        val lngPath = (paths["lng"] ?: Calibration.DEFAULT_PATHS["lng"])?.toIntArray()
        for (e in entries) {
            val zone = e.at(*zonePath).str() ?: continue
            PlaceZones.learn(
                featureId = fidPath?.let { e.at(*it).str() },
                lat = latPath?.let { e.at(*it).dbl() },
                lng = lngPath?.let { e.at(*it).dbl() },
                zoneId = zone,
            )
        }
        PlaceZone.fromBlock(root.at(*(paths["zoneRules"] ?: RULES).toIntArray()))?.let { PlaceZones.learnRules(it) }
    }
}
