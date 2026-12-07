package app.vela.ui.map

import androidx.compose.runtime.mutableStateOf

/**
 * The drive's look on the map is on (SPEC 4.7b, Drive presentation): a drive runs and is not
 * paused. Off its route and while a reroute is asked it stays on, so the map does not undo the
 * drive's setup at a missed turn and redo it when the new route lands: places and shields
 * popping back at the turn, 3D buildings fading in, the traffic raster fetched, the heat cap
 * lifted. A pause turns it off: a pause has no end in sight, the car can go anywhere, and the
 * street names and places come back. Written by `NavController` with the drive's state, so it
 * is right in the background too, where `MapScreen` does not recompose.
 */
object DriveLive {
    val on = mutableStateOf(false)

    fun of(navigating: Boolean, paused: Boolean): Boolean = navigating && !paused

    fun set(navigating: Boolean, paused: Boolean) {
        val v = of(navigating, paused)
        if (on.value != v) on.value = v
    }
}
