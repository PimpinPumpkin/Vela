package app.vela.ui.map

import android.util.Log
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The first streets of a start go before the work nobody waits for in that second: the camera list, the toll prices, the road
 * features of a whole region, the phone's speech engine. Side by side they keep the cores busy while the map's tiles wait for one.
 * Open from the first streets (or the first map at rest) on, for good.
 */
internal object StreetsFirst {
    /** No map, no network or a map that never rests: the work goes on. */
    const val MOST_MS = 6_000L
    private val open = MutableStateFlow(false)
    private val latch = CountDownLatch(1)

    fun drawn(what: String) {
        if (open.value) return
        open.value = true
        latch.countDown()
        Log.i("VelaStart", "$what ${android.os.SystemClock.uptimeMillis() - android.os.Process.getStartUptimeMillis()} ms after the process started")
    }

    suspend fun await(most: Long = MOST_MS) {
        if (!open.value) withTimeoutOrNull(most) { open.first { it } }
    }
}
