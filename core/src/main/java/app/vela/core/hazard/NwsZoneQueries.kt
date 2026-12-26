package app.vela.core.hazard

import java.net.URLEncoder
import java.util.Locale

/**
 * Builds the batched zone-outline queries against the weather.gov map service (the service the NWS site draws its own
 * alert map from): layer 8 public forecast zones, 9 fire zones, 2 counties, 5 / 6 / 10 coastal, offshore and high-seas
 * marine zones. One request holds up to [ZONE_BATCH] zones, so a US-wide alert day costs a handful of requests where
 * api.weather.gov would take one 70 KB request per zone. Pure text; the client runs the queries.
 */
object NwsZoneQueries {
    const val ZONE_BATCH = 80

    /** A county costs about 55 bytes of query text, so fewer per request keeps the URL short. */
    const val COUNTY_BATCH = 40

    /** First two letters of the marine zone codes (Atlantic, Gulf, Great Lakes, Pacific, Alaska and Hawaii waters). */
    private val MARINE = setOf("AM", "AN", "GM", "LC", "LE", "LH", "LM", "LO", "LS", "PH", "PK", "PM", "PS", "PZ", "SL")

    private val CODE = Regex("[A-Z]{2}[ZC][0-9]{3}")

    /** One request: the layer, the encoded query string, and how a returned feature's properties map back to a zone key. */
    class Query(val layer: Int, val query: String, val keyOf: (Map<String, String>) -> String?)

    fun plan(zones: List<String>): List<Query> {
        val land = LinkedHashSet<String>()
        val fire = LinkedHashSet<String>()
        val county = LinkedHashSet<String>()
        val marine = LinkedHashSet<String>()
        for (raw in zones) {
            val key = HazardPolicy.zoneKey(raw)
            val kind = key.substringBefore('/')
            val code = key.substringAfter('/').uppercase(Locale.US)
            if (!CODE.matches(code)) continue
            when {
                kind == "county" || code[2] == 'C' -> county.add(code)
                kind == "fire" -> fire.add(code)
                code.substring(0, 2) in MARINE -> marine.add(code)
                else -> land.add(code)
            }
        }
        val out = ArrayList<Query>()
        for (chunk in land.chunked(ZONE_BATCH)) out.add(zoneQuery(8, chunk, "forecast"))
        for (chunk in fire.chunked(ZONE_BATCH)) out.add(zoneQuery(9, chunk, "fire"))
        for (chunk in marine.chunked(ZONE_BATCH)) {
            for (layer in intArrayOf(5, 6, 10)) out.add(idQuery(layer, chunk))
        }
        for (chunk in county.chunked(COUNTY_BATCH)) out.add(countyQuery(chunk))
        return out
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun base(where: String, fields: String) =
        "where=${enc(where)}&outFields=${enc(fields)}&f=geojson&returnGeometry=true&outSR=4326&maxAllowableOffset=0.01&geometryPrecision=3"

    /** Layers 8 and 9 hold "CA006" (state + zone, no Z) in `state_zone`. */
    private fun zoneQuery(layer: Int, codes: List<String>, kind: String): Query {
        val list = codes.joinToString(",") { "'" + it.substring(0, 2) + it.substring(3) + "'" }
        return Query(layer, base("state_zone IN ($list)", "state_zone")) { p ->
            val sz = p["state_zone"]?.uppercase(Locale.US)?.takeIf { it.length == 5 } ?: return@Query null
            kind + "/" + sz.substring(0, 2) + "Z" + sz.substring(2)
        }
    }

    /** Marine layers hold the full code in `id`. A marine zone is a "forecast" zone in the alert's own links. */
    private fun idQuery(layer: Int, codes: List<String>): Query {
        val list = codes.joinToString(",") { "'$it'" }
        return Query(layer, base("id IN ($list)", "id")) { p ->
            p["id"]?.uppercase(Locale.US)?.takeIf { CODE.matches(it) }?.let { "forecast/$it" }
        }
    }

    /** County zones: state letters plus the last three digits of the FIPS code. */
    private fun countyQuery(codes: List<String>): Query {
        val where = codes.joinToString(" OR ") { "(state='${it.substring(0, 2)}' AND fips LIKE '%${it.substring(3)}')" }
        return Query(2, base(where, "state,fips")) { p ->
            val st = p["state"]?.uppercase(Locale.US)?.takeIf { it.length == 2 } ?: return@Query null
            val fips = p["fips"]?.takeIf { it.length >= 3 } ?: return@Query null
            "county/${st}C${fips.takeLast(3)}"
        }
    }
}
