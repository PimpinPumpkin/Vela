package app.vela.ui.map

import app.vela.core.data.camera.TrafficCameraDataset
import app.vela.ui.TrafficCamerasLayer
import app.vela.ui.camera.CameraBrowse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream

/** When the camera list is read, which pins the map gets, and where an opened camera goes (Davis fixture). */
class TrafficCamerasTest {
    private var reads = 0
    private val state = MutableStateFlow(MapUiState())
    private val text = "#vela-cameras\t1\t2\t20261222\n" +
        "38.54500\t-121.74500\ts\t60\tcaltrans\tUS\tI-80 at Richards Blvd\thttps://cwwp2.dot.ca.gov/a.jpg\n" +
        "38.54600\t-121.74600\tp^city_street\t60\tother\tUS\tE Street Plaza\thttps://example.org/plaza\n"
    private fun list() = TrafficCameraDataset.parse(ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(text.toByteArray()) } }.toByteArray().inputStream())
    private fun cameras() = TrafficCameras(CoroutineScope(Dispatchers.Unconfined), state) { reads++; list() }
    private fun TrafficCameras.davis(zoom: Double = 13.0) = onViewport(38.54, -121.75, 38.55, -121.74, zoom)
    private fun shown() = TrafficCamerasShown.list.value.map { it.name }

    /** The list is read on another thread. */
    private fun waitForPins() { for (i in 0 until 200) { if (shown().isNotEmpty()) return; Thread.sleep(10) } }

    @After fun reset() {
        TrafficCamerasLayer.on.value = false
        TrafficCamerasShown.list.value = emptyList()
        TrafficCamerasShown.all.value = null
        CameraBrowse.pinCategory.value = null
    }

    @Test fun offReadsNothing() {
        cameras().davis()
        assertEquals(0, reads)
    }

    @Test fun theListIsReadOnceAndPinsFollowTheView() {
        TrafficCamerasLayer.on.value = true
        val c = cameras()
        c.davis()
        waitForPins()
        assertEquals(listOf("E Street Plaza", "I-80 at Richards Blvd"), shown())
        c.onViewport(38.70, -121.75, 38.71, -121.74, 13.0)
        assertTrue(shown().isEmpty())
        c.davis()
        assertEquals(2, shown().size)
        assertEquals(1, reads)
    }

    @Test fun farOutThePinsAreSpreadAndADriveTakesAllAway() {
        TrafficCamerasLayer.on.value = true
        val c = cameras()
        c.davis()
        waitForPins()
        c.davis(zoom = 9.0) // the two stand on one spot of the screen
        assertEquals(1, shown().size)
        c.davis(zoom = 7.0)
        assertTrue(shown().isEmpty())
        c.davis()
        assertEquals(2, shown().size)
        state.value = state.value.copy(navigating = true)
        c.davis()
        assertTrue(shown().isEmpty())
    }

    @Test fun aKindPickedInTheListNarrowsThePins() {
        TrafficCamerasLayer.on.value = true
        CameraBrowse.pinCategory.value = "city_street"
        val c = cameras()
        c.davis(zoom = 9.0)
        waitForPins()
        assertEquals(listOf("E Street Plaza"), shown())
    }

    @Test fun aPinUnderTheSheetMovesIntoTheStripAboveIt() {
        // A 400 by 800 map with a 400 tall sheet: the strip is 90 to 372, its middle 231.
        assertNull(TrafficCameraMapLayer.stripShift(200f, 200f, 400f, 800f, 400f, 1f))
        assertEquals(0f to 369f, TrafficCameraMapLayer.stripShift(200f, 600f, 400f, 800f, 400f, 1f))
        assertNotNull(TrafficCameraMapLayer.stripShift(5f, 200f, 400f, 800f, 400f, 1f))
        assertNull(TrafficCameraMapLayer.stripShift(200f, 600f, 400f, 800f, 700f, 1f)) // no strip left
    }
}
