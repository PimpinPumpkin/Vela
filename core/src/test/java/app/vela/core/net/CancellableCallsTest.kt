package app.vela.core.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A fetch nobody waits for any more lets go of its connection. */
class CancellableCallsTest {
    private val http = OkHttpClient()
    private fun call() = http.newCall(Request.Builder().url("http://127.0.0.1:9/").build())

    @Test fun `canceled while it blocks, the call is canceled at once`() = runBlocking {
        val c = call()
        val started = java.util.concurrent.CountDownLatch(1)
        val job = launch(Dispatchers.IO) {
            cancellingCalls { onCall ->
                onCall(c)
                started.countDown()
                // As Call.execute: deaf to the coroutine, awake when the call is canceled.
                val until = System.currentTimeMillis() + 5_000
                while (!c.isCanceled() && System.currentTimeMillis() < until) Thread.sleep(5)
            }
        }
        started.await()
        val t0 = System.currentTimeMillis()
        job.cancelAndJoin()
        assertTrue(c.isCanceled())
        assertTrue(System.currentTimeMillis() - t0 < 2_000)
    }

    @Test fun `a call started after that is canceled too, and an ordinary one gives its answer`() = runBlocking {
        val late = call()
        val job = launch(Dispatchers.IO) { cancellingCalls { onCall -> Thread.sleep(200); onCall(late) } }
        delay(50)
        job.cancelAndJoin()
        assertTrue(late.isCanceled())
        assertEquals(7, cancellingCalls { onCall -> onCall(call()); 7 })
    }
}
