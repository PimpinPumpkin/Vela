package app.vela.ui.place

/** Timing and geometry constants for the photo translate sweep. Draw phase only; no recomposition per frame. */
internal object PhotoTranslateAnim {
    const val SWEEP_MS = 450 // first diagonal sweep, top-left to bottom-right
    const val REPEAT_MS = 2400 // slow repeat while the request is in flight
    const val REVEAL_MS = 900 // second sweep that cross-fades each line in
    const val LINE_FADE_MS = 120 // per-line cross-fade inside the reveal sweep
    const val OFF_FADE_MS = 150 // turning the toggle off
    const val REDUCED_FADE_MS = 150 // whole effect when the system removes animations
    const val BAND_WIDTH = 0.12f // share of the photo diagonal (pinned by PhotoTranslateMathTest)
    const val BAND_ALPHA = 0.18f // pinned by PhotoTranslateMathTest; the drawn band uses the VISIBLE_* values below
    const val VISIBLE_WIDTH = 0.20f // drawn band width, share of the photo diagonal
    const val VISIBLE_CORE_ALPHA = 0.34f // white core; the dark halo under it keeps the band visible on bright photos
    const val BAND_SHADE_ALPHA = 0.26f // dark halo that darkens bright areas
    const val EDGE_ALPHA = 0.85f // thin bright leading edge
    const val REPEAT_ALPHA = 0.08f
}

/** Position of a point on the top-left to bottom-right sweep axis, 0 at the start corner, 1 at the end. */
internal fun sweepProjection(centerX: Float, centerY: Float): Float =
    ((centerX + centerY) / 2f).coerceIn(0f, 1f)

/**
 * Alpha of one line during the reveal sweep. [sweepProgress] runs 0..1 over REVEAL_MS; each line
 * starts fading when the sweep reaches its projection and takes LINE_FADE_MS to finish.
 */
internal fun lineRevealAlpha(projection: Float, sweepProgress: Float): Float {
    val span = (PhotoTranslateAnim.REVEAL_MS - PhotoTranslateAnim.LINE_FADE_MS).coerceAtLeast(1).toFloat()
    val start = projection * span / PhotoTranslateAnim.REVEAL_MS
    val fade = PhotoTranslateAnim.LINE_FADE_MS.toFloat() / PhotoTranslateAnim.REVEAL_MS
    return ((sweepProgress - start) / fade).coerceIn(0f, 1f)
}

internal const val PHOTO_TRANSLATE_TAG = "VelaPhotoTranslate"

/** A page must stay current this long after the swipe ends before the Translate mode reads it. */
internal const val PHOTO_TRANSLATE_SETTLE_MS = 300L

/**
 * Whether the sticky Translate mode reads [page] now. Only the settled current page is read (never a
 * neighbor being pre-composed, never a page flung past, whose [settledPage] is -1 or another page), once:
 * [handled] is true when its result is known, its attempt already failed this session, or it is being read.
 * [blocked] holds everything back; [isPhoto] is false for videos and pages that are no photo.
 */
internal fun photoTranslateShouldSend(
    modeOn: Boolean, page: Int, settledPage: Int, handled: Boolean, blocked: Boolean, isPhoto: Boolean = true,
): Boolean = modeOn && isPhoto && !blocked && page >= 0 && page == settledPage && !handled
