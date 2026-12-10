package app.vela.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The default-network callback brings the connection back only when it comes back (SPEC 4.6,
 * Rechecks and faster routes). A phone online the whole time gets `onCapabilitiesChanged` for
 * every signal and bandwidth change, each validated, and every one of them used to ask the drive
 * to re-check at once.
 */
class ValidatedEdgeTest {
    @Test fun `signal ticks on a validated network ask once`() {
        val edge = ValidatedEdge()
        assertTrue("the first validated network", edge.back(validated = true))
        val asks = (1..40).count { edge.back(validated = true) }
        assertEquals("forty capability ticks, the network never left", 0, asks)
    }

    @Test fun `lost and back asks again`() {
        val edge = ValidatedEdge()
        edge.back(true)
        assertFalse("lost", edge.back(validated = false))
        assertTrue("available again", edge.back(validated = true))
        assertFalse(edge.back(validated = true))
    }

    @Test fun `not validated then validated asks`() {
        val edge = ValidatedEdge()
        assertFalse("a captive portal", edge.back(validated = false))
        assertFalse(edge.back(validated = false))
        assertTrue(edge.back(validated = true))
    }

    @Test fun `a blocked app is unusable until unblocked`() {
        val edge = ValidatedEdge()
        edge.back(true)
        assertFalse("blocked", edge.back(validated = true, blockedNow = true))
        assertFalse("a tick while blocked", edge.back(validated = true))
        assertTrue("unblocked", edge.back(validated = true, blockedNow = false))
        assertFalse(edge.back(validated = true))
    }
}
