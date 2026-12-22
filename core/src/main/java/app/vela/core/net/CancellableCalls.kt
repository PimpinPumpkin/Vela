package app.vela.core.net

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import okhttp3.Call
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Runs blocking HTTP work that hands each call it starts to its argument, and cancels the call when
 * this coroutine is canceled. A coroutine that waits in `Call.execute` does not notice its own
 * cancellation: a superseded fetch of several megabytes otherwise loads and is read to the end.
 */
suspend fun <T> cancellingCalls(work: ((Call) -> Unit) -> T): T = coroutineScope {
    val call = AtomicReference<Call?>(null)
    val over = AtomicBoolean(false)
    val watch = launch(start = CoroutineStart.UNDISPATCHED) {
        try {
            awaitCancellation()
        } finally {
            over.set(true)
            call.get()?.cancel()
        }
    }
    try {
        work { c ->
            call.set(c)
            if (over.get()) c.cancel()
        }
    } finally {
        watch.cancel()
    }
}
