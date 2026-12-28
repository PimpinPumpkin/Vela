package app.vela.core.transit

import app.vela.core.model.LatLng

/**
 * Where a drawn transit vehicle sits relative to its line (pure JVM, tested by VehiclePlacementTest): a side offset so the
 * two directions of one centerline do not draw on top of each other, and a snap of a free GPS fix onto the nearest line of
 * the right kind. Both keep a vehicle on its own line; neither invents a position.
 */
object VehiclePlacement {
    private const val M_PER_DEG = 111_320.0

    /** Half a lane for a road vehicle, half the gap between two tracks for a train (meters, to the right of travel in right-hand traffic). */
    const val SIDE_ROAD_M = 1.75
    const val SIDE_TRAM_M = 1.7
    const val SIDE_RAIL_M = 2.1

    /** Road vehicles snap to a road within this (a GPS fix is off by 5 to 20 m; farther than this the fix is not trusted to belong to that road). */
    const val SNAP_ROAD_M = 20.0
    /** Rail snaps tighter: a track is rarely within 15 m of a parallel road and the wrong one reads as a train in the street. */
    const val SNAP_RAIL_M = 15.0

    /**
     * Signed offset: positive = to the right of travel. [leftHand] puts it to the left (UK, Japan, Australia, ...). Roads and trams
     * follow the country's driving side (the caller reads it from core/data/DrivingConvention); a metro or train has no country rule (double track runs left in France, Sweden,
     * Switzerland, Italy and Belgium beside right-hand roads), so [KIND_RAIL] is a fixed 2.1 m toward the side the caller
     * passes as [leftHand] and the caller derives that side from mapped tracks ([RailEvidence]), never from the country.
     */
    fun sideM(kind: Int, leftHand: Boolean): Double {
        val m = when (kind) { KIND_TRAM -> SIDE_TRAM_M; KIND_RAIL -> SIDE_RAIL_M; else -> SIDE_ROAD_M }
        return if (leftHand) -m else m
    }

    /**
     * Which side of a vehicle at (lat, lng) heading [hd] (degrees) a SECOND mapped track lies on, when the vehicle is on a mapped
     * track itself: +1 the other track is to its right, -1 to its left, 0 when the vehicle is not within [onTrackM] of a line or no
     * parallel line (within 20 degrees either way) lies [minM] to [maxM] away. The track it stands on runs on the opposite side of
     * the pair: other track on the left = it runs on the right-hand track.
     */
    fun parallelSide(lat: Double, lng: Double, hd: Double, lines: List<List<LatLng>>, onTrackM: Double = 1.2, minM: Double = 2.5, maxM: Double = 7.0): Int {
        val kx = M_PER_DEG * Math.cos(Math.toRadians(lat))
        val hx = Math.sin(Math.toRadians(hd)); val hy = Math.cos(Math.toRadians(hd))
        var on = false
        var bestD = maxM + 1.0; var bestSide = 0
        for (line in lines) for (i in 1 until line.size) {
            val a = line[i - 1]; val b = line[i]
            val bx = (b.lng - a.lng) * kx; val by = (b.lat - a.lat) * M_PER_DEG
            val len2 = bx * bx + by * by
            if (len2 <= 0.0) continue
            val px = (lng - a.lng) * kx; val py = (lat - a.lat) * M_PER_DEG
            val t = ((px * bx + py * by) / len2).coerceIn(0.0, 1.0)
            val qx = bx * t - px; val qy = by * t - py // vector from the vehicle to the nearest point of the segment
            val d = Math.hypot(qx, qy)
            val l = Math.sqrt(len2)
            val cosA = Math.abs((bx * hx + by * hy) / l)
            if (cosA < 0.94) continue // not parallel within 20 degrees
            if (d <= onTrackM) { on = true; continue }
            if (d in minM..maxM && d < bestD) { bestD = d; bestSide = if (hx * qy - hy * qx < 0) 1 else -1 }
        }
        return if (on) bestSide else 0
    }

    const val KIND_ROAD = 0
    const val KIND_TRAM = 1
    const val KIND_RAIL = 2

