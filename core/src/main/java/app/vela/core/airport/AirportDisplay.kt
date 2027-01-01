package app.vela.core.airport

/** How long a wait may be shown on the map chip and the planner line before it counts as stale (a few cache lifetimes). */
const val AIRPORT_SHOW_MAX_AGE_MS = 10 * 60_000L

/**
 * The wait as the sheet's right-hand figure: "< 5 min", "10–20 min", "19 min", "30+ min". Null when the checkpoint has no
 * number (the row then shows [Checkpoint.note] or "No data"). A range that starts at zero reads as "less than" its top.
 */
fun Checkpoint.rangeText(): String? {
    val lo = minMinutes
    val hi = maxMinutes
    return when {
        lo == null && hi == null -> null
        hi == null -> "$lo+ min"
        lo == null -> "$hi min"
        lo == 0 -> if (hi == 0) "< 1 min" else "< $hi min"
        lo == hi -> "$lo min"
        else -> "$lo–$hi min"
    }
}

/** The short qualitative word for a source that gives no number ("Low", "High"), capitalized; null when there is none. */
fun Checkpoint.noteText(): String? = note?.trim()?.takeIf { it.isNotEmpty() }?.replaceFirstChar { it.uppercase() }

/** The figure the map chip and the planner line show: [minutes] and whether the top is open ended ("30+"). */
data class WaitFigure(val minutes: Int, val openEnded: Boolean)

/**
 * "Security ~5 min": the highest figure over the open screening checkpoints. Null when no open checkpoint has a
 * number, so a qualitative-only or empty feed never produces a chip.
 */
fun AirportWait.chipFigure(): WaitFigure? {
    val open = checkpoints.filter { it.kind != CheckpointKind.PASSPORT && it.status != CheckpointStatus.CLOSED && it.hasMinutes }
    val worst = open.maxByOrNull { it.peakMinutes ?: 0 } ?: return null
    val peak = worst.peakMinutes ?: return null
    return WaitFigure(peak, openEnded = worst.maxMinutes == null)
}

/** True when this wait is recent enough for the chip and the planner line at [nowMs]. */
fun AirportWait.isFresh(nowMs: Long): Boolean = nowMs - fetchedAtMs in 0..AIRPORT_SHOW_MAX_AGE_MS

/** Checkpoint rows in display order: open ones first by name as the source gave them, closed and unknown after. */
fun AirportWait.displayRows(): List<Checkpoint> =
    checkpoints.withIndex().sortedWith(compareBy({ rank(it.value) }, { it.index })).map { it.value }

private fun rank(c: Checkpoint): Int = when {
    c.status == CheckpointStatus.CLOSED -> 2
    !c.hasMinutes && c.note == null -> 1
    else -> 0
}
