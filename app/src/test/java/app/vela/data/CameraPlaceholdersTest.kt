package app.vela.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraPlaceholdersTest {
    @Test fun oneCameraRepeatingItselfIsNotAPlaceholder() {
        val l = PlaceholderLedger(3)
        repeat(5) { l.observe("ak", 42L, "https://a/1.jpg") }
        assertFalse(l.isPlaceholder("ak", 42L))
    }

    @Test fun theSameImageFromThreeCamerasOfOneOperatorIsAPlaceholder() {
        val l = PlaceholderLedger(3)
        l.observe("ak", 42L, "https://a/1.jpg"); l.observe("ak", 42L, "https://a/2.jpg")
        assertFalse(l.isPlaceholder("ak", 42L))
        l.observe("ak", 42L, "https://a/3.jpg")
        assertTrue(l.isPlaceholder("ak", 42L))
        assertFalse(l.isPlaceholder("fl", 42L)) // another operator's image is not judged by it
        assertFalse(l.isPlaceholder("ak", 43L))
    }

    @Test fun theLedgerSurvivesTheFileRoundTripAndStaysBounded() {
        val l = PlaceholderLedger(2, maxEntries = 3)
        for (i in 1..6) l.observe("s", i.toLong(), "u1")
        assertEquals(3, l.lines().size)
        val a = PlaceholderLedger(2)
        a.observe("s", -5L, "u1"); a.observe("s", -5L, "u2")
        val b = PlaceholderLedger(2)
        b.load(a.lines())
        assertTrue(b.isPlaceholder("s", -5L))
    }
}
