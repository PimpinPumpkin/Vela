package app.vela.ui.map

import kotlin.math.abs

/**
 * Where the bubble of another route stands during a drive (SPEC 4.6, Other routes): among [spots],
 * points of its line on the screen with the best first, the first at which the whole bubble lies on
 * [visible] and [gap] clear of every one of [taken] (the turn's bubble, the street names, the arrow,
 * the cards). At each point it tries [corner], then the other corners. [now], the place it has,
 * wins while it is still good, so it does not hop between equal ones. Null when there is none: it
 * then gives way, since the turn's bubble is what the driver needs.
 */
internal fun seatDriveBubble(spots: List<Px>, corner: TailCorner, w: Float, h: Float, visible: PxBox, taken: List<PxBox>, gap: Float, now: BubbleFit?): BubbleFit? {
    fun good(f: BubbleFit): Boolean {
        val box = f.corner.box(spots[f.at], w, h)
        return box.inside(visible) >= 1f - 1e-6f && taken.none { it.near(box, gap) }
    }
    if (now != null && now.at in spots.indices && good(now)) return now
    val corners = listOf(corner, corner.mirrored(), corner.flipped(), corner.flipped().mirrored())
    for (k in spots.indices) for (c in corners) BubbleFit(k, c).let { if (good(it)) return it }
    return null
}

/**
 * Whether such a bubble shows. It goes at once when it has no place, or when it would move again
 * within [MOVE_GAP_MS], and comes back only after a place has lasted [SHOW_AFTER_MS] and it has been
 * gone for [GONE_MIN_MS]: counted in time, since the placing runs at an uneven pace.
 */
internal data class DriveBubbleState(val shown: Boolean, val goodSinceMs: Long = -1L, val goneAtMs: Long = NEVER, val movedAtMs: Long = NEVER) {

    fun next(good: Boolean, moves: Boolean, nowMs: Long): DriveBubbleState = when {
        !good -> if (shown) DriveBubbleState(false, -1L, nowMs, movedAtMs) else copy(goodSinceMs = -1L)
        !shown -> {
            val since = if (goodSinceMs < 0) nowMs else goodSinceMs
            if (nowMs - since >= SHOW_AFTER_MS && nowMs - goneAtMs >= GONE_MIN_MS) DriveBubbleState(true, since, goneAtMs, nowMs)
            else copy(goodSinceMs = since)
        }
        !moves -> this
        nowMs - movedAtMs < MOVE_GAP_MS -> DriveBubbleState(false, -1L, nowMs, movedAtMs)
        else -> copy(movedAtMs = nowMs)
    }

    companion object {
        const val SHOW_AFTER_MS = 1_000L
        const val GONE_MIN_MS = 3_000L
        const val MOVE_GAP_MS = 1_000L
        private const val NEVER = Long.MIN_VALUE / 2
    }
}

/** Between two looks [dtMs] apart the camera's zoom and turn were slow enough for a bubble that is
 *  gone to come back: one that comes in mid-zoom is carried onto an edge before the next look. */
internal fun cameraSettled(zoomA: Double, zoomB: Double, bearingA: Double, bearingB: Double, dtMs: Long): Boolean {
    if (dtMs <= 0L) return true
    val s = dtMs / 1000.0
    val turn = abs((bearingB - bearingA + 540.0) % 360.0 - 180.0)
    return abs(zoomB - zoomA) / s <= 0.08 && turn / s <= 4.0
}
