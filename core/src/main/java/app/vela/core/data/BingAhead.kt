package app.vela.core.data

import app.vela.core.model.LatLng
import app.vela.core.model.StreetViewLink
import app.vela.core.model.StreetViewPano
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.math.abs

/**
 * Bing's next pictures along the way, listed and built small before you step there (SPEC 10.7), so a
 * step is a picture swap. [P] is the picture. A caller gets a [copy] of what is kept and may [free] it.
 */
class BingAhead<P : Any>(
    private val scope: CoroutineScope,
    private val list: suspend (at: LatLng, panoId: String) -> StreetViewPano?,
    private val build: suspend (panoId: String) -> P?,
    private val copy: (P) -> P,
    private val free: (P) -> Unit,
    private val keep: Int = KEEP,
) {
    private val lock = Any()
    private val pictures = LinkedHashMap<String, P>(16, 0.75f, true)
    private val building = HashMap<String, Job>()
    private val panos = LinkedHashMap<String, StreetViewPano>(16, 0.75f, true)
    private val gate = Semaphore(AT_ONCE)
    private var chain: Job? = null

    /** A pano listed earlier, so a step to it asks for no list. */
    fun pano(panoId: String): StreetViewPano? = synchronized(lock) { panos[panoId] }

    /** A copy of a picture already built, or null. */
    fun ready(panoId: String): P? = synchronized(lock) { pictures[panoId]?.let(copy) }

    /** The picture you are waiting for: the kept one, else the build under way, else one built now. */
    suspend fun picture(panoId: String): P? {
        ready(panoId)?.let { return it }
        start(panoId, inTurn = false)?.join()
        return ready(panoId)
    }

    /**
     * Lists and builds the pictures ahead of [pano]: [DEPTH] of them along [facingDeg] after a step
     * (along the drive when no arrow points that way), and half as many each way along the drive with
     * no [facingDeg], as when the viewer opens.
     */
    fun walk(pano: StreetViewPano, facingDeg: Double?) {
        chain?.cancel()
        remember(pano)
        val ways = if (facingDeg == null) {
            listOf(pano.headingDeg to DEPTH / 2, pano.headingDeg + 180.0 to DEPTH / 2)
        } else {
            listOf((if (aligned(pano.neighbors, facingDeg) != null) facingDeg else pano.headingDeg) to DEPTH)
        }
        chain = scope.launch {
            for ((heading, depth) in ways) {
                var from = pano
                var dir = heading
                for (i in 0 until depth) {
                    val link = aligned(from.neighbors, dir) ?: break
                    val next = pano(link.panoId)
                        ?: quietly { list(LatLng(link.lat, link.lng), link.panoId) }?.also { remember(it) }
                        ?: break
                    start(next.panoId, inTurn = true)
                    from = next
                    dir = link.bearingDeg
                }
            }
        }
    }

    /** Stops the builds and frees every picture (the viewer closed). */
    fun release() {
        chain?.cancel()
        synchronized(lock) {
            building.values.toList().forEach { it.cancel() }
            building.clear()
            pictures.values.forEach(free)
            pictures.clear()
            panos.clear()
        }
    }

    /** The build of [panoId], started unless it is kept or under way. [inTurn] ones wait for a place. */
    private fun start(panoId: String, inTurn: Boolean): Job? = synchronized(lock) {
        // Read, not just looked up: a picture ahead counts as used, so the ones behind you go first.
        if (pictures[panoId] != null) return null
        building[panoId]?.let { return it }
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val made = quietly { if (inTurn) gate.withPermit { build(panoId) } else build(panoId) }
            synchronized(lock) {
                // Not ours any more after release(): the picture is dropped.
                if (building[panoId] !== coroutineContext[Job]) made?.let(free)
                else {
                    building.remove(panoId)
                    if (made != null) store(panoId, made)
                }
            }
        }
        building[panoId] = job
        job.start()
        job
    }

    private fun store(panoId: String, picture: P) {
        pictures.put(panoId, picture)?.let(free)
        val oldest = pictures.values.iterator()
        while (pictures.size > keep && oldest.hasNext()) {
            free(oldest.next())
            oldest.remove()
        }
    }

    private fun remember(pano: StreetViewPano): Unit = synchronized(lock) {
        panos[pano.panoId] = pano
        val oldest = panos.values.iterator()
        while (panos.size > PANOS && oldest.hasNext()) {
            oldest.next()
            oldest.remove()
        }
    }

    private suspend fun <T> quietly(block: suspend () -> T?): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        null
    }

    companion object {
        /** Pictures built ahead of you. */
        const val DEPTH = 6

        /** Small pictures kept, 2 MB each. */
        const val KEEP = 8
        private const val AT_ONCE = 3
        private const val PANOS = 96
        private const val MAX_OFF_DEG = 60.0

        /** The arrow closest to [facingDeg], when one is within [MAX_OFF_DEG] of it. */
        internal fun aligned(links: List<StreetViewLink>, facingDeg: Double): StreetViewLink? {
            fun off(l: StreetViewLink) = abs((l.bearingDeg - facingDeg).mod(360.0).let { if (it > 180.0) it - 360.0 else it })
            return links.minByOrNull(::off)?.takeIf { off(it) <= MAX_OFF_DEG }
        }
    }
}
