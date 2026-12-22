package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LayerStateTest {
    private var now = 0L
    private val s = LayerStates { now }
    private fun note(status: LayerStatus, offline: Boolean = false) = s.report("speed-cameras", status, offline)?.note

    @Test fun aLayerSaysWhyItCannotShowOncePerTurningOn() {
        s.toggled("speed-cameras", true)
        assertNull(note(LayerStatus.Loading))
        assertEquals(LayerNote.ZOOM_IN, note(LayerStatus.ZoomIn))
        assertNull(note(LayerStatus.ZoomIn))
        assertNull(note(LayerStatus.EmptyHere))
        s.toggled("speed-cameras", false)
        s.toggled("speed-cameras", true)
        assertEquals(LayerNote.EMPTY, note(LayerStatus.EmptyHere))
    }

    @Test fun aLayerThatShowsIsQuiet() {
        s.toggled("speed-cameras", true)
        assertNull(note(LayerStatus.Shown(9)))
        assertNull(note(LayerStatus.EmptyHere))
        assertEquals(LayerStatus.EmptyHere, s.statusOf("speed-cameras"))
    }

    @Test fun aLayerTheUserDidNotTurnOnNowIsQuiet() {
        assertNull(note(LayerStatus.Failed))
    }

    @Test fun withNoConnectionItSaysSo() {
        s.toggled("speed-cameras", true)
        assertEquals(LayerNote.OFFLINE, note(LayerStatus.Failed, offline = true))
        s.toggled("speed-cameras", true)
        assertEquals(LayerNote.OFFLINE_SAVED, note(LayerStatus.Shown(4), offline = true))
    }

    @Test fun aFailedLayerIsAskedForAtMostEveryTenSeconds() {
        s.toggled("speed-cameras", true)
        now = 1_000
        note(LayerStatus.Failed)
        assertFalse(s.mayFetch("speed-cameras"))
        now = 10_999
        assertFalse(s.mayFetch("speed-cameras"))
        now = 11_000
        assertTrue(s.mayFetch("speed-cameras"))
        now = 12_000
        assertFalse(s.mayFetch("speed-cameras"))
        note(LayerStatus.Shown(1))
        assertTrue(s.mayFetch("speed-cameras"))
    }

    @Test fun oneTapOnAFailedLayerTriesAgainAndTheNextTurnsItOff() {
        s.toggled("speed-cameras", true)
        assertFalse(s.tapRetries("speed-cameras"))
        note(LayerStatus.Failed)
        assertTrue(s.tapRetries("speed-cameras"))
        assertTrue(s.mayFetch("speed-cameras"))
        assertEquals(LayerNote.FAILED, note(LayerStatus.Failed))
        assertFalse(s.tapRetries("speed-cameras"))
    }
}
