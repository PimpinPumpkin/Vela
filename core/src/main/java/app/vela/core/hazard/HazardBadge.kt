package app.vela.core.hazard

/**
 * Which badge image a shown alert draws on the map and cards: specific Google-style weather glyphs
 * (waves for flood/rain, snowflake for winter/snow/cold, wind gusts for wind/cyclone/tornado,
 * flame for fire, bolt for thunderstorm, sun for heat, exclamation mark for everything else),
 * on a disc in the severity level's color.
 */
object HazardBadge {
    const val COLOR_EXTREME = "#B3261E"
    const val COLOR_SEVERE = "#D93025"
    const val COLOR_MODERATE = "#F29900"

    private val GLYPHS = listOf("flood", "winter", "wind", "fire", "storm", "heat", "alert")
    private val LEVELS = listOf("extreme", "severe", "moderate")

    /** Every image key the map has to draw, as "<glyph>-<level>". */
    val KEYS: List<String> = GLYPHS.flatMap { g -> LEVELS.map { "$g-$it" } }

    fun glyph(h: Hazard): String = when (h.kind) {
        HazardKind.FLOOD -> "flood"
        HazardKind.WINTER -> "winter"
        HazardKind.WIND, HazardKind.CYCLONE, HazardKind.TORNADO -> "wind"
        HazardKind.FIRE -> "fire"
        HazardKind.THUNDERSTORM -> "storm"
        HazardKind.HEAT -> "heat"
        else -> "alert"
    }

    fun level(h: Hazard): String = when (h.severity) {
        HazardSeverity.EXTREME -> "extreme"
        HazardSeverity.SEVERE -> "severe"
        else -> "moderate"
    }

    fun imageKey(h: Hazard): String = glyph(h) + "-" + level(h)

    /** The disc color of an image key. */
    fun colorOf(key: String): String = when {
        key.endsWith("extreme") -> COLOR_EXTREME
        key.endsWith("severe") -> COLOR_SEVERE
        else -> COLOR_MODERATE
    }
}