    /**
     * A tram or train with no shape snaps to the nearest mapped rail line within this. A schedule corner chord lies up to 30 m off the
     * street, while two tracks of one street are 3 to 5 m apart and a parallel street never carries rail, so the nearest track within 40 m is the vehicle's own.
     */
    const val PIN_RAIL_M = 40.0

    /** True for a basemap rail feature a vehicle can be seen on: ground level, a bridge or a viaduct. A tunnel (`brunnel` "tunnel") is not surface track. */
    fun isSurfaceRail(brunnel: String?): Boolean = brunnel != "tunnel"

    /**
     * Whether a metro, train or tram at (lat, lng) stands on mapped surface track: [surface] holds a line within [PIN_RAIL_M]. A vehicle with none is underground (or its
     * track is not mapped) and is not drawn; it stays in lists, cards and boards.
     */
    fun onSurfaceRail(lat: Double, lng: Double, surface: List<List<LatLng>>): Boolean = snap(lat, lng, surface, PIN_RAIL_M) != null

    /**
     * The way a rail vehicle glides from [from] (where it is drawn) to [to] (its new fix) along the mapped track of [m]: the track vertices between, never the straight
     * chord. A glide spans one poll (15 to 30 s, up to 150 m for a tram), and the chord of a corner crosses the plaza beside the street (measured on a live Helsinki
     * snapshot: a straight glide left the track by 8 m at the 90th percentile and 30 m at most). Null when the chord is already short (under 40 m) or no way along
     * the track exists, and the vehicle glides straight as before.
     */
    fun railGlide(m: TrackMatch.Matcher, from: LatLng, to: LatLng): List<LatLng>? {
        val chord = listOf(from, to)
        val out = m.match(chord)
        return if (out === chord) null else out
    }

    /** [bearing] turned around when it points more than 90 degrees away from the travel direction [hd] (a track line has no direction of its own); unchanged when [hd] is unknown. */
    fun alongTravel(bearing: Double, hd: Double): Double {
        if (hd.isNaN()) return bearing
        var d = Math.abs(bearing - hd) % 360.0; if (d > 180.0) d = 360.0 - d
        return if (d > 90.0) (bearing + 180.0) % 360.0 else bearing
    }

    /**
     * [pts] shifted [meters] to the right of travel (negative = left): each vertex moves along the average of its two
     * segment normals, stretched by the miter factor (capped at 2) so the offset stays [meters] from both segments.
     * Same vertex count, so a distance along the original is a distance along the result.
     */
    fun offsetRight(pts: List<LatLng>, meters: Double): List<LatLng> {
        val n = pts.size
        if (n < 2 || meters == 0.0) return pts
        val cosLat = Math.cos(Math.toRadians(pts[n / 2].lat))
        val kx = M_PER_DEG * cosLat
        // Unit direction of each segment (east, north); a zero-length segment reuses the previous one.
        val ux = DoubleArray(n - 1); val uy = DoubleArray(n - 1)
        var lx = 0.0; var ly = 1.0
        for (i in 0 until n - 1) {
            val dx = (pts[i + 1].lng - pts[i].lng) * kx; val dy = (pts[i + 1].lat - pts[i].lat) * M_PER_DEG
            val l = Math.hypot(dx, dy)
            if (l > 0.05) { lx = dx / l; ly = dy / l }
            ux[i] = lx; uy[i] = ly
        }
        val out = ArrayList<LatLng>(n)
        for (i in 0 until n) {
            val a = if (i == 0) 0 else i - 1
            val b = if (i == n - 1) n - 2 else i
            // Right normal of a unit (east, north) direction (ex, ny) is (ny, -ex).
            var nx = uy[a] + uy[b]; var ny = -(ux[a] + ux[b])
            val l = Math.hypot(nx, ny)
            if (l < 1e-6) { nx = uy[b]; ny = -ux[b] } else { nx /= l; ny /= l }
            val cosHalf = (nx * uy[b] + ny * -ux[b]).coerceIn(0.5, 1.0) // 1 / miter factor, capped at 2
            val s = meters / cosHalf
            out += LatLng(pts[i].lat + ny * s / M_PER_DEG, pts[i].lng + nx * s / kx)
        }
        return out
    }

