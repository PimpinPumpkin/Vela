package app.vela.core.data

/** Who answered a travel-time lookup. */
enum class EtaSource(val label: String) { APPLE("apple"), BING("bing"), GOOGLE("google"), OFFLINE("offline") }

/** A source's two times: the live (with traffic) seconds and the typical (no traffic) seconds when it has them. */
data class EtaTimes(val live: Double, val typical: Double?) {
    /** Live over typical; null without a typical time. */
    val ratio: Double? get() = typical?.takeIf { it > 0.0 }?.let { live / it }
}

/** Guards against a nonsense reply: a time no road trip could take is dropped. */
object EtaSanity {
    /** Faster than this over the straight line is impossible (180 km/h). */
    const val MAX_SPEED_MPS = 50.0
    /** A trip slower than a third of walking pace over the straight line (15 km/h, times 3) is nonsense... */
    const val SLOW_MPS = 15.0 / 3.6
    const val SLOW_FACTOR = 3.0
    /** ...but a short hop is never refused for being under this many seconds. */
    const val MIN_CEILING_S = 1800.0

    fun plausible(live: Double, straightMeters: Double): Boolean =
        live.isFinite() && live > 0.0 && live >= straightMeters / MAX_SPEED_MPS &&
            live <= maxOf(MIN_CEILING_S, SLOW_FACTOR * straightMeters / SLOW_MPS)

    /** The no-traffic time only when it is positive and within a factor of 3 of the live one; else null (no ratio, no color). */
    fun typicalOrNull(typical: Double?, live: Double): Double? =
        typical?.takeIf { it.isFinite() && it > 0.0 && it <= live * 3.0 && it >= live / 3.0 }
}
