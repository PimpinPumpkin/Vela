package app.vela.ui.map

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** What a map layer is doing for the person who turned it on. */
internal sealed interface LayerStatus {
    object Idle : LayerStatus
    object Loading : LayerStatus
    data class Shown(val n: Int) : LayerStatus
    object EmptyHere : LayerStatus
    object ZoomIn : LayerStatus
    object Failed : LayerStatus
    object Offline : LayerStatus
}

/** The one line a status earns; the view model has its words. */
internal enum class LayerNote { ZOOM_IN, EMPTY, FAILED, OFFLINE, OFFLINE_SAVED }

internal class LayerNoteEvent(val layer: String, val note: LayerNote)

/**
 * What the layers that are fetched for the view are doing, by layer. A layer says why it cannot show once each
 * time it is turned on, and is then quiet. One that failed is asked for again at most every 10 seconds, or by
 * one tap on its tile, which then does not turn it off. Only the view that failed waits: another place is asked
 * at once, because nothing asks again when the map then rests.
 */
internal class LayerStates(private val clock: () -> Long = System::currentTimeMillis) {
    val statuses = MutableStateFlow<Map<String, LayerStatus>>(emptyMap())
    private val armed = HashSet<String>()
    private val failedAt = HashMap<String, Long>()
    private val asked = HashMap<String, DoubleArray>()
    private val tapRetried = HashSet<String>()

    fun statusOf(layer: String): LayerStatus = statuses.value[layer] ?: LayerStatus.Idle

    /** The user turned [layer] on or off. */
    fun toggled(layer: String, on: Boolean) {
        if (on) armed += layer else armed -= layer
        failedAt -= layer
        tapRetried -= layer
        set(layer, LayerStatus.Idle)
    }

    /** What came of the last look for [layer]; the line to show, if it earned one. [offline]: with no connection. */
    fun report(layer: String, status: LayerStatus, offline: Boolean = false): LayerNoteEvent? {
        set(layer, status)
        if (status == LayerStatus.Failed) failedAt[layer] = clock() else if (status != LayerStatus.Loading) failedAt -= layer
        if (status is LayerStatus.Shown) tapRetried -= layer
        if (layer !in armed) return null
        val note = when (status) {
            LayerStatus.Idle, LayerStatus.Loading -> return null
            LayerStatus.ZoomIn -> LayerNote.ZOOM_IN
            LayerStatus.EmptyHere -> LayerNote.EMPTY
            LayerStatus.Failed -> if (offline) LayerNote.OFFLINE else LayerNote.FAILED
            LayerStatus.Offline -> LayerNote.OFFLINE
            is LayerStatus.Shown -> if (offline) LayerNote.OFFLINE_SAVED else null
        }
        armed -= layer
        return note?.let { LayerNoteEvent(layer, it) }
    }

    /** False while [layer] failed less than [RETRY_MS] ago and [view] (south, west, north, east) is still that place. */
    fun mayFetch(layer: String, view: DoubleArray): Boolean {
        val at = failedAt[layer]
        if (at != null && clock() - at < RETRY_MS && asked[layer]?.let { centerIn(it, view) } != false) return false
        asked[layer] = view
        if (at == null) return true
        failedAt[layer] = clock()
        return true
    }

    /** True when a tap on [layer]'s tile was spent on trying again: it had failed, and was not retried by a tap yet. */
    fun tapRetries(layer: String): Boolean {
        if (statusOf(layer) != LayerStatus.Failed || !tapRetried.add(layer)) return false
        failedAt -= layer
        armed += layer
        return true
    }

    /** Whether the center of [view] lies in [box]; either may cross the 180th meridian (west greater than east). */
    private fun centerIn(box: DoubleArray, view: DoubleArray): Boolean {
        val lat = (view[0] + view[2]) / 2
        val mid = (view[1] + view[3] + if (view[1] > view[3]) 360.0 else 0.0) / 2
        val lng = if (mid > 180.0) mid - 360.0 else mid
        return lat in box[0]..box[2] && if (box[1] <= box[3]) lng in box[1]..box[3] else lng >= box[1] || lng <= box[3]
    }

    private fun set(layer: String, s: LayerStatus) = statuses.update { it + (layer to s) }

    private companion object {
        const val RETRY_MS = 10_000L
    }
}

internal object LayerState {
    const val PLATE_CAMERAS = "plate-cameras"
    const val SPEED_CAMERAS = "speed-cameras"

    val holder = LayerStates()
    val notes = MutableSharedFlow<LayerNoteEvent>(extraBufferCapacity = 8)

    /** Layers whose tile was tapped after they failed; the view model looks for them again. */
    val retries = MutableSharedFlow<String>(extraBufferCapacity = 8)

    fun report(layer: String, status: LayerStatus, offline: Boolean = false) {
        holder.report(layer, status, offline)?.let { notes.tryEmit(it) }
    }

    /** A tap on [layer]'s tile: looks again when it had failed, else turns it over with [set]. */
    fun tap(layer: String, on: Boolean, set: (Boolean) -> Unit) {
        if (on && holder.tapRetries(layer)) { retries.tryEmit(layer); return }
        holder.toggled(layer, !on)
        set(!on)
    }
}
