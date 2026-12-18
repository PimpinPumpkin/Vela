package app.vela.ui.place

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.togetherWith
import app.vela.ui.motion.VelaMotion

/**
 * fadeThrough for an `AnimatedContent` whose states differ in height (a spinner row that becomes a list, a list that
 * becomes a note): the content fades through (90 ms out, 210 ms in) and the box resizes on the kit's sizeSpec, so what is
 * below it glides instead of jumping. No clip, so a ripple or shadow at the edge is not cut.
 */
internal fun <S> sizedFadeThrough(): AnimatedContentTransitionScope<S>.() -> ContentTransform = {
    (VelaMotion.fadeThroughIn togetherWith VelaMotion.fadeThroughOut)
        .using(SizeTransform(clip = false) { _, _ -> VelaMotion.sizeSpec })
}
