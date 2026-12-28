package app.vela.ui.place

import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo

/**
 * "Also consider" on a drive's sheet (SPEC 4.9b): when it shows, and with which one line. Read off 210 car sheets of Google Maps
 * 26.36 in 108 places on 2026-12-22 (115 had the card): it holds one row, public transport or walking, never a bike, and the
 * parking at the destination plays no part. The keyless directions reply carries no sign for it. A short walk is offered
 * everywhere but around [ALSO_CONSIDER_NO_WALK], transit only inside [ALSO_CONSIDER_CITIES]. Pure.
 */
internal object AlsoConsider {
    enum class Mode { TRANSIT, WALK }
    enum class Badge { FASTER, SHORT_WALK, NO_TRANSFERS }

    data class City(val name: String, val center: LatLng, val radiusKm: Double)

    /** Transit was offered up to 1.42 times the drive (Midtown to a museum, 34 against 24 min) and not from 1.5 (24 against 16) on. */
    private const val TRANSIT_MAX_RATIO = 1.5
    /** Walks of 19 min were offered, of 21 min not. */
    private const val WALK_MAX_MIN = 20.0
    private const val SHORT_WALK_MIN = 10.0
    private const val NO_WALK_KM = 35.0

    private val cities: List<City> by lazy {
        ALSO_CONSIDER_CITIES.split(';').map { it.split(',') }.map { f -> City(f[0], LatLng(f[1].toDouble(), f[2].toDouble()), f.getOrNull(3)?.toDouble() ?: 15.0) }
    }

    /** The city both ends lie in, or null. */
    fun cityOf(origin: LatLng, dest: LatLng): City? =
        cities.firstOrNull { c -> origin.distanceTo(c.center) <= c.radiusKm * 1000 && dest.distanceTo(c.center) <= c.radiusKm * 1000 }

    private val noWalk: List<LatLng> by lazy { ALSO_CONSIDER_NO_WALK.split(';').map { it.split(',') }.map { LatLng(it[1].toDouble(), it[2].toDouble()) } }

    /** Whether a trip from [origin] may have the walk on its card. */
    fun walksAt(origin: LatLng): Boolean = noWalk.none { origin.distanceTo(it) <= NO_WALK_KM * 1000 }

    /** The card's one row, or null for no card. Times in seconds; an unknown time is never offered. [walks]: [walksAt]. */
    fun pick(city: City?, driveSec: Double, transitSec: Double?, walkSec: Double?, walks: Boolean = true): Mode? {
        if (driveSec <= 0.0) return null
        val walk = walkSec != null && walkSec <= WALK_MAX_MIN * 60
        val transit = city != null && transitSec != null && transitSec < driveSec * TRANSIT_MAX_RATIO && (walkSec == null || transitSec < walkSec)
        return when {
            // Next to a short walk, transit is offered only when it also beats the car.
            transit && (!walk || transitSec!! < driveSec) -> Mode.TRANSIT
            walk && walks -> Mode.WALK
            else -> null
        }
    }

    /** The small word at the right of the title. */
    fun badge(mode: Mode, driveSec: Double, seconds: Double, rides: Int?): Badge? = when {
        seconds <= driveSec -> Badge.FASTER
        mode == Mode.WALK && seconds <= SHORT_WALK_MIN * 60 -> Badge.SHORT_WALK
        mode == Mode.TRANSIT && rides == 1 -> Badge.NO_TRANSFERS
        else -> null
    }
}
