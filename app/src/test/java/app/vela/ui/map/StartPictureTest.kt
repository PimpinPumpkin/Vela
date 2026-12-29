package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.ui.Start
import app.vela.ui.StartCamera
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StartPictureTest {
    private val davis = LatLng(38.5449, -121.7405)
    private fun cam(lat: Double, lng: Double, zoom: Double = 15.5) = StartCamera(LatLng(lat, lng), zoom)

    @Test fun `clearing the cache invalidates pending reads and captures`() {
        val dir = kotlin.io.path.createTempDirectory().toFile()
        val context = object : android.content.ContextWrapper(null) {
            override fun getCacheDir() = dir
        }
        try {
            for (ext in listOf("part", "jpg", "txt")) dir.resolve("start-map.$ext").createNewFile()
            val start = StartPicture.generation
            StartPicture.pending.set(androidx.compose.runtime.mutableStateOf(null))
            StartPicture.forget(context)
            assertNull(StartPicture.pending.get())
            assertTrue(dir.listFiles()!!.isEmpty())
            assertTrue(start != StartPicture.generation)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun `the picture moves with the ground`() {
        // 100 m at zoom 15.5 in Davis: 156543.034 * cos(38.5449) / 2^15.5 / 2 is 1.3208 m a dp.
        val east = LatLng(davis.lat, davis.lng + 100 / (111_320.0 * Math.cos(Math.toRadians(davis.lat))))
        val (dx, dy) = pictureShift(cam(davis.lat, davis.lng), StartCamera(east, 15.5))!!
        assertEquals("the map moved east, so the picture sits to the left", -75.7f, dx, 0.3f)
        assertEquals(0f, dy, 0.01f)
        val (nx, ny) = pictureShift(cam(davis.lat, davis.lng), cam(davis.lat + 100 / 111_320.0, davis.lng))!!
        assertEquals(0f, nx, 0.01f)
        assertEquals("the map moved north, so the picture sits lower", 75.7f, ny, 0.3f)
    }

    @Test fun `a picture is never scaled`() {
        assertNull(pictureShift(cam(davis.lat, davis.lng, 15.5), cam(davis.lat, davis.lng, 15.6)))
        assertEquals(0f to 0f, pictureShift(cam(davis.lat, davis.lng), cam(davis.lat, davis.lng, 15.505)))
    }

    @Test fun `across the date line is a short way`() {
        val (dx, _) = pictureShift(cam(-17.0, 179.9999), cam(-17.0, -179.9999))!!
        assertTrue("$dx", dx < 0 && dx > -20)
    }

    @Test fun `only a view the next start opens on is kept`() {
        val here = Start(davis)
        assertTrue(opensOn(here, cam(davis.lat, davis.lng), 400f, 900f))
        assertTrue("50 m off", opensOn(here, cam(davis.lat + 0.00045, davis.lng), 400f, 900f))
        assertFalse("a kilometer off", opensOn(here, cam(davis.lat + 0.009, davis.lng), 400f, 900f))
        assertFalse("zoomed", opensOn(here, cam(davis.lat, davis.lng, 13.0), 400f, 900f))
        assertTrue("the view it was left on", opensOn(Start(davis, 13.0, hold = true), cam(davis.lat, davis.lng, 13.0), 400f, 900f))
        assertFalse("driving mode has its own camera", opensOn(Start(davis, drive = true), cam(davis.lat, davis.lng), 400f, 900f))
        assertFalse(opensOn(Start(null), cam(davis.lat, davis.lng), 400f, 900f))
        assertFalse(opensOn(null, cam(davis.lat, davis.lng), 400f, 900f))
    }
}
