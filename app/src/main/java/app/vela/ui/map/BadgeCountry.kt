package app.vela.ui.map

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.Executors
import org.maplibre.android.maps.MapLibreMap

/**
 * Which country the road badges on the map belong to. The basemap's tiles do not say, so the outlines the app already has
 * ([app.vela.core.data.DrivingConvention.countryAt]) are read on a grid over the view and a margin around it, off the main thread.
 * One country is one word. Several (Detroit, Basel, Hong Kong) are boxes of grid cells for all but the most frequent one, and a road
 * wears the badge of the box it lies in whole. The answer is written again only when it changes or the view leaves the box it was made for.
 */
internal object BadgeCountry {
    internal const val GRID = 14
    /** The margin on each side, in view sizes: how far the map moves before the outlines are read again. */
    private const val MARGIN = 1.0
    /** Under this zoom no badge is drawn, so no country is needed ([RoadBadges.minZoom]). */
    private const val FROM_ZOOM = 7.5
    private val worker by lazy { Executors.newSingleThreadExecutor { Thread(it, "badge-country").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } } }
    private val main by lazy { Handler(Looper.getMainLooper()) }
    /** South, west, north, east the last answer holds for, and the zoom it was read at. */
    private var held: DoubleArray? = null
    private var heldZoom = 0.0
    private var asked = 0L

    /** Follows [map]: at rest, and every 2 s of a drive, whose camera never rests. */
    fun watch(map: MapLibreMap) {
        held = null
        map.addOnCameraIdleListener { check(map) }
        map.addOnCameraMoveListener { if (SystemClock.uptimeMillis() - asked > 2000) check(map) }
    }

    private fun check(map: MapLibreMap) {
        asked = SystemClock.uptimeMillis()
        val zoom = map.cameraPosition.zoom
        if (zoom < FROM_ZOOM) return
        val b = runCatching { map.projection.visibleRegion.latLngBounds }.getOrNull() ?: return
        val view = doubleArrayOf(b.latitudeSouth, b.longitudeWest, b.latitudeNorth, b.longitudeEast)
        val h = held
        // A border read far out is coarse on a near map, so two zooms closer reads it again.
        if (h != null && view[0] >= h[0] && view[1] >= h[1] && view[2] <= h[2] && view[3] <= h[3] && zoom < heldZoom + 2) return
        val dLat = (view[2] - view[0]) * MARGIN; val dLng = (view[3] - view[1]) * MARGIN
        if (dLat <= 0 || dLng <= 0 || dLng > 60) return
        val box = doubleArrayOf(view[0] - dLat, view[1] - dLng, view[2] + dLat, view[3] + dLng)
        held = box; heldZoom = zoom
        worker.execute {
            val said = runCatching { expression(box, app.vela.core.data.DrivingConvention::countryAt) }.getOrNull() ?: return@execute
            main.post { if (held === box) RoadShields.setCountry(map.style, said) }
        }
    }

    /** The country of a road in [box] as an expression: a word, or a `case` of the boxes of each country but the most frequent. */
    internal fun expression(box: DoubleArray, countryAt: (Double, Double) -> String): String? {
        val (s, w, n, e) = box
        val y = (n - s) / GRID; val x = (e - w) / GRID
        val cells = Array(GRID) { r -> Array(GRID) { c -> countryAt(s + (r + .5) * y, w + (c + .5) * x) } }
        val count = cells.flatten().filter { it != SEA }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }
        if (count.isEmpty()) return null
        val most = count[0].key
        if (count.size == 1) return "\"$most\""
        val cases = count.drop(1).joinToString(", ") { (iso, _) -> """["any", ${boxes(cells, iso).joinToString(", ") { (r0, r1, c0, c1) ->
            val a = w + c0 * x; val b = w + c1 * x; val f = s + r0 * y; val t = s + r1 * y
            """["within", {"type": "Polygon", "coordinates": [[[$a, $f], [$b, $f], [$b, $t], [$a, $t], [$a, $f]]]}]"""
        }}], "$iso"""" }
        return """["case", $cases, "$most"]"""
    }

    private const val SEA = app.vela.core.data.DrivingConvention.UNKNOWN

    /** The cells of [iso] as boxes (first row, end row, first column, end column): runs of a row, joined with the same run below. */
    internal fun boxes(cells: Array<Array<String>>, iso: String): List<IntArray> {
        val out = ArrayList<IntArray>()
        for (r in cells.indices) {
            var c = 0
            while (c < cells[r].size) {
                if (cells[r][c] != iso) { c++; continue }
                val from = c
                while (c < cells[r].size && cells[r][c] == iso) c++
                val above = out.firstOrNull { it[1] == r && it[2] == from && it[3] == c }
                if (above != null) above[1] = r + 1 else out += intArrayOf(r, r + 1, from, c)
            }
        }
        return out
    }
}
