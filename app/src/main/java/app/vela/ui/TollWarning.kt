package app.vela.ui

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import app.vela.core.model.TollNote
import app.vela.core.model.TravelMode

/**
 * "Warn before a route with tolls" (issue #909). Off by default. On, Start asks first on a drive
 * whose route has tolls: Avoid tolls this trip, which leaves the saved Avoid tolls toggle alone, or
 * Continue ([app.vela.ui.place.tollCheckedStart]). The car starts a drive without asking.
 */
object TollWarning {
    val on = mutableStateOf(false)

    /** A Start that did not come through the chooser's button (the place sheet's Start, a link set
     *  to start a drive) decided to ask: the chooser's gate shows the question. */
    val askNow = mutableStateOf(false)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, false)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    /**
     * Whether Start asks first. [tolls] is the route's toll note ([app.vela.core.nav.TollCompare])
     * and [priced] says the toll file prices the route ([app.vela.core.data.Tolls]). A route with
     * neither is not asked about: nothing says it has tolls. Drives only, and never with Avoid
     * tolls already on.
     */
    fun shouldAsk(on: Boolean, mode: TravelMode, avoidTolls: Boolean, tolls: TollNote?, priced: Boolean): Boolean =
        on && mode == TravelMode.DRIVE && !avoidTolls && (priced || tolls == TollNote.MAY_HAVE_TOLLS)

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "toll_warning"
}
