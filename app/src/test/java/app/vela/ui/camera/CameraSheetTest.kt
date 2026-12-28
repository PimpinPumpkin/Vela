package app.vela.ui.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The camera sheet's stops and where a release takes it. Heights are dp. */
class CameraSheetTest {
    @Test fun aPhoneGetsPictureHalfAndFull() {
        val peek = cameraSheetPeekDp(360f, 24f)
        val stops = cameraSheetStops(800f, 24f, peek)
        assertEquals(listOf(peek, 800f * CAMERA_SHEET_HALF, 800f - 24f - CAMERA_SHEET_GAP_DP), stops)
    }

    @Test fun aShortScreenHasNoHalfStop() {
        val peek = cameraSheetPeekDp(360f, 0f)
        assertEquals(listOf(peek, 500f - 24f - CAMERA_SHEET_GAP_DP), cameraSheetStops(500f, 24f, peek))
    }

    @Test fun everyScreenHasStopsInOrder() {
        for (h in listOf(300f, 400f, 640f, 900f, 1400f)) {
            val stops = cameraSheetStops(h, 24f, cameraSheetPeekDp(360f, 24f))
            assertTrue(stops.isNotEmpty())
            assertEquals(stops.sorted(), stops)
        }
    }

    private val stops = listOf(360f, 440f, 760f)

    @Test fun okOnTheHandleStepsUpAndWraps() {
        assertEquals(440f, cameraSheetNextStop(stops, 360f), 0f)
        assertEquals(760f, cameraSheetNextStop(stops, 440f), 0f)
        assertEquals(360f, cameraSheetNextStop(stops, 760f), 0f)
    }

    @Test fun aFlickMovesAtLeastOneStopItsWay() {
        assertEquals(440f, cameraSheetSettle(stops, 365f, 380f, 400f), 0f)
        assertEquals(760f, cameraSheetSettle(stops, 365f, 700f, 2000f), 0f)
        assertEquals(440f, cameraSheetSettle(stops, 700f, 640f, -400f), 0f)
        assertEquals(0f, cameraSheetSettle(stops, 355f, 200f, -900f), 0f)
        assertEquals(360f, cameraSheetSettle(stops, 420f, 100f, -900f), 0f)
    }

    @Test fun aSlowReleaseGoesToTheNearestStopOrCloses() {
        assertEquals(360f, cameraSheetSettle(stops, 330f, 330f, 0f), 0f)
        assertEquals(440f, cameraSheetSettle(stops, 470f, 470f, 0f), 0f)
        assertEquals(0f, cameraSheetSettle(stops, 230f, 230f, 0f), 0f)
    }
}
