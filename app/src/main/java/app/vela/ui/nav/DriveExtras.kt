package app.vela.ui.nav

import androidx.compose.runtime.mutableStateOf
import app.vela.core.nav.RouteExtras

/**
 * What the drive's bottom bar says beside its figures (SPEC 4.9a): how many traffic lights lie
 * ahead, and the leaf while the drive is still on the route the picker marked. Written by the nav
 * controller. A holder and not parameters: the bar is called from MapScreen, which takes no more.
 */
internal object DriveExtras {
    /** The lights on the line being driven, meters along it, and the line's length. */
    class Lights(val alongM: DoubleArray, val totalM: Double)

    val lights = mutableStateOf<Lights?>(null)

    /** The line being driven, and the one that was marked when the drive began. A reroute or a
     *  faster route is another line, which nobody compared, so the leaf goes. */
    val lineKey = mutableStateOf<String?>(null)
    val markedKey = mutableStateOf<String?>(null)

    val leaf: Boolean get() = markedKey.value != null && markedKey.value == lineKey.value

    fun clear() {
        lights.value = null
        lineKey.value = null
        markedKey.value = null
    }

    /** The lights still ahead, up to [toStopM] with a stop on the way. Null when there is nothing to
     *  say: none known, or all passed. */
    fun lightsAhead(l: Lights?, remainingM: Double, toStopM: Double? = null): Int? =
        l?.let { RouteExtras.remaining(it.alongM, it.totalM, remainingM, toStopM ?: Double.MAX_VALUE) }?.takeIf { it > 0 }
}
