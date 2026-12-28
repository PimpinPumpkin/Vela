package app.vela.core.data.camera

/**
 * Pure rules for the traffic camera viewer: the frame ledger (dedupe and caps), the poll cadence, the agencies
 * that publish history, the map thinning and the viewer's state machine. No Android types, so the numbers are
 * pinned by unit tests; `app/ui/camera` and `app/ui/map/TrafficCameraMapLayer` only carry them out.
 */

/** One kept frame: [id] names the cache file, [atMs] is the capture time (Last-Modified when the agency sends it, else fetch time). */
data class CameraFrame(val id: Long, val atMs: Long, val bytes: Int, val hash: Long)

/**
 * The rolling buffer's bookkeeping: at most [maxFrames] frames and [maxBytes] bytes, oldest dropped first.
 * A frame whose content hash is already held is a repeat and never kept, so only NEW pictures play back.
 */
class FrameLedger(val maxFrames: Int = MAX_FRAMES, val maxBytes: Long = MAX_BYTES) {
    private val held = ArrayList<CameraFrame>()
    private var nextId = 1L

    val frames: List<CameraFrame> get() = held
    val totalBytes: Long get() = held.sumOf { it.bytes.toLong() }

    class Result(val kept: CameraFrame?, val evicted: List<CameraFrame>)

    /** Offer a fetched picture. History frames arrive oldest first through [addHistory]; live ones through here. */
    fun offer(hash: Long, bytes: Int, atMs: Long): Result {
        if (held.any { it.hash == hash } || bytes <= 0 || bytes > maxBytes) return Result(null, emptyList())
        val f = CameraFrame(nextId++, atMs, bytes, hash)
        // Keep the list ordered by capture time: a history frame can land after the live one.
        val at = held.indexOfLast { it.atMs <= atMs } + 1
        held.add(at, f)
        val gone = ArrayList<CameraFrame>()
        while (held.size > maxFrames || totalBytes > maxBytes) {
            // Drop the oldest, but never the frame just added.
            val victim = if (held.first() === f) held.getOrNull(1) ?: break else held.first()
            held.remove(victim); gone.add(victim)
        }
        return Result(f, gone)
    }

    fun clear(): List<CameraFrame> { val old = ArrayList(held); held.clear(); return old }

    /** "3 frames · last 9 min" style numbers: seconds between the first and last held frame. */
    fun spanS(): Long = if (held.size < 2) 0 else (held.last().atMs - held.first().atMs) / 1000

    companion object {
        const val MAX_FRAMES = 60
        const val MAX_BYTES = 25L * 1024 * 1024

        /** FNV-1a over the bytes: cheap, and a collision only costs one skipped frame. */
        fun hashOf(b: ByteArray): Long {
            var h = -0x340d631b7bdddcdbL
            for (x in b) { h = h xor (x.toLong() and 0xff); h *= 0x100000001b3L }
            return h
        }
    }
}

/** How often to ask a still camera for a new picture. */
object CameraCadence {
    const val FLOOR_MS = 20_000L
    const val CEIL_MS = 120_000L

    /** The agency's own cadence, never faster than [FLOOR_MS]. */
    fun baseMs(refreshS: Int): Long = maxOf(FLOOR_MS, refreshS * 1000L)

    /**
     * The wait before the next request: [baseMs] after a new picture; after [misses] repeats in a row it grows
     * by half each time up to [CEIL_MS], because most agencies publish well under their stated rate.
     */
    fun nextMs(refreshS: Int, misses: Int): Long {
        var ms = baseMs(refreshS).toDouble()
        repeat(misses.coerceIn(0, 8)) { ms *= 1.5 }
        return minOf(ms.toLong(), maxOf(CEIL_MS, baseMs(refreshS)))
    }
}

/** Agencies whose history can be loaded at once, from the picture URL alone (no extra listing request). */
object CameraHistory {
    private val caltrans = Regex("^(https://cwwp2\\.dot\\.ca\\.gov/data/d\\d+/cctv/image/[^/]+)/([^/]+)\\.jpg$")
    private val tfl = Regex("^(https://s3-eu-west-1\\.amazonaws\\.com/jamcams\\.tfl\\.gov\\.uk/[^/]+)\\.jpg$")
    const val CALTRANS_FRAMES = 12

    /** Earlier frames, OLDEST first (the agency keeps twelve). Empty when the agency keeps none. */
    fun earlierFrames(url: String): List<String> {
        val m = caltrans.matchEntire(url) ?: return emptyList()
        return (CALTRANS_FRAMES downTo 1).map { "${m.groupValues[1]}/previous/${m.groupValues[2]}-$it.jpg" }
    }

    /** A short mp4 clip the agency publishes beside the still, or null. */
    fun clipUrl(url: String): String? = tfl.matchEntire(url)?.let { it.groupValues[1] + ".mp4" }
}

