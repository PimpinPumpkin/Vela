package app.vela.core.net

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NetHealthTest {

    @Test
    fun aFailureThatTookLongCountsWhateverItsType() {
        // A dropped packet ends in the call timeout, reported as a plain InterruptedIOException.
        assertTrue(NetHealth.unreachable(java.io.InterruptedIOException("timeout"), 12_000))
        assertTrue(NetHealth.unreachable(java.net.ConnectException("refused"), 20))
        // A request canceled a moment after it went out says nothing about the link.
        assertFalse(NetHealth.unreachable(java.io.IOException("Canceled"), 300))
    }

    @Test
    fun linkDownHoldsUntilSomethingAnswersOrItAges() {
        NetHealth.networkChanged(0)
        NetHealth.record()
        val failedAt = System.currentTimeMillis() + 1
        NetHealth.noteUnreachable(failedAt)
        assertTrue(NetHealth.linkDown(failedAt + 1_000))
        assertFalse(NetHealth.linkDown(failedAt + NetHealth.LINK_DOWN_HOLD_MS + 1))
        Thread.sleep(5)
        NetHealth.record()
        assertFalse(NetHealth.linkDown(failedAt + 1_000))
    }

    @Test
    fun aNewNetworkClearsTheFailuresBeforeIt() {
        NetHealth.networkChanged(0)
        NetHealth.record()
        val failedAt = System.currentTimeMillis() + 10
        NetHealth.noteUnreachable(failedAt)
        assertTrue(NetHealth.linkDown(failedAt + 1))
        NetHealth.networkChanged(failedAt + 1)
        assertFalse(NetHealth.linkDown(failedAt + 2))
        NetHealth.noteUnreachable(failedAt + 3)
        assertTrue(NetHealth.linkDown(failedAt + 4))
    }
}
