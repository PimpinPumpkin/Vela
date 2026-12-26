package app.vela.core.safety

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException

/** A cancelled or closed request is not logged as an http failure; a real network failure still is. */
class SafetyHttpCancelLogTest {
    private val f = OkHttpSafetyHttp.Companion

    @Test fun `a cancelled call is never a failure line`() {
        assertTrue(f.isCancelledFailure(true, IOException("anything")))
    }

    @Test fun `closed and cancelled messages are not failures`() {
        assertTrue(f.isCancelledFailure(false, IOException("Canceled")))
        assertTrue(f.isCancelledFailure(false, java.net.SocketException("Socket closed")))
        assertTrue(f.isCancelledFailure(false, java.net.SocketException("Socket is closed")))
        assertTrue(f.isCancelledFailure(false, IOException("stream was reset: CANCEL")))
    }

    @Test fun `real network failures are still logged`() {
        assertFalse(f.isCancelledFailure(false, ConnectException("Failed to connect to data.sfgov.org")))
        assertFalse(f.isCancelledFailure(false, SocketTimeoutException("timeout")))
        assertFalse(f.isCancelledFailure(false, IOException()))
    }
}
