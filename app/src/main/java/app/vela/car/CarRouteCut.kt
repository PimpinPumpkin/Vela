package app.vela.car

import app.vela.core.model.LatLng
import app.vela.core.nav.NavState
import app.vela.core.nav.RouteProjection

/** The two route strokes share [point] on the segment ending at [end]. */
internal class CarRouteCut private constructor(val end: Int, val meters: Double, val point: LatLng, val puck: LatLng?) {
    companion object {
        /** The cut on the drawn line [poly], the guidance progress taken onto it by [scale]
         *  ([CarLine.scale]). */
        fun at(poly: List<LatLng>, cum: DoubleArray, displayed: LatLng?, nav: NavState, scale: Double = 1.0): CarRouteCut {
            val progress = (nav.traveledM * scale).coerceIn(0.0, cum.last())
            val matched = if (displayed != null && !nav.offRoute) {
                RouteProjection.alongMeters(poly, cum, displayed, CarMapRenderer.SNAP_MAX_M, anchorM = progress.takeIf { it > 0.0 })
            } else null
            val meters = matched ?: progress
            val point = RouteProjection.pointAt(poly, cum, meters)
            return CarRouteCut(RouteProjection.segmentEnd(cum, meters), meters, point, if (matched != null) point else displayed)
        }
    }
}
