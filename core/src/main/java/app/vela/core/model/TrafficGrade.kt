package app.vela.core.model

import app.vela.core.config.Calibration
import app.vela.core.config.CalibrationStore

/**
 * How heavy a route's live traffic is, for the color of its time and the word beside it (SPEC
 * 4.2, Traffic grade): the drive bar's time left, the route list's times and traffic words, and
 * the car's time left all take it from [Route.trafficGrade]. Graded on the live time over the
 * typical one and on the seconds it adds, so a short trip a few seconds slow reads as light.
 */
enum class TrafficGrade {
    LIGHT, MODERATE, HEAVY;

    companion object {
        /** Over this share of the typical time is moderate... */
        const val MODERATE_RATIO = 1.15
        /** ...when it adds at least this much (dial `trafficModerateDelaySec`). */
        const val MODERATE_DELAY_S = 120.0
        /** Over this share is heavy... */
        const val HEAVY_RATIO = 1.4
        /** ...when it adds at least this much (dial `trafficHeavyDelaySec`). Five minutes keeps
         *  the two floors in about the ratios' proportion (300 / 120 against 0.4 / 0.15), so
         *  both hand over to the ratio near the same trip length: 800 s typical for moderate,
         *  750 s for heavy. */
        const val HEAVY_DELAY_S = 300.0

        /** The moderate floor as the fleet runs it. Dial `trafficModerateDelaySec`, 0 to 900. */
        fun moderateDelayDial(c: Calibration = CalibrationStore.latest): Double =
            c.tune("trafficModerateDelaySec", MODERATE_DELAY_S).coerceIn(0.0, 900.0)

        /** The heavy floor as the fleet runs it. Dial `trafficHeavyDelaySec`, from the moderate
         *  floor to 1,800. */
        fun heavyDelayDial(c: Calibration = CalibrationStore.latest): Double =
            c.tune("trafficHeavyDelaySec", HEAVY_DELAY_S).coerceIn(moderateDelayDial(c), 1_800.0)

        /**
         * The grade for a live time [ratio] times the typical one that adds [delaySeconds]: heavy
         * over [HEAVY_RATIO] with at least [heavyDelayS], else moderate over [MODERATE_RATIO]
         * with at least [moderateDelayS], else light. Null when either is unknown (no live
         * traffic).
         */
        fun of(
            ratio: Double?,
            delaySeconds: Double?,
            moderateDelayS: Double = moderateDelayDial(),
            heavyDelayS: Double = heavyDelayDial(),
        ): TrafficGrade? {
            if (ratio == null || delaySeconds == null) return null
            return when {
                ratio > HEAVY_RATIO && delaySeconds >= heavyDelayS -> HEAVY
                ratio > MODERATE_RATIO && delaySeconds >= moderateDelayS -> MODERATE
                else -> LIGHT
            }
        }
    }
}
