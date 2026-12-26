package app.vela.ui.map.walker

import android.content.Context
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Who walks the 3D view (Settings > Navigation "3D walking person", key `walker_person`): a man, a woman, or nobody, which keeps the arrow. */
object WalkerPref {
    const val MALE = "male"
    const val FEMALE = "female"
    const val OFF = "off"
    val mode = mutableStateOf(MALE)

    fun init(context: Context) {
        mode.value = prefs(context).getString(KEY, MALE)?.takeIf { it == FEMALE || it == OFF } ?: MALE
    }

    fun set(context: Context, value: String) {
        mode.value = value
        prefs(context).edit().putString(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "walker_person"
}

/** The person's height, dp: [HEIGHT_DP] at the walk's own zoom, smaller with the map when pinched out, never under [MIN_HEIGHT_DP]. */
private const val HEIGHT_DP = 92f
private const val MIN_HEIGHT_DP = 42f
/** The view around the person: room for arms, stride and shadow at any heading. */
private const val BOX_DP = 172

/**
 * The 3D person over the walking map, standing at ([x], [y]). Place and pose are read in the layer and draw phases, so walking
 * recomposes nothing; [scale] is 1 at the walk's own zoom. Returns false when switched off, still loading or not drawable: the caller then draws the arrow.
 */
@Composable
internal fun WalkerOverlay(
    x: MutableFloatState, y: MutableFloatState, rot: MutableFloatState, tilt: MutableFloatState,
    scale: () -> Float, speedMps: () -> Double, dark: Boolean,
): Boolean {
    val sex = WalkerPref.mode.value
    if (sex == WalkerPref.OFF) return false
    val context = LocalContext.current.applicationContext
    var model by remember(sex) { mutableStateOf<WalkerModel?>(null) }
    var failed by remember { mutableStateOf(WalkerGlView.failed) }
    LaunchedEffect(sex) { model = withContext(Dispatchers.IO) { WalkerModel.load(context, sex) } }
    val m = model
    if (m == null || failed) return false
    val map = LocalView.current
    val view = remember(sex) { arrayOfNulls<WalkerGlView>(1) }
    // Keyed on the figure: the factory runs once per node, so another figure needs another node.
    key(sex) {
        AndroidView(
            factory = { c -> WalkerGlView(c, m, WalkerModel.textureName(sex), speedMps).also { v -> v.onFailed = { v.post { failed = true } }; view[0] = v } },
            onRelease = { it.release() },
            modifier = Modifier
                .zIndex(1f) // over the route's dots
                .graphicsLayer {
                    translationX = x.floatValue - size.width / 2f
                    translationY = y.floatValue - size.height / 2f
                }
                .size(BOX_DP.dp)
                .drawWithContent {
                    val h = (HEIGHT_DP * scale()).coerceIn(MIN_HEIGHT_DP, HEIGHT_DP) * density
                    view[0]?.setPose(WalkerPose(rot.floatValue, tilt.floatValue, h, map.height.toFloat(), dark))
                    drawContent()
                },
        )
    }
    return true
}
