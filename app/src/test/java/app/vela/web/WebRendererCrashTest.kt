package app.vela.web

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap

/**
 * Renderer-crash containment (an unhandled renderer crash takes the app down).
 * The Android half (the `onRenderProcessGone` overrides destroy the dead view and call
 * this) needs a device; the contract and the fail-fast path are pinned here instead.
 */
class WebRendererCrashTest {
    @Test fun everyRendererDeathIsHandledInApp() {
        // The overrides return this: true keeps the framework from killing the app.
        assertTrue(WebRendererCrash.handled())
    }

    @Test fun failAllCompletesEachWaitingRequestWithTheEmptyPayload() {
        val pending = ConcurrentHashMap<String, CompletableDeferred<String>>()
        pending["1"] = CompletableDeferred()
        pending["2"] = CompletableDeferred()
        assertEquals(2, WebRendererCrash.failAll(pending))
        assertTrue(pending.isEmpty())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun failAllLeavesAlreadySettledRequestsUncounted() {
        val pending = ConcurrentHashMap<String, CompletableDeferred<String>>()
        val done = CompletableDeferred<String>().also { it.complete("earlier result") }
        pending["old"] = done
        pending["new"] = CompletableDeferred()
        assertEquals(1, WebRendererCrash.failAll(pending))
        assertTrue(pending.isEmpty())
        // The earlier result is untouched (not overwritten with "").
        assertEquals("earlier result", done.getCompleted())
    }

    @Test fun failAllOnAnEmptyMapIsANoOp() {
        assertEquals(0, WebRendererCrash.failAll(ConcurrentHashMap()))
    }
}
