package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.core.model.TravelMode
import kotlin.math.cos
import kotlin.math.max
import org.maplibre.android.geometry.LatLngBounds

// Ignore small line changes when the final directions replace the early route (SPEC 4.7).
internal class TripFit {
    private var line: List<LatLng>? = null
    private var stops: LatLngBounds? = null

    var framed: LatLngBounds? = null
        private set
    private var left = 0
    private var top = 0
    private var bottom = 0

    fun moves(points: List<LatLng>, leftPx: Int, topPx: Int, bottomPx: Int, stops: LatLngBounds? = null): Boolean {
        if (points.size < 2) return false
        val had = framed?.takeIf {
            leftPx == left && topPx == top && bottomPx == bottom && (stops == null || this.stops != null)
        }
        if (had != null && points === line && stops == this.stops) return false
        val route = boxOf(points)
        val box = stops?.union(route) ?: route
        this.stops = stops
        line = points
        if (had != null && holds(had, box)) return false
        framed = box
        left = leftPx; top = topPx; bottom = bottomPx
        return true
    }

    fun reset() {
        line = null
        framed = null
    }

    companion object {
        const val GROW = 0.04
        const val SHRINK = 0.15
        const val FLIGHT_MS = 500

        fun boxOf(points: List<LatLng>): LatLngBounds {
            var s = 90.0; var n = -90.0; var w = Double.MAX_VALUE; var e = -Double.MAX_VALUE
            for (p in points) {
                if (p.lat < s) s = p.lat
                if (p.lat > n) n = p.lat
                if (p.lng < w) w = p.lng
                if (p.lng > e) e = p.lng
            }
            return LatLngBounds.from(n, e, s, w)
        }

        fun holds(have: LatLngBounds, want: LatLngBounds): Boolean {
            val lngScale = cos(Math.toRadians((have.latitudeSouth + have.latitudeNorth) / 2))
            val span = max(have.latitudeSpan, have.longitudeSpan * lngScale)
            val grow = span * GROW
            val inside = want.latitudeSouth >= have.latitudeSouth - grow && want.latitudeNorth <= have.latitudeNorth + grow &&
                (have.longitudeWest - want.longitudeWest) * lngScale <= grow && (want.longitudeEast - have.longitudeEast) * lngScale <= grow
            return inside && max(want.latitudeSpan, want.longitudeSpan * lngScale) >= span * (1 - SHRINK)
        }

        fun ends(s: MapUiState): List<LatLng> {
            if (s.transitNav != null || !s.directionsOpen || s.navigating || s.replaying) return emptyList()
            if (if (s.travelMode == TravelMode.TRANSIT) s.transitPreview != null else s.activeRoute != null) return emptyList()
            val from = s.directionsOrigin?.location ?: s.myLocation
            val place = s.selected?.location
            return buildList {
                (if (s.directionsReversed) place else from)?.let(::add)
                s.directionsWaypoints.mapTo(this) { it.location }
                (if (s.directionsReversed) from else place)?.let(::add)
            }
        }
    }
}
