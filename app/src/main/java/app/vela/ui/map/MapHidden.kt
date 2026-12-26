package app.vela.ui.map

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first

/**
 * Whether nothing of the map can be seen (SPEC 4.7b, A hidden map): the glance screen of a turn
 * wake or the power saving view is up (`LockScreenNav.glance`, `LockScreenNav.saving`), a
 * Settings page covers the screen ([page]), or a page that
 * covers the whole map is open ([MapCover.wholeCovers], [CoversWholeMap]). While it is, nothing
 * is written to the map, so it draws next to nothing; the drive's arrow keeps moving underneath,
 * so the map is current the frame it shows again. It is not given a frame cap ([HeatCap]).
 */
internal object MapHidden {
    /** A Settings page covers the map. Set from the pages on screen, so it stays false while a page
     *  slides in or out over the map or a back gesture shows the map behind it. */
    val page = mutableStateOf(false)

    fun of(glance: Boolean, page: Boolean, wholeCovers: Int): Boolean = glance || page || wholeCovers > 0

    /** Whether a frame of the free-drive follow holds it at the display's rate: something [moved]
     *  that it writes to the map. On a [hidden] map it writes nothing, so it keeps its idle pace. */
    fun keepsFrameRate(moved: Boolean, hidden: Boolean): Boolean = moved && !hidden

    /** Reads snapshot state. */
    val now: Boolean
        get() = of(app.vela.ui.LockScreenNav.glance.value || app.vela.ui.LockScreenNav.saving.value, page.value, MapCover.wholeCovers.intValue)

    /** Returns at once while the map can be seen; otherwise suspends until it can: the activity
     *  started (not the screen off or another app in front) and [now] false. For a loop on a timer,
     *  which a stopped activity does not pause (a frame loop it does). */
    suspend fun awaitShown(lifecycle: Lifecycle) {
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) && !now) return
        combine(lifecycle.currentStateFlow, snapshotFlow { now }) { state, hidden ->
            state.isAtLeast(Lifecycle.State.STARTED) && !hidden
        }.first { it }
    }
}