    /** A point on a line and the direction (degrees clockwise from north, along the stored vertex order) of the segment it is on. */
    class Snap(val lat: Double, val lng: Double, val bearing: Double, val distM: Double)

    /** The nearest point to (lat, lng) on any of [lines] within [maxM], or null. */
    fun snap(lat: Double, lng: Double, lines: List<List<LatLng>>, maxM: Double): Snap? {
        val kx = M_PER_DEG * Math.cos(Math.toRadians(lat))
        var best: Snap? = null
        var bestD = maxM
        for (line in lines) for (i in 1 until line.size) {
            val a = line[i - 1]; val b = line[i]
            val bx = (b.lng - a.lng) * kx; val by = (b.lat - a.lat) * M_PER_DEG
            val px = (lng - a.lng) * kx; val py = (lat - a.lat) * M_PER_DEG
            val len2 = bx * bx + by * by
            val t = if (len2 > 0.0) ((px * bx + py * by) / len2).coerceIn(0.0, 1.0) else 0.0
            val d = Math.hypot(px - bx * t, py - by * t)
            if (d < bestD) {
                bestD = d
                var brg = Math.toDegrees(Math.atan2(bx, by)); if (brg < 0) brg += 360.0
                best = Snap(a.lat + (b.lat - a.lat) * t, a.lng + (b.lng - a.lng) * t, brg, d)
            }
        }
        return best
    }

    /**
     * Probe form of [snap]: among the segments within [alignM] whose direction (either way) is within [tolDeg] of [hd], the nearest; when none is
     * aligned that close, the nearest of all within [maxM]. At a junction the nearest segment is often the one that crosses, and a vehicle that runs along one of
     * two lines within a few meters is on a line and aligned with it.
     */
    fun snapAligned(lat: Double, lng: Double, lines: List<List<LatLng>>, maxM: Double, hd: Double, alignM: Double = 7.0, tolDeg: Double = 15.0): Snap? {
        val kx = M_PER_DEG * Math.cos(Math.toRadians(lat))
        var best: Snap? = null; var bestAligned: Snap? = null
        var bestD = maxM; var bestAD = maxM
        for (line in lines) for (i in 1 until line.size) {
            val a = line[i - 1]; val b = line[i]
            val bx = (b.lng - a.lng) * kx; val by = (b.lat - a.lat) * M_PER_DEG
            val px = (lng - a.lng) * kx; val py = (lat - a.lat) * M_PER_DEG
            val len2 = bx * bx + by * by
            val t = if (len2 > 0.0) ((px * bx + py * by) / len2).coerceIn(0.0, 1.0) else 0.0
            val d = Math.hypot(px - bx * t, py - by * t)
            if (d >= maxM) continue
            var brg = Math.toDegrees(Math.atan2(bx, by)); if (brg < 0) brg += 360.0
            var diff = Math.abs(brg - hd) % 360.0; if (diff > 180.0) diff = 360.0 - diff
            if (diff > 90.0) diff = 180.0 - diff
            val s = Snap(a.lat + (b.lat - a.lat) * t, a.lng + (b.lng - a.lng) * t, brg, d)
            if (d < bestD) { bestD = d; best = s }
            if (diff <= tolDeg && d < bestAD && d <= alignM) { bestAD = d; bestAligned = s }
        }
        return bestAligned ?: best
    }

    /**
     * What one network's mapped tracks say about the side its trains run on: each vehicle standing on a mapped track with a
     * parallel track beside it votes ([parallelSide]). [runsLeft] is +1 / -1 / 0 (undecided) once [MIN_VOTES] agree at [AGREE].
     */
    class RailEvidence {
        var otherRight = 0
        var otherLeft = 0
        fun vote(parallel: Int) { if (parallel > 0) otherRight++ else if (parallel < 0) otherLeft++ }
        /** +1 right-hand running (the other track is on the left), -1 left-hand running, 0 not enough evidence. */
        val runSide: Int
            get() {
                val n = otherRight + otherLeft
                if (n < MIN_VOTES) return 0
                if (otherLeft >= n * AGREE) return 1
                if (otherRight >= n * AGREE) return -1
                return 0
            }
        companion object { const val MIN_VOTES = 5; const val AGREE = 0.8 }
    }
}
