package app.vela.ui.map

import app.vela.core.indoor.IndoorFloor
import app.vela.core.indoor.IndoorFloors
import app.vela.core.indoor.IndoorRepository
import app.vela.core.indoor.IndoorVenue
import app.vela.core.model.LatLng
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * What the indoor overlay is doing right now: the venue in view (null when none was found), the floor
 * showing, and whether the camera is close enough for it to draw ([shown]: zoomed in to [IndoorLayer.MIN_ZOOM] with the camera
 * over the venue). Kept outside the big map state so a floor tap never recomposes the map screen.
 */
data class IndoorUi(
    val venue: IndoorVenue? = null,
    val level: String? = null,
    val shown: Boolean = false,
) {
    /** The selector's floors top to bottom (highest first), fractional technical levels folded in ([IndoorFloors]). */
    val floors: List<IndoorFloor> by lazy { venue?.let { IndoorFloors.of(it) }.orEmpty() }

    private val mappedLevels: Int
        get() = venue?.levels?.count { it.rooms.isNotEmpty() || it.corridors.isNotEmpty() } ?: 0

    /** Anything to draw: a venue with mapped interior geometry (rooms or corridors), never a bare footprint with POI level tags. */
    val drawable: Boolean get() = shown && mappedLevels >= 1

    /** The pill needs a choice to offer: two mapped floors or more, and only while the interior shows. */
    val selectorVisible: Boolean get() = drawable && mappedLevels >= 2 && floors.size >= 2

    companion object {
        /** The floor to open on: the entrance level, else ground ("0"), else the lowest; as the floor showing it. */
        fun defaultLevel(v: IndoorVenue): String? {
            val ref = v.defaultLevelRef?.takeIf { v.level(it) != null }
                ?: v.level("0")?.ref
                ?: v.levels.minByOrNull { it.ordinal }?.ref
            return IndoorFloors.floorOf(IndoorFloors.of(v), ref) ?: ref
        }
    }
}

/**
 * Owns the indoor state for one map: asks [IndoorRepository] for the venue under the camera (never
 * more than one request in flight, never twice for the same ~100 m cell within [PROBE_GAP_MS]) and
 * holds the selected floor per venue. The map view calls [probe] from a debounced camera poll and
 * [setShown]; the floor selector calls [selectLevel].
 */
class IndoorController(
    private val repo: IndoorRepository,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow(IndoorUi())
    val state: StateFlow<IndoorUi> = _state.asStateFlow()

    private val chosen = HashMap<String, String>()
    private var job: Job? = null
    private var lastCell: String? = null
    private var lastProbeMs = 0L

    /** False when [probe] at this point would return without doing anything, so the caller can
     *  skip the rendered-feature query that decides whether to call it. */
    fun wantsProbe(lat: Double, lng: Double, nowMs: Long = System.currentTimeMillis()): Boolean {
        _state.value.venue?.let { if (IndoorLayer.near(it, LatLng(lat, lng))) return false }
        if (job?.isActive == true) return false
        val cell = "${Math.floor(lat * 1000).toLong()},${Math.floor(lng * 1000).toLong()}"
        return !(cell == lastCell && nowMs - lastProbeMs < PROBE_GAP_MS)
    }

    /** Looks for a venue at the camera center unless the venue already held covers it. */
    fun probe(lat: Double, lng: Double, nowMs: Long = System.currentTimeMillis()) {
        val here = LatLng(lat, lng)
        _state.value.venue?.let { if (IndoorLayer.near(it, here)) return }
        if (job?.isActive == true) return
        val cell = "${Math.floor(lat * 1000).toLong()},${Math.floor(lng * 1000).toLong()}"
        if (cell == lastCell && nowMs - lastProbeMs < PROBE_GAP_MS) return
        lastCell = cell
        lastProbeMs = nowMs
        job = scope.launch {
            val v = runCatching { repo.venueAt(lat, lng) }.getOrNull() ?: return@launch
            val floors = IndoorFloors.of(v)
            _state.update { it.copy(venue = v, level = chosen[v.id]?.takeIf { r -> floors.any { f -> f.ref == r } } ?: IndoorUi.defaultLevel(v)) }
        }
    }

    fun setShown(on: Boolean) {
        if (_state.value.shown != on) _state.update { it.copy(shown = on) }
    }

    /** A tap on the selector: swap the floor (the layers only change a filter, nothing is fetched). */
    fun selectLevel(ref: String) {
        val ui = _state.value
        if (ui.venue == null || ui.floors.none { it.ref == ref }) return
        val v = ui.venue
        chosen[v.id] = ref
        _state.update { it.copy(level = ref) }
    }

    companion object {
        const val PROBE_GAP_MS = 20_000L
    }
}
