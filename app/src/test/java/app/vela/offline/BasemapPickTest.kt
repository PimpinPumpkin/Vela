package app.vela.offline

import app.vela.offline.BasemapPick.FileKind
import app.vela.offline.BasemapPick.Use
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BasemapPickTest {
    private fun use(
        cantStream: Boolean = true,
        file: FileKind = FileKind.WORLD,
        shallow: Boolean = file == FileKind.WORLD,
        onStrip: Boolean = false,
        zoom: Double = 15.0,
        cachedOn: Boolean = true,
        worldBelowZoom: Double = 8.0,
        filesReady: Boolean = true,
    ) = BasemapPick.use(cantStream, file, shallow, onStrip, zoom, cachedOn, worldBelowZoom, filesReady)

    @Test fun `online the map always streams`() {
        for (f in FileKind.entries) assertEquals(Use.STREAM, use(cantStream = false, file = f))
    }

    @Test fun `offline at street zoom away from every region the streamed map stays for the cache`() {
        assertEquals(Use.CACHED, use(zoom = 15.0))
        assertEquals(Use.CACHED, use(zoom = 8.0)) // the threshold itself streams
    }

    @Test fun `zoomed out past the world file's depth the world file still mounts`() {
        assertEquals(Use.MOUNT, use(zoom = 7.9))
        assertEquals(Use.MOUNT, use(zoom = 3.0))
        assertEquals(Use.CACHED, use(zoom = 5.0, worldBelowZoom = 0.0)) // dial at 0: never the world file
        assertEquals(Use.MOUNT, use(zoom = 15.0, worldBelowZoom = 22.0)) // dial at 22: always it
    }

    @Test fun `inside a downloaded region its file mounts at every zoom`() {
        assertEquals(Use.MOUNT, use(file = FileKind.REGION, zoom = 15.0))
        assertEquals(Use.MOUNT, use(file = FileKind.REGION, zoom = 5.0))
        assertEquals(Use.MOUNT, use(file = FileKind.REGION, shallow = true, zoom = 15.0)) // a shallow region still has roads
    }

    @Test fun `with the dial off the pick is the old one`() {
        assertEquals(Use.MOUNT, use(cachedOn = false))
        assertEquals(Use.STREAM, use(cachedOn = false, file = FileKind.NONE))
        assertEquals(Use.STREAM, use(cachedOn = false, onStrip = true))
        assertEquals(Use.MOUNT, use(cachedOn = false, file = FileKind.REGION))
    }

    @Test fun `without the fonts on disk or the streamed style the old pick stands`() {
        assertEquals(Use.MOUNT, use(filesReady = false))
        assertEquals(Use.STREAM, use(filesReady = false, file = FileKind.NONE))
        assertEquals(Use.STREAM, use(filesReady = false, onStrip = true))
    }

    @Test fun `nothing installed but the fonts streams from the cache`() {
        assertEquals(Use.CACHED, use(file = FileKind.NONE))
    }

    @Test fun `on the strip saved along a drive a shallow file gives way to the streamed map`() {
        assertEquals(Use.CACHED, use(file = FileKind.REGION, shallow = true, onStrip = true))
        assertEquals(Use.CACHED, use(onStrip = true, zoom = 5.0))
        assertEquals(Use.MOUNT, use(file = FileKind.REGION, shallow = false, onStrip = true))
    }

    private fun car(
        cantStream: Boolean = true,
        file: FileKind = FileKind.WORLD,
        shallow: Boolean = file == FileKind.WORLD,
        onStrip: Boolean = false,
        zoom: Double = 15.0,
        cachedOn: Boolean = true,
        filesReady: Boolean = true,
    ) = BasemapPick.forCar(cantStream, file, shallow, onStrip, zoom, cachedOn, 8.0, filesReady)

    @Test fun `the car keeps the streamed map for the cache where the phone does`() {
        assertEquals(Use.CACHED, car(zoom = 15.0))
        assertEquals(Use.MOUNT, car(zoom = 7.9))
        assertEquals(Use.MOUNT, car(file = FileKind.REGION))
        assertEquals(Use.CACHED, car(file = FileKind.REGION, shallow = true, onStrip = true))
        assertEquals(Use.CACHED, car(file = FileKind.NONE))
        for (f in FileKind.entries) assertEquals(Use.STREAM, car(cantStream = false, file = f))
    }

    @Test fun `offline the car draws its file where the phone would stream`() {
        assertEquals(Use.MOUNT, car(cachedOn = false))
        assertEquals(Use.MOUNT, car(filesReady = false))
        assertEquals(Use.MOUNT, car(file = FileKind.REGION, shallow = true, onStrip = true, cachedOn = false))
        // With nothing installed there is nothing else to draw.
        assertEquals(Use.STREAM, car(file = FileKind.NONE, cachedOn = false))
    }

    @Test fun `only a file address mounts`() {
        assertTrue(BasemapPick.mounts("pmtiles://file:///data/basemap/a.pmtiles"))
        assertFalse(BasemapPick.mounts(BasemapPick.CACHED))
        assertFalse(BasemapPick.mounts(null))
    }
}
