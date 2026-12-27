package app.vela.ui

import android.content.Context
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.vela.ui.nav.NavButtonLook

/** Whether a drive's map buttons (and the compass over them) stand on the left. Settings >
 *  Navigation, pref `nav_buttons_left`, off by default. Portrait only: on a phone on its side the
 *  turn card and the bar have the left. */
object NavButtonsSide {
    val left = mutableStateOf(false)

    /** The top of what stands in the drive's lower left corner (speed box or Re-center), window px;
     *  0 with nothing there. The column on the left stands above it. */
    val cornerTop = mutableIntStateOf(0)

    fun init(context: Context) {
        left.value = prefs(context).getBoolean(KEY, false)
    }

    fun set(context: Context, value: Boolean) {
        left.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    fun onLeft(landscape: Boolean): Boolean = left.value && !landscape

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "nav_buttons_left"
}

internal fun navColumnAlignment(landscape: Boolean): Alignment.Horizontal =
    if (NavButtonsSide.onLeft(landscape)) Alignment.Start else Alignment.End

/** Where the drive's column of buttons stands: the lower right over the bar ([clearance]), or the
 *  lower left above the speed box. */
@Composable
internal fun BoxScope.navColumnPlace(landscape: Boolean, clearance: Dp): Modifier {
    val start = NavButtonsSide.onLeft(landscape)
    var bottom = if (landscape) 16.dp else clearance
    if (start) {
        val top = NavButtonsSide.cornerTop.intValue
        val height = LocalView.current.height
        if (top > 0 && height > 0) {
            val density = LocalDensity.current
            val above = with(density) { (height - top - WindowInsets.navigationBars.getBottom(density)).toDp() } + 8.dp
            bottom = maxOf(bottom, above)
        }
    }
    val edge = NavButtonLook.edge(landscape)
    return Modifier
        .align(if (start) Alignment.BottomStart else Alignment.BottomEnd)
        .navigationBarsPadding()
        .padding(start = if (start) edge else 0.dp, end = if (start) 0.dp else edge, bottom = bottom)
}
