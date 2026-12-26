package app.vela.core.incident

import app.vela.core.data.OpenServiceDials

/**
 * Japan's JARTIC road-regulation fetch (closures, lane closures, construction) needs two steps: first
 * `target.json` gives the current batch id, then one `d/301/<AREA>.json` file per needed area (a per-area
 * 404 means no events there). Areas: A01-A10 expressway blocks, C01-C05 metro expressways, R01-R47
 * prefecture general roads. Only the `d/` files are wired: the `s/` replies carry shifted coordinates.
 * English only downstream: [IncidentParsers.jartic] builds labels from structured fields.
 */
object Jartic {
    /** Rough extent of Japan; a view outside it never asks JARTIC (this also leaves out Okinawa's and
     *  Tokyo's far southern islands, which have no wired box). */
    val japanBox = IncidentBox(30.9, 128.8, 45.6, 146.0)

    /** The batch pointer and [areaUrl] follow the remote settings' `openDataUrls`; null when this reader is stopped. */
    val pointerUrl: String? get() = OpenServiceDials.openDataUrl("$BASE/target.json")
    private const val BASE = "https://www.jartic.or.jp/d/traffic_info/r1"
    const val ttlMs = 5 * 60_000L
    const val maxAreas = 4

    /** The area file for [batch] (from [parseBatch]) and [area] (from [areasFor]). */
    fun areaUrl(batch: String, area: String): String? =
        OpenServiceDials.openDataUrl("$BASE/$batch/d/301/$area.json")

    private val batchRe = Regex("\"target\"\\s*:\\s*\"(\\d{6,})\"")

    /** The batch id from a `target.json` reply (`{"target":"<batch>"}`), or null when it is not shaped like one. */
    fun parseBatch(body: String): String? = batchRe.find(body)?.groupValues?.get(1)

    private fun box(s: Double, w: Double, n: Double, e: Double) = IncidentBox(s, w, n, e)

