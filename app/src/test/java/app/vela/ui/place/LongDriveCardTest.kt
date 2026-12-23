package app.vela.ui.place

import app.vela.core.data.TripBundles
import app.vela.core.model.LatLng
import app.vela.core.model.TravelMode
import app.vela.core.model.TripPiece
import app.vela.core.model.TripPieceKind
import app.vela.core.model.TripPieceReason
import app.vela.core.model.TripPieceStatus
import app.vela.ui.map.TripSaveUi
import app.vela.ui.map.TripSaver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The offline card of a long drive: when it is offered, what it says about a save, and that a long trip's saved map has no holes. */
class LongDriveCardTest {
    private fun phase(
        mode: TravelMode = TravelMode.DRIVE, meters: Double = 565_000.0, offline: Boolean = false, hidden: Boolean = false, saved: Boolean = false, save: TripSaveUi? = null,
    ) = LongDriveOffer.phase(mode, meters, offline, hidden, saved, save, "Lodge")

    private fun save(done: Boolean, map: TripPiece = TripPiece(TripPieceKind.MAP, TripPieceStatus.SAVED), name: String = "Lodge") =
        TripSaveUi("id", name, TripBundles.withPiece(TripBundles.withPiece(TripBundles.initialPieces(), TripPiece(TripPieceKind.DRIVE, TripPieceStatus.SAVED)), map), done)

    @Test fun aLongDriveOffersAShortOneDoesNot() {
        assertEquals(LongDrivePhase.OFFER, phase())
        assertEquals(LongDrivePhase.OFFER, phase(meters = 101_000.0))
        assertNull(phase(meters = 97_000.0))
    }

    @Test fun onlyADriveOnlineAndNotSavedYet() {
        assertNull(phase(mode = TravelMode.WALK))
        assertNull(phase(mode = TravelMode.BICYCLE))
        assertNull(phase(offline = true))
        assertNull(phase(saved = true))
    }

    @Test fun theRunningSaveShowsInTheCardAndThenItsEnd() {
        assertEquals(LongDrivePhase.SAVING, phase(save = save(done = false)))
        // The connection going away does not take the progress away.
        assertEquals(LongDrivePhase.SAVING, phase(offline = true, save = save(done = false)))
        // The saved trip is in the list by then: the card still says so until it was seen.
        assertEquals(LongDrivePhase.SAVED, phase(saved = true, save = save(done = true)))
    }

    @Test fun aMapThatWaitsForWifiIsNotCalledSaved() {
        val noMap = TripPiece(TripPieceKind.MAP, TripPieceStatus.SKIPPED, reason = TripPieceReason.WIFI_ONLY)
        assertEquals(LongDrivePhase.SAVED_PARTLY, phase(saved = true, save = save(done = true, map = noMap)))
    }

    @Test fun anotherTripsSaveIsNotThisCards() = assertEquals(LongDrivePhase.OFFER, phase(save = save(done = false, name = "Elsewhere")))

    @Test fun dismissedStaysAwayForTheDestination() {
        assertNull(phase(hidden = true))
        assertNull(phase(hidden = true, save = save(done = false)))
        assertEquals(LongDriveOffer.keyOf(LatLng(10.00012, 20.0)), LongDriveOffer.keyOf(LatLng(10.0, 20.00021)))
        assertFalse(LongDriveOffer.keyOf(LatLng(10.0, 20.0)) == LongDriveOffer.keyOf(LatLng(10.01, 20.0)))
        assertEquals(listOf("b", "a"), LongDriveOffer.after(listOf("a", "b"), "a"))
        assertEquals(200, LongDriveOffer.after((1..200).map { "k$it" }, "new").size)
    }

    @Test fun theSaveIsShownInOnePlaceOnly() {
        try {
            assertTrue(tripCardOnMap(save(done = false)))
            LongDriveOffer.cardFor.value = "Lodge"
            assertFalse(tripCardOnMap(save(done = false)))
            assertTrue(tripCardOnMap(save(done = false, name = "Elsewhere")))
            assertFalse(tripCardOnMap(null))
        } finally {
            LongDriveOffer.cardFor.value = null
        }
    }

    /** 565 km with two alternates and two ways back: every point of the road lies in a saved box or right beside one. */
    @Test fun aLongDrivesMapHasNoHoles() {
        val line = (0..5650).map { LatLng(42.0 + it * 100 / 111_320.0, -120.0) }
        val boxes = TripSaver.corridorOf(List(5) { line }, line.last())
        val covered = line.count { p -> boxes.any { p.lat in it[0] - 0.001..it[2] + 0.001 } }
        assertEquals(line.size, covered)
        val plan = TripSaver.mapPlan(List(5) { line }, line.last(), line.first())
        assertTrue(plan.tiles in 300..TripBundles.MAX_TILES)
        assertEquals(14, plan.maxZ)
    }

    @Test fun theSizeIsToldInTens() {
        assertEquals(140, roundedMb(137.4))
        assertEquals(10, roundedMb(1.0))
    }
}
