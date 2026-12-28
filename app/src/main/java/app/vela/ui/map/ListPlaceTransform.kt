package app.vela.ui.map

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.ui.graphics.TransformOrigin
import app.vela.ui.motion.VelaMotion
import app.vela.ui.place.SheetHandoff

/**
 * How the bottom slot goes between the results list and a place (SPEC 10.1); null is the usual slide. From a
 * half-height list it is one card: the place starts where the list stood (the place sheet grows it), and closing
 * brings its top back down to the list's while it fades. Over a full-height list the place rises in front, the
 * list shrinks and sinks behind it while its rows pale (the results card does that, by LocalSheetUnder), and closing
 * drops the place off the bottom edge as the list comes back. After a Back gesture ([slidOff]) the place is gone
 * already, and the list is simply there.
 */
internal fun listPlaceTransform(from: BottomOverlay, to: BottomOverlay, slidOff: Boolean): ContentTransform? {
    val top = TransformOrigin(0.5f, 0f)
    val sink = (VelaMotion.STACK_DROP_DP * SheetHandoff.density).toInt()
    val stack = tween<Float>(VelaMotion.STACK_MS, easing = VelaMotion.QUINTIC)
    return when {
        slidOff -> if (from == BottomOverlay.PLACE && to == BottomOverlay.RESULTS && SheetHandoff.listPx > 0) {
            EnterTransition.None togetherWith ExitTransition.None
        } else null

        from == BottomOverlay.RESULTS && to == BottomOverlay.PLACE && SheetHandoff.armed() ->
            if (!SheetHandoff.listFull) EnterTransition.None togetherWith ExitTransition.None
            else slideInVertically(tween(VelaMotion.STACK_MS, easing = VelaMotion.QUINTIC)) { it } togetherWith
                scaleOut(stack, VelaMotion.STACK_SCALE, top) +
                slideOutVertically(tween(VelaMotion.STACK_MS, easing = VelaMotion.QUINTIC)) { sink }

        from == BottomOverlay.PLACE && to == BottomOverlay.RESULTS && SheetHandoff.listPx > 0 -> {
            val transform = if (SheetHandoff.listFull) {
                scaleIn(stack, VelaMotion.STACK_SCALE, top) +
                    slideInVertically(tween(VelaMotion.STACK_MS, easing = VelaMotion.QUINTIC)) { sink } togetherWith
                    slideOutVertically(tween(VelaMotion.LIST_DROP_MS, easing = LinearEasing)) { it }
            } else {
                EnterTransition.None togetherWith
                    slideOutVertically(tween(VelaMotion.SHEET_FALL_MS, easing = VelaMotion.SHEET_FALL_EASING)) { (it - SheetHandoff.listPx).coerceAtLeast(0) } +
                    fadeOut(tween(VelaMotion.SHEET_FALL_MS))
            }
            // The list comes back under the card that leaves.
            transform.apply { targetContentZIndex = -1f }
        }

        else -> null
    }
}
