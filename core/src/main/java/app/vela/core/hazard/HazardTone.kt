package app.vela.core.hazard

import java.util.Locale

/** The color family of a severity, urgency or certainty chip on the alert sheet. */
enum class HazardTone { DARK_RED, RED, ORANGE, YELLOW, BLUE_GRAY, GRAY }

/**
 * Which tone each CAP field value gets, and the chip colors of a tone in the light and dark sheet. Severity:
 * Extreme dark red, Severe red, Moderate orange, Minor yellow, Unknown gray. Urgency: Immediate red, Expected
 * orange, Future blue-gray, Past gray. Certainty: Observed red, Likely orange, Possible yellow, Unlikely gray.
 * A value it does not know (and a missing one) is gray. Every ink/fill pair is at least 4.5:1 (unit-tested).
 */
object HazardTones {

    fun severity(s: HazardSeverity): HazardTone = when (s) {
        HazardSeverity.EXTREME -> HazardTone.DARK_RED
        HazardSeverity.SEVERE -> HazardTone.RED
        HazardSeverity.MODERATE -> HazardTone.ORANGE
        HazardSeverity.MINOR -> HazardTone.YELLOW
        HazardSeverity.UNKNOWN -> HazardTone.GRAY
    }

    fun urgency(raw: String?): HazardTone = when (raw?.trim()?.lowercase(Locale.US)) {
        "immediate" -> HazardTone.RED
        "expected" -> HazardTone.ORANGE
        "future" -> HazardTone.BLUE_GRAY
        else -> HazardTone.GRAY // Past, Unknown, anything else
    }

    fun certainty(raw: String?): HazardTone = when (raw?.trim()?.lowercase(Locale.US)) {
        "observed" -> HazardTone.RED
        "likely" -> HazardTone.ORANGE
        "possible" -> HazardTone.YELLOW
        else -> HazardTone.GRAY // Unlikely, Unknown, anything else
    }

    /** Chip fill (ARGB) for [tone] in the light or dark sheet. */
    fun fill(tone: HazardTone, dark: Boolean): Int = if (dark) when (tone) {
        HazardTone.DARK_RED -> 0xFFB3261E.toInt()
        HazardTone.RED -> 0xFFF28B82.toInt()
        HazardTone.ORANGE -> 0xFFFFAB40.toInt()
        HazardTone.YELLOW -> 0xFFFDD663.toInt()
        HazardTone.BLUE_GRAY -> 0xFF9FB3BF.toInt()
        HazardTone.GRAY -> 0xFF5F6368.toInt()
    } else when (tone) {
        HazardTone.DARK_RED -> 0xFF8A1C14.toInt()
        HazardTone.RED -> 0xFFD93025.toInt()
        HazardTone.ORANGE -> 0xFFFB8C00.toInt()
        HazardTone.YELLOW -> 0xFFFDD835.toInt()
        HazardTone.BLUE_GRAY -> 0xFF78909C.toInt()
        HazardTone.GRAY -> 0xFFDADCE0.toInt()
    }

    /** Chip text (ARGB) on [fill] for [tone]. */
    fun ink(tone: HazardTone, dark: Boolean): Int = when (tone) {
        HazardTone.DARK_RED -> 0xFFFFFFFF.toInt()
        HazardTone.RED -> if (dark) 0xFF3C0B08.toInt() else 0xFFFFFFFF.toInt()
        HazardTone.ORANGE -> if (dark) 0xFF2B1700.toInt() else 0xFF211000.toInt()
        HazardTone.YELLOW -> if (dark) 0xFF2B2000.toInt() else 0xFF202124.toInt()
        HazardTone.BLUE_GRAY -> 0xFF10181C.toInt()
        HazardTone.GRAY -> if (dark) 0xFFFFFFFF.toInt() else 0xFF3C4043.toInt()
    }
}
