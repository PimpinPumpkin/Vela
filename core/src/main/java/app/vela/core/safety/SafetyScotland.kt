package app.vela.core.safety

import app.vela.core.model.LatLng

/**
 * Scotland by council area (32): Police Scotland's recorded crime by multi-member ward summed to the council, 12 months April 2024 to March
 * 2025, against the Scottish rate, with the ONS mid-2024 residents and the December 2024 council outlines bundled (`scot_councils.json`, built by
 * `tools/crimeworld/build_scotland.py`). The place's council comes from the outlines, no request; a point within [SafetyHoods.EDGE_M] of an outline
 * edge reads the nearest council, so a simplified coast or a river bank never drops the place to the country row. A point in no council (England,
 * the sea) is no data here and the next profile answers.
 */
object ScotlandAreas {
    const val RESOURCE = "scot_councils.json"
    const val ID = "scot-council"

    val LOCATOR = AreaLocator { _, table, lat, lng -> (table.keyAt(lat, lng) ?: AreaEdge.keyNear(table, lat, lng))?.let { AreaKey(it) } }

    fun source(fetcher: SafetyFetcher): SafetySource = AreaTableSource(
        ID, "Police Scotland, recorded crime by multi-member ward (Open Government Licence) summed by council area; ONS mid-year estimates (OGL); ONS council area boundaries (OGL)",
        RESOURCE, AreaUnit.MUNICIPALITY, LOCATOR, fetcher, levelLabel = "council area level",
    )

    /** One box per council outline, before the England, Wales and Northern Ireland profile whose boxes also hold the border counties. */
    fun profile(): SafetyProfile =
        SafetyProfile(ID, "Scotland", 5_500_000, AreaTables.load(RESOURCE).outlineBoxes(0.02), ID, fixedBaseline = true, iso = "GB")
}

/** The edge rule for outline tables: the area within [SafetyHoods.EDGE_M] of a point that no outline holds, walked in eight directions in 100 m steps. */
internal object AreaEdge {
    private const val STEP_M = 100.0

    fun keyNear(table: AreaTable, lat: Double, lng: Double): String? {
        val mLat = 1.0 / 111_320.0
        val mLng = 1.0 / (111_320.0 * kotlin.math.cos(Math.toRadians(lat)))
        var best: String? = null
        var bestD = Double.MAX_VALUE
        for ((dy, dx) in listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1, 1 to 1, 1 to -1, -1 to 1, -1 to -1)) {
            val k = if (dy != 0 && dx != 0) 0.7071 else 1.0
            var d = STEP_M
            while (d <= SafetyHoods.EDGE_M && d < bestD) {
                val hit = table.keyAt(lat + dy * k * d * mLat, lng + dx * k * d * mLng)
                if (hit != null) { best = hit; bestD = d; break }
                d += STEP_M
            }
        }
        return best
    }
}
