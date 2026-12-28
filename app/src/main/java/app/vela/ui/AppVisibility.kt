package app.vela.ui

import kotlinx.coroutines.flow.MutableStateFlow

/** Whether the app is on screen (MainActivity between onStart/onStop). Periodic work that only
 *  matters while the user is looking - the 30 s departure-board refresh - gates on this instead
 *  of polling from the background. Starts true so work launched before the first onStart isn't
 *  wrongly parked. */
object AppVisibility {
    val foreground = MutableStateFlow(true)

    /** Whether the phone's screen is on (MainActivity's screen on and off broadcasts). */
    val screenOn = MutableStateFlow(true)

    /** Settings drawn over the map (VelaRoot). */
    val settingsOver = MutableStateFlow(false)

    /** Closes Settings, back to the map (set by VelaRoot, which owns the pages). A link, a share or
     *  a pinned trip from outside calls it. */
    var closePages: (() -> Unit)? = null

    /** What covers the drive's map, as a recorded drive's `view:` note says it: the turn wake's
     *  glance screen, the picture-in-picture window, Settings, or nothing. */
    fun view(settings: Boolean, glance: Boolean, pip: Boolean): String = when {
        glance -> "view: turn glance"
        pip -> "view: picture in picture"
        settings -> "view: Settings over the map"
        else -> "view: map"
    }
}
