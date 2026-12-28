package app.vela.core.nav

import app.vela.core.model.Route
import kotlin.math.abs

/**
 * One trip has one time (seen on 2026-12-25: 50 min on the sheet, 24 min once the drive had started). Google's time for the trip
 * wins: a route that came from another router is brought to it here, its steps with it, so the sheet, the drive and its rest count
 * from the same figure.
 */
object TripTime {
    /** Lengths this close are the same road measured twice: no minute is added or taken for the difference. */
    private const val SAME_LENGTH = 0.05
    private const val MIN_SCALE = 0.5
    private const val MAX_SCALE = 3.0
    /** Under this much of the old route left, its pace says nothing about a new one. */
    private const val PACE_MIN_M = 300.0
    private const val PACE_MIN_S = 30.0

    /** [route] with every time in it, its legs and its steps times [by]. */
    fun scaled(route: Route, by: Double): Route = if (by == 1.0) route else route.copy(
        durationSeconds = route.durationSeconds * by,
        durationInTrafficSeconds = route.durationInTrafficSeconds?.times(by),
        legs = route.legs.map { leg ->
            leg.copy(
                durationSeconds = leg.durationSeconds * by,
                durationInTrafficSeconds = leg.durationInTrafficSeconds?.times(by),
                maneuvers = leg.maneuvers.map { it.copy(durationSeconds = it.durationSeconds * by) },
            )
        },
    )

    /** How much of Google's time a route of [routeM] on Google's course of [googleM] takes: all of it when they are the same road. */
    fun lengthScale(routeM: Double, googleM: Double): Double {
        if (googleM <= 0.0 || routeM <= 0.0) return 1.0
        val r = routeM / googleM
        return if (abs(r - 1.0) <= SAME_LENGTH) 1.0 else r
    }

    /** What brings [route]'s free-flow speed to Google's usual one for a trip that takes other roads (the distance cancels), or null. */
    fun speedCal(route: Route, google: Route?): Double? {
        if (google == null || google.durationSeconds <= 0 || google.distanceMeters <= 0 || route.durationSeconds <= 0 || route.distanceMeters <= 0) return null
        val g = google.distanceMeters / google.durationSeconds
        val r = route.distanceMeters / route.durationSeconds
        return (r / g).coerceIn(MIN_SCALE, MAX_SCALE)
    }

    /** A new [route] that came without live times, at the pace of the way that was left: [leftS] seconds for [leftM] meters. */
    fun onPace(route: Route, leftS: Double, leftM: Double): Route {
        if (leftM < PACE_MIN_M || leftS < PACE_MIN_S || route.durationSeconds <= 0.0 || route.distanceMeters <= 0.0) return route
        val want = leftS * route.distanceMeters / leftM
        return scaled(route, (want / route.durationSeconds).coerceIn(MIN_SCALE, MAX_SCALE))
    }
}
