package app.vela.core.data.camera

import app.vela.core.data.camera.CameraRegion.Outcome
import app.vela.core.data.camera.CameraRegion.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

class CameraRegionTest {
    private val table = CameraRegion.parse("#host\tcountry\tdate\nwebcams.nyctmc.org\tUS\t2026-12-01\ndouro.pref.gifu.lg.jp\tJP\t2026-12-01\nbad line\n")
    private val nyc = "https://webcams.nyctmc.org/api/cam/image?id=1"
    private val gifu = "http://douro.pref.gifu.lg.jp:8080/x.jpg"

    @Test fun lookupMatchesTheHostIgnoringCasePortAndPath() {
        assertEquals("US", table.lookup(nyc)?.cc)
        assertEquals("JP", table.lookup(gifu)?.cc)
        assertEquals("US", table.lookup("HTTPS://WEBCAMS.NYCTMC.ORG/a")?.cc)
        assertNull(table.lookup("https://example.com/webcams.nyctmc.org"))
        assertNull(table.lookup("https://sub.webcams.nyctmc.org/a"))
        assertEquals(2, table.size)
    }

    @Test fun theBundledTableHoldsTheMeasuredHosts() {
        val t = CameraRegion.table
        assertEquals("US", t.lookup("https://www.lakecountypassage.com/x")?.cc)
        assertEquals("US", t.lookup("https://www.trimarc.org/x")?.cc)
        assertNull(t.lookup("https://cwwp2.dot.ca.gov/x"))
    }

    @Test fun timeoutOnAListedHostIsRegionLimited() {
        assertEquals(Verdict.LIMITED, CameraRegion.verdict(table.lookup(nyc), CameraRegion.outcomeOf(SocketTimeoutException())))
        assertEquals(Verdict.LIMITED, CameraRegion.verdict(table.lookup(nyc), CameraRegion.outcomeOf(ConnectException("refused"))))
    }

    private val nyc2 = "https://webcams.nyctmc.org/api/cam/image?id=2"

    @Test fun twoTimeoutsMarkTheWholeHostOneDoesNot() {
        val l = CameraRegion.Ledger(table)
        assertFalse(l.report(nyc, Outcome.TIMEOUT))
        assertNull(l.ccFor(nyc))
        assertFalse(l.report(nyc, Outcome.TIMEOUT)) // the same camera twice is still one camera
        assertTrue(l.report(nyc2, Outcome.CONNECT_FAILED))
        assertEquals("US", l.ccFor(nyc))
        assertEquals("US", l.ccFor("https://webcams.nyctmc.org/api/cam/image?id=99")) // a camera never requested
        assertNull(l.ccFor(gifu))
        assertEquals("US", CameraRegion.ccIn(l.snapshot(), nyc, table))
        assertFalse(l.report("https://webcams.nyctmc.org/api/cam/image?id=3", Outcome.TIMEOUT)) // already marked
    }

    @Test fun anOrdinaryFailureIsNotRegionLimited() {
        val e = table.lookup(nyc)
        for (o in listOf(Outcome.HTTP_ERROR, Outcome.NOT_IMAGE, Outcome.OTHER)) assertEquals(Verdict.NONE, CameraRegion.verdict(e, o))
        assertEquals(Outcome.OTHER, CameraRegion.outcomeOf(SSLHandshakeException("x")))
        assertEquals(Outcome.OTHER, CameraRegion.outcomeOf(UnknownHostException("x")))
        assertEquals(Outcome.OTHER, CameraRegion.outcomeOf(IOException("Canceled")))
        val l = CameraRegion.Ledger(table)
        assertFalse(l.report(nyc, Outcome.HTTP_ERROR))
        assertNull(l.ccFor(nyc))
    }

    @Test fun successOnAListedHostIsNormalAndClearsTheMark() {
        assertEquals(Verdict.CLEAR, CameraRegion.verdict(table.lookup(nyc), Outcome.OK))
        val l = CameraRegion.Ledger(table)
        l.report(nyc, Outcome.TIMEOUT); l.report(nyc2, Outcome.TIMEOUT)
        assertTrue(l.report(nyc2, Outcome.OK))
        assertNull(l.ccFor(nyc))
        assertFalse(l.report(nyc, Outcome.TIMEOUT)) // the earlier failures were forgotten: one more is only one
        assertTrue(l.snapshot().isEmpty())
    }

    @Test fun anUnlistedHostIsNeverMarked() {
        val l = CameraRegion.Ledger(table)
        assertFalse(l.report("https://example.com/a.jpg", Outcome.TIMEOUT))
        assertEquals(Verdict.NONE, CameraRegion.verdict(null, Outcome.TIMEOUT))
    }
}
