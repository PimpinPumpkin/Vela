package app.vela.core.nav

import kotlin.math.floor

/**
 * Which of a drive's routes likely uses the least fuel (SPEC 4.9a), from what the phone already has.
 * An ESTIMATE: liters burned over each route by the small model in [Model], compared across the
 * routes on offer. The liters are never shown, only which route wins and roughly by how much, and
 * only when it beats the reference by [Model.MIN_SAVING] for at most [Model.MAX_EXTRA_TIME] more
 * time.
 *
 * Per route it counts the distance at a consumption that depends on the average speed (live traffic
 * included), each traffic light and stop sign, and each turn. Hills are not in it. A term counts
 * only when every route has it, or the route that was measured less would look better.
 */
object RouteFuel {
    /** Every number of the model. The liters are for an average gasoline car: 1,500 kg, 25 percent
     *  engine efficiency, 34.2 MJ in a liter, so 8.55 MJ of useful work. */
    object Model {
        /** Consumption (L per 100 km) against average speed (km/h): high in crawling traffic, lowest
         *  around 60 to 90, rising again on a freeway. Linear between the points, flat beyond. */
        val BASE_L_PER_100KM: List<Pair<Double, Double>> = listOf(
            10.0 to 14.0, 20.0 to 10.5, 30.0 to 8.3, 45.0 to 6.8, 60.0 to 6.2,
            80.0 to 5.9, 95.0 to 6.1, 110.0 to 7.0, 130.0 to 9.0,
        )

        /** One light: a stop from 50 km/h is 145 kJ, 0.017 L, not every light stops the car, and the
         *  speed curve already carries part of it. */
        const val LIGHT_L = 0.006

        /** One stop sign: a full stop every time. */
        const val STOP_SIGN_L = 0.012

        /** One turn: a slow-down to about 20 km/h and back. */
        const val TURN_L = 0.003

        /** The winner must use at least this share less than the reference. */
        const val MIN_SAVING = 0.03

        /** And take at most this share more time than the fastest route. */
        const val MAX_EXTRA_TIME = 0.10

        /** "About N% less" only from here, in steps of 5: a modeled figure earns no more digits. */
        const val NUMBER_FROM = 0.05
        const val NUMBER_STEP_PCT = 5

        /** Diesel burns about this share of gasoline's liters, in every term. */
        const val DIESEL_SCALE = 0.85

        /** A hybrid: the motor carries the slow speeds, and braking gives most of a stop back. */
        const val HYBRID_CURVE_SCALE = 0.7
        const val HYBRID_EVENT_SCALE = 0.4

        /** Electric consumption (kWh per 100 km) against average speed (km/h): low in town, rising
         *  with air drag from about 80. */
        val EV_KWH_PER_100KM: List<Pair<Double, Double>> = listOf(
            10.0 to 20.0, 20.0 to 16.0, 30.0 to 14.0, 45.0 to 13.0, 60.0 to 13.5,
            80.0 to 15.0, 95.0 to 17.5, 110.0 to 21.0, 130.0 to 27.0,
        )

        /** The same events for an electric car of 1,800 kg that gets about 60 percent of a stop back. */
        const val EV_LIGHT_KWH = 0.010
        const val EV_STOP_SIGN_KWH = 0.020
        const val EV_TURN_KWH = 0.003

        fun coefficients(engine: Engine): Coefficients = when (engine) {
            Engine.GAS -> Coefficients(BASE_L_PER_100KM, LIGHT_L, STOP_SIGN_L, TURN_L)
            Engine.DIESEL -> Coefficients(
                BASE_L_PER_100KM.map { it.first to it.second * DIESEL_SCALE },
                LIGHT_L * DIESEL_SCALE, STOP_SIGN_L * DIESEL_SCALE, TURN_L * DIESEL_SCALE,
            )
            Engine.HYBRID -> Coefficients(
                BASE_L_PER_100KM.map { it.first to it.second * HYBRID_CURVE_SCALE },
                LIGHT_L * HYBRID_EVENT_SCALE, STOP_SIGN_L * HYBRID_EVENT_SCALE, TURN_L * HYBRID_EVENT_SCALE,
            )
            Engine.ELECTRIC -> Coefficients(EV_KWH_PER_100KM, EV_LIGHT_KWH, EV_STOP_SIGN_KWH, EV_TURN_KWH)
        }
    }