/** Which cameras the map draws below the street zoom: one per screen cell, live video preferred. */
object CameraThinning {
    const val MIN_ZOOM = 10f
    const val THIN_BELOW_ZOOM = 13f
    const val MAX_PINS = 450
    private const val CELL_PX = 44.0

    fun select(data: TrafficCameraDataset, ids: IntArray, zoom: Float): IntArray {
        if (zoom < MIN_ZOOM) return IntArray(0)
        if (zoom >= THIN_BELOW_ZOOM) return if (ids.size <= MAX_PINS) ids else ids.copyOf(MAX_PINS)
        val cellDeg = 360.0 * CELL_PX / (512.0 * Math.pow(2.0, zoom.toDouble()))
        val best = HashMap<Long, Int>()
        for (i in ids) {
            val k = (Math.floor(data.lat(i) / cellDeg).toLong() shl 32) xor (Math.floor(data.lng(i) / cellDeg).toLong() and 0xffffffffL)
            val cur = best[k]
            if (cur == null || (data.isLive(i) && !data.isLive(cur))) best[k] = i
        }
        val out = best.values.sorted()
        return (if (out.size > MAX_PINS) out.take(MAX_PINS) else out).toIntArray()
    }
}

/** What the viewer shows. Pure: [CameraViewerModel.reduce] is the only way it changes. */
data class CameraViewerState(
    val live: Boolean,
    val mode: Mode = Mode.LOADING,
    val frames: Int = 0,
    val spanS: Long = 0,
    val playing: Boolean = true,
    val position: Int = 0,
    val offline: Boolean = false,
    /** False for a video camera whose dataset row holds only the playlist: a failed playlist has no picture to fall back to. */
    val hasStill: Boolean = true,
) {
    enum class Mode { LOADING, VIDEO, SINGLE, PLAYBACK, UNAVAILABLE }
}

sealed interface CameraViewerEvent {
    data object Opened : CameraViewerEvent
    data object VideoStarted : CameraViewerEvent
    data object VideoFailed : CameraViewerEvent
    data class Frames(val count: Int, val spanS: Long) : CameraViewerEvent
    data object FetchFailed : CameraViewerEvent
    data class Scrub(val position: Int) : CameraViewerEvent
    data object TogglePlay : CameraViewerEvent
    data object Tick : CameraViewerEvent
}

object CameraViewerModel {
    fun initial(live: Boolean, hasStill: Boolean = !live) = CameraViewerState(live = live, hasStill = hasStill)

    fun reduce(s: CameraViewerState, e: CameraViewerEvent): CameraViewerState = when (e) {
        CameraViewerEvent.Opened -> s
        CameraViewerEvent.VideoStarted -> s.copy(mode = CameraViewerState.Mode.VIDEO)
        // A failed playlist falls back to the still pictures when the row has any; otherwise the viewer says so.
        CameraViewerEvent.VideoFailed ->
            if (!s.hasStill && s.frames == 0) s.copy(live = false, mode = CameraViewerState.Mode.UNAVAILABLE)
            else s.copy(live = false, mode = modeFor(s.frames))
        is CameraViewerEvent.Frames -> {
            val mode = if (s.mode == CameraViewerState.Mode.VIDEO) s.mode else modeFor(e.count)
            s.copy(mode = mode, frames = e.count, spanS = e.spanS, offline = false,
                position = if (mode == CameraViewerState.Mode.PLAYBACK) s.position.coerceIn(0, e.count - 1) else 0)
        }
        CameraViewerEvent.FetchFailed ->
            if (s.frames == 0 && s.mode != CameraViewerState.Mode.VIDEO) s.copy(mode = CameraViewerState.Mode.UNAVAILABLE, offline = true)
            else s.copy(offline = true)
        is CameraViewerEvent.Scrub -> if (s.frames < 2) s else s.copy(position = e.position.coerceIn(0, s.frames - 1), playing = false)
        CameraViewerEvent.TogglePlay -> if (s.frames < 2) s else s.copy(playing = !s.playing)
        CameraViewerEvent.Tick -> if (s.mode == CameraViewerState.Mode.PLAYBACK && s.playing) s.copy(position = (s.position + 1) % s.frames) else s
    }

    private fun modeFor(frames: Int) = when {
        frames <= 0 -> CameraViewerState.Mode.LOADING
        frames == 1 -> CameraViewerState.Mode.SINGLE
        else -> CameraViewerState.Mode.PLAYBACK
    }

    /** Pinned cameras poll in the foreground only: roughly this many megabytes an hour at [frameKb] per picture. */
    fun megabytesPerHour(refreshS: Int, frameKb: Int = 60): Double = 3600_000.0 / CameraCadence.baseMs(refreshS) * frameKb / 1024.0
}
