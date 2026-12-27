package app.vela.ui.map

import androidx.compose.runtime.mutableStateOf
import app.vela.core.model.Place
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * With Google off, a result card that still lacks a rating or photo once the list's own answer is in asks for its place
 * when it comes on screen (SPEC 5.9). The view model does the work ([fetch]). A card asks once at a time.
 *
 * A row found closed for good does not leave the list at once ([ClosedRowExit]): it is [closed] until the list is still,
 * then [exiting] while it fades and collapses, and only then does [finish] hand its id to the view model ([drop]).
 */
object ResultRowLookup {
    /** Set by the view model. */
    @Volatile var fetch: (suspend (Place) -> Unit)? = null

    /** Set by the view model: removes the rows from the results. */
    @Volatile var drop: ((Set<String>) -> Unit)? = null

    /** Rows found closed for good that still wait for the list to settle. */
    val closed = mutableStateOf<Set<String>>(emptySet())

    /** Rows whose exit animation is running. */
    val exiting = mutableStateOf<Set<String>>(emptySet())

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val inFlight = HashSet<String>()

    fun want(place: Place) {
        if (!app.vela.ui.GoogleFree.on.value) return
        if (place.id in closed.value || place.id in exiting.value) return
        val f = fetch ?: return
        if (!inFlight.add(place.id)) return
        scope.launch {
            try { f(place) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { } finally { inFlight.remove(place.id) }
        }
    }

    fun markClosed(id: String) {
        if (id !in closed.value && id !in exiting.value) closed.value = closed.value + id
    }

    /** The list has settled: these rows are on screen and leave with the exit animation. */
    fun startExit(ids: Set<String>) {
        if (ids.isEmpty()) return
        closed.value = closed.value - ids
        exiting.value = exiting.value + ids
    }

    /** These rows are gone from the screen (their exit ended, or they were not on screen): remove them from the results. */
    fun finish(ids: Set<String>) {
        if (ids.isEmpty()) return
        closed.value = closed.value - ids
        exiting.value = exiting.value - ids
        drop?.invoke(ids)
    }
}

/**
 * When a row found closed for good may leave the list: never while it scrolls, since the rows below would move under the
 * finger. Once the list has been still for [SETTLE_MS], a row on screen fades and collapses, and one that is not on
 * screen goes at once.
 */
object ClosedRowExit {
    const val SETTLE_MS = 300L

    /** The rows allowed to start leaving now: all of them when the list is still, none while it scrolls. */
    fun ready(pending: Set<String>, scrolling: Boolean): Set<String> = if (scrolling) emptySet() else pending

    /** [ready] split into the rows to animate (on screen, by their list key) and the rows to drop without animation. */
    fun split(ready: Set<String>, visibleKeys: Set<Any?>): Pair<Set<String>, Set<String>> {
        val animate = ready.filterTo(HashSet()) { it in visibleKeys }
        return animate to (ready - animate)
    }
}
