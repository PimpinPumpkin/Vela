package app.vela.ui.map

import org.json.JSONObject

/**
 * County names the basemap tiles do not carry (SPEC 6.3, Names): `assets/county_labels.json`, the label points of
 * Natural Earth's admin-1 units of type County (Taiwan, Ireland, Sweden, Norway, Romania and others; public
 * domain, 8 KB), drawn by [LAYER] as spaced capitals in the region gray, on two lines ("MIAOLI / COUNTY").
 */
internal object CountyLabels {
    const val ASSET = "county_labels.json"
    const val SOURCE = "vela-county-src"
    const val LAYER = "vela-county-labels"
    const val MIN_ZOOM = 6.4f
    const val MAX_ZOOM = 9.2f
    const val SIZE_SP = 15f
    const val TRACKING_EM = 0.05f
    const val INK_DARK = "#919FB2"
    const val INK_LIGHT = "#4B5352"
    /** Wraps "Miaoli County" onto two lines. */
    const val MAX_WIDTH_EM = 6f

    class Row(val name: String, val lat: Double, val lng: Double)

    fun parse(json: String): List<Row> {
        val a = JSONObject(json).getJSONArray("rows")
        return (0 until a.length()).mapNotNull { i ->
            val r = a.optJSONArray(i) ?: return@mapNotNull null
            val n = r.optString(0)
            if (n.isBlank()) null else Row(n, r.optDouble(1), r.optDouble(2))
        }.filter { it.lat.isFinite() && it.lng.isFinite() }
    }
}
