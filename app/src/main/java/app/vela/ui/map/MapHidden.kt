package app.vela.ui.map

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first

/**
 * Whether nothing of the map can be seen (SPEC 4.7b, Idle and background cost): the glance screen
 * of a turn wake is up (`LockScreenNav.glance`), a Settings page covers the screen ([page]), or a
 * page that covers the whole map is open ([MapCover.wholeCovers], the search page). While it is,
 * the map draws at most [HeatCap.HIDDEN_MAX_FPS] frames a second and its loops write nothing to
 * it; the drive's arrow keeps moving underneath, so the map is current the frame it shows again.
 */
internal object MapHidden {
    /** A Settings page covers the map. Set from the pages on screen, so it stays false while a page
     *  slides in or out over the map or a back gesture shows the map behind it. */
    val page = mutableStateOf(false)

    fun of(glance: Boolean, page: Boolean, wholeCovers: Int): Boolean = glance || page || wholeCovers > 0

    /** Reads snapshot state. */
    val now: Boolean
        get() = of(app.vela.ui.LockScreenNav.glance.value, page.value, MapCover.wholeCovers.intValue)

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
