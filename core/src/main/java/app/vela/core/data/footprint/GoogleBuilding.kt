package app.vela.core.data.footprint

import app.vela.core.gtiles.GTile
import app.vela.core.model.LatLng
import kotlin.math.abs

/**
 * The building Google itself would fill for a place at [at], read from Google's own area tiles (SPEC 6.4, The open place): every shape that carries
 * the id of the building under the point (one building is often many shapes: wings, roof levels, the halves on two tiles) and none with another id,
 * even one sharing a wall. A building carries its own id, never the place's.
 */
object GoogleBuilding {
    private const val Z14_UNITS = 16384 * 4096.0

    /** Null when no building with an id holds [at] in [tiles] (all of one zoom), or when it runs into a tile that is not among them. */
    fun at(tiles: List<GTile>, at: LatLng): Footprint? {
        val world = PlaceFootprint.toWorld(at)
        fun building(t: IntArray) = t.size >= 3 && t[0] == 0 && t[1] == 581 && t[2] == 3287
        fun ring(r: IntArray) = List(r.size / 2) { Pt(r[2 * it].toDouble(), r[2 * it + 1].toDouble()) }
        var id = 0L
        for (t in tiles) {
            val p = Pt((world.x / Z14_UNITS * (1 shl t.z) - t.x) * t.extent, (world.y / Z14_UNITS * (1 shl t.z) - t.y) * t.extent)
            if (p.x < 0 || p.y < 0 || p.x >= t.extent || p.y >= t.extent) continue
            val hit = t.areas.firstOrNull { a ->
                a.id != 0L && building(a.type) && a.polygons.any { poly ->
                    PlaceFootprint.ringContains(ring(poly[0]), p) && poly.drop(1).none { PlaceFootprint.ringContains(ring(it), p) }
                }
            }
            if (hit != null) { id = hit.id; break }
        }
        if (id == 0L) return null
        val have = tiles.mapTo(HashSet()) { Triple(it.z, it.x, it.y) }
        val fills = ArrayList<List<List<LatLng>>>()
        val lines = ArrayList<List<LatLng>>()
        var m2 = 0.0
        for (t in tiles) {
            val e = t.extent.toDouble()
            fun ll(p: Pt) = PlaceFootprint.toLatLng(Pt((t.x + p.x / e) / (1 shl t.z) * Z14_UNITS, (t.y + p.y / e) / (1 shl t.z) * Z14_UNITS))
            // Square meters per square tile unit at this latitude.
            val unit = PlaceFootprint.metersPerUnit(at.lat) * Z14_UNITS / (1 shl t.z) / e
            for (a in t.areas) if (a.id == id && building(a.type)) for (poly in a.polygons) {
                val whole = ring(poly[0])
                // A shape that runs past a side shows its other half in the tile there: without that tile the building would be cut.
                if (whole.any { it.x < 0 } && Triple(t.z, t.x - 1, t.y) !in have) return null
                if (whole.any { it.x > e } && Triple(t.z, t.x + 1, t.y) !in have) return null
                if (whole.any { it.y < 0 } && Triple(t.z, t.x, t.y - 1) !in have) return null
                if (whole.any { it.y > e } && Triple(t.z, t.x, t.y + 1) !in have) return null
                val outer = PlaceFootprint.clipRect(whole, 0.0, 0.0, e, e)
                if (outer.size < 3) continue
                val holes = poly.drop(1).map { PlaceFootprint.clipRect(ring(it), 0.0, 0.0, e, e) }.filter { it.size >= 3 }
                m2 += (abs(PlaceFootprint.signedArea(outer)) - holes.sumOf { abs(PlaceFootprint.signedArea(it)) }) * unit * unit
                fills += listOf(outer.map(::ll)) + holes.map { h -> h.map(::ll) }
                for (r in listOf(outer) + holes) for (s in PlaceFootprint.strokeLines(r, 0.0, 0.0, e, e)) lines += s.map(::ll)
            }
        }
        if (fills.isEmpty()) return null
        return Footprint(HighlightKind.BUILDING, fills, lines, m2, 0.0, tiles.size, "google-building")
    }
}
