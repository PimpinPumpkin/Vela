package app.vela.offline

import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicInteger

/**
 * What else the map asks the network for waits for the street tiles that are on their way: ground and roads come before the
 * names of places, houses and overlays. Letters and signs do not wait, a tile is drawn only once its names have theirs. A wait
 * ends after [waitMs] at the latest, and few wait at a time, since each holds one of MapLibre's places.
 */
internal class StreetsBeforeNames(private val waitMs: Long = WAIT_MS, private val stepMs: Long = 80L) : Interceptor {
    private val flying = AtomicInteger()
    private val waiting = Semaphore(MOST_WAITING)

    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request()
        if (req.url.host == HOST) {
            if (!TILE_PATH.containsMatchIn(req.url.encodedPath)) return chain.proceed(req)
            flying.incrementAndGet()
            try {
                return chain.proceed(req)
            } finally {
                flying.decrementAndGet()
            }
        }
        val path = req.url.encodedPath
        if (flying.get() > 0 && !path.endsWith(".pbf") && "sprite" !in path && waiting.tryAcquire()) {
            try {
                val end = System.nanoTime() + waitMs * 1_000_000
                do {
                    if (chain.call().isCanceled()) throw IOException("Canceled")
                    Thread.sleep(stepMs)
                } while (flying.get() > 0 && System.nanoTime() < end)
            } finally {
                waiting.release()
            }
        }
        return chain.proceed(req)
    }

    private companion object {
        const val HOST = "tiles.openfreemap.org"
        val TILE_PATH = Regex("""^/(?:backup_)?planet/[^/]+/\d+/\d+/\d+\.pbf$""")
        const val WAIT_MS = 2_000L
        const val MOST_WAITING = 6
    }
}