    /**
     * Area code to the map box it covers. Derived from live `d/` replies (geometry bounds, padded ~0.2)
     * for A01, C01, C02 and R14. Every other box is the prefecture's known extent
     * (R areas; R47 Okinawa and the far-island tails of R13/R42/R46 are cut to the [japanBox] gate), a
     * prefecture group for the expressway blocks A02-A10 (only A01's split is proven), or an estimated
     * metro box (C03 Nagoya, C04 Hiroshima, C05 Fukuoka/Kitakyushu). Boxes may overlap; fetching a
     * neighbor too many is harmless (the parser and the feed cut to the view).
     */
    private val areas: List<Pair<String, IncidentBox>> = listOf(
        // R01-R47 prefectures, north to south (R14 from the live R14 reply).
        "R01" to box(41.2, 139.3, 45.6, 146.0),
        "R02" to box(40.1, 139.4, 41.6, 141.9),
        "R03" to box(38.7, 140.6, 40.4, 142.1),
        "R04" to box(37.8, 140.2, 39.1, 141.8),
        "R05" to box(38.7, 139.6, 40.5, 141.1),
        "R06" to box(37.6, 139.5, 40.1, 140.7),
        "R07" to box(36.7, 139.2, 38.1, 141.1),
        "R08" to box(35.6, 139.6, 37.0, 140.9),
        "R09" to box(36.1, 139.3, 37.0, 140.4),
        "R10" to box(35.9, 138.4, 37.0, 139.8),
        "R11" to box(35.7, 138.6, 36.4, 140.1),
        "R12" to box(34.5, 139.6, 36.2, 141.0),
        "R13" to box(35.5, 138.8, 36.0, 140.1),
        "R14" to box(35.0, 138.8, 35.8, 140.0),
        "R15" to box(36.7, 137.5, 38.7, 140.1),
        "R16" to box(36.4, 136.6, 37.0, 137.8),
        "R17" to box(35.9, 135.9, 37.7, 137.5),
        "R18" to box(35.3, 135.3, 36.4, 137.0),
        "R19" to box(35.1, 138.1, 36.1, 139.3),
        "R20" to box(35.1, 137.3, 37.1, 139.1),
        "R21" to box(35.1, 136.5, 37.1, 137.8),
        "R22" to box(34.4, 137.4, 35.8, 139.3),
        "R23" to box(34.4, 136.6, 35.6, 137.7),
        "R24" to box(33.6, 135.7, 35.3, 137.1),
        "R25" to box(34.8, 135.6, 35.8, 136.6),
        "R26" to box(34.5, 135.3, 35.8, 136.2),
        "R27" to box(34.1, 135.1, 35.1, 136.0),
        "R28" to box(34.1, 134.1, 35.8, 135.6),
        "R29" to box(33.8, 135.5, 34.8, 136.2),
        "R30" to box(33.3, 135.0, 35.0, 136.1),
        "R31" to box(35.1, 133.0, 35.8, 134.5),
        "R32" to box(34.4, 131.5, 36.4, 133.5),
        "R33" to box(34.4, 133.3, 35.4, 134.6),
        "R34" to box(33.9, 131.9, 35.1, 133.6),
        "R35" to box(33.8, 130.7, 34.8, 132.3),
        "R36" to box(33.3, 133.5, 34.4, 134.9),
        "R37" to box(33.9, 133.4, 34.6, 134.6),
        "R38" to box(33.2, 131.9, 34.5, 133.8),
        "R39" to box(32.6, 132.4, 34.0, 134.6),
        "R40" to box(33.2, 130.0, 34.0, 131.2),
        "R41" to box(32.8, 129.6, 33.6, 130.5),
        "R42" to box(32.4, 128.4, 34.8, 130.5),
        "R43" to box(32.0, 129.6, 33.7, 131.4),
        "R44" to box(32.6, 130.6, 33.8, 132.1),
        "R45" to box(31.2, 130.5, 33.3, 132.0),
        "R46" to box(30.8, 129.4, 32.1, 131.2),
        "R47" to box(25.9, 127.4, 28.0, 128.6),
        // C01-C05 metro expressways (C01, C02 from the live d/ replies).
        "C01" to box(35.2, 139.3, 36.0, 140.2),
        "C02" to box(34.2, 134.7, 35.1, 136.0),
        "C03" to box(34.9, 136.6, 35.4, 137.2),
        "C04" to box(34.2, 132.2, 34.6, 132.7),
        "C05" to box(33.4, 130.1, 34.1, 131.2),
        // A01-A10 expressway blocks (A01 from the live A01 reply).
        "A01" to box(41.8, 140.1, 45.6, 144.0),
        "A02" to box(36.5, 139.2, 41.6, 142.1),
        "A03" to box(34.5, 138.1, 38.0, 141.1),
        "A04" to box(35.3, 135.3, 38.7, 140.1),
        "A05" to box(34.4, 135.7, 37.1, 139.3),
        "A06" to box(33.3, 134.1, 35.8, 136.6),
        "A07" to box(33.8, 130.7, 35.8, 134.6),
        "A08" to box(32.6, 131.9, 34.6, 134.9),
        "A09" to box(30.8, 128.4, 34.1, 132.1),
        "A10" to box(25.9, 127.4, 28.0, 128.6),
    )

    /** The area codes meeting [view], most specific (smallest box) first so a view on a dense border
     *  keeps its own prefecture and metro boxes; at most [maxAreas] (a small Tokyo view meets six boxes). The smallest
     *  box of each kind (A expressway block, C metro expressway, R prefecture roads) is kept first, so a dense view never
     *  loses a whole kind of road to the size fill (Tokyo asked four small R and C boxes and never the expressway block). */
    fun areasFor(view: IncidentBox): List<String> {
        fun size(b: IncidentBox) = (b.north - b.south) * (b.east - b.west)
        val hits = areas.filter { it.second.intersects(view) }
            .sortedWith(compareBy({ size(it.second) }, { it.first }))
            .map { it.first }
        val firstOfKind = hits.distinctBy { it.first() }
        return (firstOfKind + hits).distinct().take(maxAreas).sortedBy { hits.indexOf(it) }
    }
}
