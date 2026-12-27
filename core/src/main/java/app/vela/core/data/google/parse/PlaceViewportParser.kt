package app.vela.core.data.google.parse

import app.vela.core.data.google.arr
import app.vela.core.data.google.at
import app.vela.core.data.google.dbl
import app.vela.core.data.google.str
import app.vela.core.model.LatLng
import app.vela.core.model.LatLngBounds
import app.vela.core.model.Place
import app.vela.core.model.distanceTo
import kotlinx.serialization.json.JsonElement

/**
 * The box a search reply gives for the one place it is about, which is what the web map frames it
 * with ([Place.viewport]). The reply's root holds a list of records at `focusRecords`
 * ([16][3][0][13]); in each `[0]` is the feature id as two unsigned decimals, `[3]` the point and
 * `[11]` the box as [[south, west], [north, east]], all in 1e-7 degrees and printed unsigned, so a
 * negative one arrives 2^32 too high.
 */
internal object PlaceViewportParser {
    private val RECORDS = listOf(16, 3, 0, 13)

    private class Record(val id: Pair<String, String>?, val at: LatLng?, val box: LatLngBounds)

    /** [places] with the box of their own record. */
    fun attach(root: JsonElement, places: List<Place>, paths: Map<String, List<Int>>): List<Place> {
        val recs = runCatching { records(root, paths["focusRecords"] ?: RECORDS) }.getOrDefault(emptyList())
        if (recs.isEmpty()) return places
        return places.map { p -> recs.firstOrNull { isOf(it, p) }?.let { p.copy(viewport = it.box) } ?: p }
    }

    private fun records(root: JsonElement, path: List<Int>): List<Record> =
        path.fold(root as JsonElement?) { n, i -> n.at(i) }.arr().orEmpty().mapNotNull { rec ->
            fun deg(vararg at: Int): Double? = rec.at(*at).dbl()?.let { (if (it >= 2147483648.0) it - 4294967296.0 else it) / 1e7 }
            val box = LatLngBounds(deg(11, 0, 0) ?: return@mapNotNull null, deg(11, 0, 1) ?: return@mapNotNull null, deg(11, 1, 0) ?: return@mapNotNull null, deg(11, 1, 1) ?: return@mapNotNull null)
            if (box.south < -90.0 || box.north > 90.0 || box.north <= box.south || box.east == box.west || box.west !in -180.0..180.0 || box.east !in -180.0..180.0) return@mapNotNull null
            val lat = deg(3, 0)
            val lng = deg(3, 1)
            val hi = rec.at(0, 0).str()
            val lo = rec.at(0, 1).str()
            Record(if (hi != null && lo != null) hi to lo else null, if (lat != null && lng != null) LatLng(lat, lng) else null, box)
        }

    /** By feature id where both have one, else within 150 m. */
    private fun isOf(r: Record, p: Place): Boolean {
        val half = p.featureId?.split(':')?.map { it.removePrefix("0x").toULongOrNull(16)?.toString() }
        if (r.id != null && half != null && half.size == 2 && half.all { it != null }) return half[0] == r.id.first && half[1] == r.id.second
        return r.at != null && r.at.distanceTo(p.location) < 150.0
    }
}