    /** The car's engine (Settings > Navigation > Engine type). */
    enum class Engine {
        GAS, DIESEL, HYBRID, ELECTRIC;

        /** The words say "energy", not "fuel". */
        val usesEnergy: Boolean get() = this == ELECTRIC

        companion object {
            /** The engine stored under [name], gas for anything unknown. */
            fun parse(name: String?): Engine = entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: GAS
        }
    }

    /** One engine's numbers, in its own unit (liters or kWh); only ratios are ever used. */
    class Coefficients(val curve: List<Pair<Double, Double>>, val light: Double, val stopSign: Double, val turn: Double)

    /** What the model needs of one route. A null count is "not known for this route". */
    data class Inputs(
        val distanceM: Double,
        val seconds: Double,
        val lights: Int? = null,
        val stops: Int? = null,
        val turns: Int? = null,
    )

    data class Pick(
        /** The route that likely uses the least. */
        val index: Int,
        /** Whole percent less than the reference, in steps of 5 and at least 5; null = "less". */
        val savingPct: Int?,
    )

    /** The curve [pts] at [kmh]. */
    internal fun at(pts: List<Pair<Double, Double>>, kmh: Double): Double {
        if (kmh <= pts.first().first) return pts.first().second
        for (i in 1 until pts.size) {
            val (x1, y1) = pts[i]
            if (kmh <= x1) {
                val (x0, y0) = pts[i - 1]
                return y0 + (y1 - y0) * (kmh - x0) / (x1 - x0)
            }
        }
        return pts.last().second
    }

    /** Liters (kWh for an electric car) per route, counting only the terms every route has. Null for
     *  a route with no length or time. */
    fun estimate(routes: List<Inputs>, engine: Engine = Engine.GAS): List<Double?> {
        val c = Model.coefficients(engine)
        val lights = routes.all { it.lights != null }
        val stops = routes.all { it.stops != null }
        val turns = routes.all { it.turns != null }
        return routes.map { r ->
            if (r.distanceM <= 0.0 || r.seconds <= 0.0) return@map null
            var l = r.distanceM / 1000.0 * at(c.curve, r.distanceM / r.seconds * 3.6) / 100.0
            if (lights) l += r.lights!! * c.light
            if (stops) l += r.stops!! * c.stopSign
            if (turns) l += r.turns!! * c.turn
            l
        }
    }

    /**
     * The route to mark, or null when none earns it. The reference is the fastest route, what the
     * driver would take otherwise; when the winner is the fastest, it is the best of the others, so
     * the claim holds against every one of them.
     */
    fun pick(routes: List<Inputs>, engine: Engine = Engine.GAS): Pick? {
        if (routes.size < 2) return null
        val used = estimate(routes, engine).map { it ?: return null }
        val fastest = routes.indices.minByOrNull { routes[it].seconds } ?: return null
        val best = used.indices.minByOrNull { used[it] } ?: return null
        if (routes[best].seconds > routes[fastest].seconds * (1.0 + Model.MAX_EXTRA_TIME)) return null
        val reference = if (best == fastest) used.indices.filter { it != best }.minOf { used[it] } else used[fastest]
        if (reference <= 0.0) return null
        val saving = 1.0 - used[best] / reference
        if (saving < Model.MIN_SAVING) return null
        val pct = if (saving >= Model.NUMBER_FROM) floor(saving * 100.0 / Model.NUMBER_STEP_PCT).toInt() * Model.NUMBER_STEP_PCT else null
        return Pick(best, pct)
    }
}
