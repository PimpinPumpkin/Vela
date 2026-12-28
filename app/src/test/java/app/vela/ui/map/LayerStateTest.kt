package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LayerStateTest {
    private var now = 0L
    private val s = LayerStates { now }
    private val davis = doubleArrayOf(38.51, -121.77, 38.58, -121.71)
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
        assertFalse(s.mayFetch("speed-cameras", davis))
        now = 10_999
        assertFalse(s.mayFetch("speed-cameras", davis))
        now = 11_000
        assertTrue(s.mayFetch("speed-cameras", davis))
        now = 12_000
        assertFalse(s.mayFetch("speed-cameras", davis))
        note(LayerStatus.Shown(1))
        assertTrue(s.mayFetch("speed-cameras", davis))
    }

    private fun onlyTheFailedViewWaits(layer: String) {
        val near = doubleArrayOf(38.52, -121.76, 38.59, -121.70)
        val sacramento = doubleArrayOf(38.52, -121.50, 38.60, -121.44)
        assertTrue(s.mayFetch(layer, davis))
        now = 1_000
        s.report(layer, LayerStatus.Failed)
        now = 2_000
        assertFalse(s.mayFetch(layer, near))
        assertTrue(s.mayFetch(layer, sacramento))
        s.report(layer, LayerStatus.Failed)
        now = 3_000
        assertFalse(s.mayFetch(layer, sacramento))
        now = 12_000
        assertTrue(s.mayFetch(layer, sacramento))
    }

    @Test fun speedCamerasOnlyHoldBackTheViewThatFailed() = onlyTheFailedViewWaits(LayerState.SPEED_CAMERAS)

    @Test fun plateCamerasOnlyHoldBackTheViewThatFailed() = onlyTheFailedViewWaits(LayerState.PLATE_CAMERAS)

    @Test fun oneTapOnAFailedLayerTriesAgainAndTheNextTurnsItOff() {
        s.toggled("speed-cameras", true)
        assertFalse(s.tapRetries("speed-cameras"))
        note(LayerStatus.Failed)
        assertTrue(s.tapRetries("speed-cameras"))
        assertTrue(s.mayFetch("speed-cameras", davis))
        assertEquals(LayerNote.FAILED, note(LayerStatus.Failed))
        assertFalse(s.tapRetries("speed-cameras"))
    }
}
