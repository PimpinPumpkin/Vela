package app.vela.ui.map.car

import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.viewinterop.AndroidView

/**
 * A detailed car over the followed drive. [x] and [y] are its ground point on screen, written by the nav frame loop right after each camera
 * move and read here in the layer phase, so a frame costs no recomposition. The pose ([rot] relative to the camera, [tilt]) is read in the
 * draw phase and handed to the GL thread. The car is as long as the simple car in the same [boxPx]; the view is larger, so the shadow and,
 * on a dark map, the headlights' beams fit in it. False, with nothing drawn, when the phone cannot draw it: the caller draws the simple car.
 */
@Composable
internal fun DetailedCarOverlay(asset: String, paint: CarPaint, x: FloatState, y: FloatState, rot: FloatState, tilt: FloatState, boxPx: Int, dark: Boolean): Boolean {
    val context = LocalContext.current
    val model = remember(asset) { CarModel.load(context.applicationContext, asset) }
    val failed = remember { mutableStateOf(CarGlView.failed) }
    if (model == null || failed.value) return false
    val mapView = LocalView.current
    val side = (boxPx * (if (dark) BOX_SCALE_LIT else BOX_SCALE)).toInt()
    LaunchedEffect(dark) { CarLightsState.onDark(dark) }
    val glView = remember { arrayOfNulls<CarGlView>(1) }
    key(model, paint) {
        AndroidView(
            factory = { c ->
                CarGlView(c, model, paint).also { v ->
                    v.onFailed = { v.post { failed.value = true } }
                    glView[0] = v
                }
            },
            onRelease = { it.release() },
            modifier = Modifier
                .graphicsLayer {
                    translationX = x.floatValue - side / 2f
                    translationY = y.floatValue - side / 2f
                }
                // Unbounded, from the top left: a view wider than the screen keeps its size and place.
                .wrapContentSize(Alignment.TopStart, unbounded = true)
                .size(with(LocalDensity.current) { side.toDp() })
                .drawWithContent {
                    glView[0]?.setPose(CarPose(rot.floatValue, tilt.floatValue, boxPx * LENGTH_OF_BOX, mapView.height.toFloat(), dark))
                    drawContent()
                },
        )
    }
    return true
}

private const val BOX_SCALE = 1.25f
private const val BOX_SCALE_LIT = 3.4f
/** The simple car's length in its box. */
private const val LENGTH_OF_BOX = 0.786f
