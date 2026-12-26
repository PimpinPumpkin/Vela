package app.vela.core.nav

import app.vela.core.data.TrafficControl
import app.vela.core.model.LatLng

/**
 * Which traffic lights a running drive draws: the next [AHEAD] on the route's line and no other. With every light of the route
 * drawn, a street with a light at each corner showed a chain of them with the line hidden under it. Google's drive shows three
 * (Android, Van Ness Avenue in San Francisco, December 2026: three in 59 of 59 stills, with six crossed lights in view).
 */
object DriveLights {
    const val AHEAD = 3
    /** A light leaves this far before the car reaches it, as in Google's drive. */
    const val GONE_M = 10.0
    /** A junction's one merged light can stand this far beside the line: the middle of a divided road. */
    const val OFF_LINE_M = 28.0

    /** A light and how far along the route it stands, in meters. */
    data class Light(val control: TrafficControl, val alongM: Double)

    /** The lights of [controls] that stand on [poly], in route order. */
    fun onRoute(poly: List<LatLng>, controls: List<TrafficControl>): List<Light> {
        if (poly.size < 2) return emptyList()
        val cum = RouteProjection.cumulative(poly)
        return controls.filter { it.kind == TrafficControl.Kind.SIGNAL }
            .mapNotNull { c -> RouteProjection.alongMeters(poly, cum, c.loc, OFF_LINE_M)?.let { Light(c, it) } }
            .sortedBy { it.alongM }
    }

    /** How many of [lights] are behind a car that is [traveledM] along the route. */
    fun behind(lights: List<Light>, traveledM: Double): Int = lights.count { it.alongM <= traveledM + GONE_M }

    /** [controls] as a drive draws them: the [AHEAD] lights after the first [behind], and every sign and crossing. */
    fun drawn(controls: List<TrafficControl>, lights: List<Light>, behind: Int): List<TrafficControl> =
        controls.filter { it.kind != TrafficControl.Kind.SIGNAL } + lights.drop(behind).take(AHEAD).map { it.control }
}
