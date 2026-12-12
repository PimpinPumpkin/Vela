package app.vela.ui

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import app.vela.core.model.Route
import app.vela.core.nav.NavSession

/**
 * The arrows drawn on the route at its turns while navigating (issue #804): whether they are
 * wanted (Settings > Navigation, on by default) and which route, step and leg they are for.
 * `NavController` writes [update] per nav tick, change-gated on the route, the step and the leg's
 * end; `VelaMapView` reads [input] directly and cuts the arrows from the line it draws
 * (`TurnArrowGeometry.arrows`), so `MapScreen` carries no new parameter.
 */
object TurnArrows {
    val on = mutableStateOf(true)

    /** The route and the step in hand the arrows are for, the end of the leg being driven
     *  ([untilM], meters along the route's line) and whether the steps are placed leg by leg. */
    class Input(val route: Route, val step: Int, val untilM: Double, val byLeg: Boolean)

    /** Null outside a drive or with the switch off. */
    val input = mutableStateOf<Input?>(null)

    private var route: Route? = null
    private var step = -1
    private var lastUntil = Double.NaN
    private var lastByLeg = true

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, true)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
        route = null // recomputed on the next tick
    }

    /**
     * The arrows stop at the next stop during a drive with stops: the turns after it, the next
     * leg's, are drawn once the stop is reached. Dial `turnArrowsByLeg` (on); off draws every turn
     * ahead and places the steps as the drive engine does.
     */
    fun byLeg(): Boolean = AppTune.on("turnArrowsByLeg", true)

    /** Where the arrows end for a drive in state [s]: the next stop's mark, or no end on the last
     *  leg, on a drive with no stop ahead, or with [byLeg] off. */
    fun untilM(s: NavSession.State, leg: Boolean = byLeg()): Double =
        if (leg) s.nextStop?.atM ?: Double.POSITIVE_INFINITY else Double.POSITIVE_INFINITY

    fun update(route: Route?, s: NavSession.State) {
        val leg = byLeg()
        val until = untilM(s, leg)
        val stepIndex = s.nav.stepIndex
        if (route === this.route && stepIndex == step && until == lastUntil && leg == lastByLeg) return
        this.route = route
        step = stepIndex
        lastUntil = until
        lastByLeg = leg
        input.value = if (route == null || !on.value) null else Input(route, stepIndex, until, leg)
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "turn_arrows_on"
}
