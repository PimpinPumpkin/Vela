package app.vela.ui.map

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.TravelMode
import app.vela.core.model.distanceTo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async

/**
 * The drive to the open place page's place, asked for once before Directions is tapped ([ask], one Google request). One answer is
 * kept, for [KEEP_MS] or [KEEP_M] of the start; a request under way is joined, never doubled. Main thread only.
 */
internal class DriveAhead(private val scope: CoroutineScope, private val now: () -> Long, private val ask: suspend (LatLng, LatLng, Int) -> List<Route>) {
    class Answer(val origin: LatLng, val dest: LatLng, val avoid: Int, val atMs: Long) {
        lateinit var reply: Deferred<List<Route>>
            internal set
        /** The routes once they are in; empty when Google named none or the request failed. */
        var routes: List<Route>? = null
            internal set
    }

    private var kept: Answer? = null

    private fun same(origin: LatLng, dest: LatLng, avoid: Int): Answer? = kept?.takeIf {
        it.avoid == avoid && now() - it.atMs in 0..KEEP_MS && it.dest.distanceTo(dest) <= SAME_DEST_M && it.origin.distanceTo(origin) <= KEEP_M
    }

    /** What the planner can use: routes that are in, or a request under way. */
    fun find(origin: LatLng, dest: LatLng, avoid: Int): Answer? = same(origin, dest, avoid)?.takeIf { it.routes?.isEmpty() != true }

    /** The kept answer for this drive, else a new request; another drive's is dropped. */
    fun get(origin: LatLng, dest: LatLng, avoid: Int): Answer {
        same(origin, dest, avoid)?.let { return it }
        kept?.reply?.cancel()
        val a = Answer(origin, dest, avoid, now())
        kept = a
        a.reply = scope.async {
            val got = try { ask(origin, dest, avoid) } catch (e: CancellationException) { throw e } catch (e: Exception) { emptyList() }
            got.also { a.routes = it }
        }
        return a
    }

    companion object {
        const val KEEP_MS = 5 * 60_000L
        const val KEEP_M = 150.0
        private const val SAME_DEST_M = 30.0
        /** A trip this long in a straight line has a reply of several MB: not asked before it is wanted. */
        private const val FAR_M = 500_000.0
        /** From this speed the user is under way, and the planned start moves. */
        private const val MOVING_MPS = 5f

        fun avoidKey(tolls: Boolean, highways: Boolean, ferries: Boolean): Int = (if (tolls) 1 else 0) or (if (highways) 2 else 0) or (if (ferries) 4 else 0)

        /** Whether an open place page may ask: the last way was by car, a known start, online, Google on, no Low data, not under way, and no very long trip. */
        fun allowed(lastMode: TravelMode, lowData: Boolean, google: Boolean, offline: Boolean, origin: LatLng?, dest: LatLng, speedMps: Float): Boolean =
            lastMode == TravelMode.DRIVE && !lowData && google && !offline && origin != null && speedMps < MOVING_MPS && origin.distanceTo(dest) < FAR_M
    }
}

/** "Get the drive as a place opens" (Settings > Places, on by default). */
object DriveAheadPref {
    val on = mutableStateOf(true)

    fun init(context: Context) { on.value = prefs(context).getBoolean(KEY, true) }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "route_with_place"
}
