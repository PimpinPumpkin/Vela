package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MapCoresTest {
    private fun split(vararg s: Int) = MapCores.split(s.map { it.toLong() })
    private fun cores(vararg i: Int) = i.fold(0L) { m, c -> m or (1L shl c) }

    @Test fun `six slow and two fast, the Moto`() =
        assertEquals(MapCores.Split(cores(6, 7), cores(0, 1, 2, 3, 4, 5)), split(2000, 2000, 2000, 2000, 2000, 2000, 2400, 2400))

    @Test fun `three slow, two and two, one fastest, the S23 Ultra`() =
        assertEquals(MapCores.Split(cores(3, 4, 5, 6, 7), cores(0, 1, 2, 3, 4, 5)), split(2016, 2016, 2016, 2803, 2803, 2803, 2803, 3360))

    @Test fun `four slow, two and two, a Pixel by its capacities`() =
        assertEquals(MapCores.Split(cores(4, 5, 6, 7), cores(0, 1, 2, 3, 4, 5)), split(160, 160, 160, 160, 498, 498, 1024, 1024))

    @Test fun `six fast and two faster, with no slow ones`() =
        assertEquals(MapCores.Split(cores(6, 7), cores(0, 1, 2, 3, 4, 5)), split(3532, 3532, 3532, 3532, 3532, 3532, 4320, 4320))

    @Test fun `the fast ones come first on some`() =
        assertEquals(MapCores.Split(cores(0, 1, 2, 3), cores(0, 1, 4, 5, 6, 7)), split(1800, 1800, 1800, 1800, 1200, 1200, 1200, 1200))

    @Test fun `alike, few or unknown cores are left alone`() {
        assertNull(split(2000, 2000, 2000, 2000, 2000, 2000, 2000, 2000))
        assertNull("no difference worth it", split(2000, 2000, 2000, 2000, 2000, 2000, 2200, 2200))
        assertNull("one fast core may be taken", split(1800, 1800, 1800, 1800, 1800, 1800, 1800, 2800))
        assertNull(split(1500, 1500, 2000, 2000))
        assertNull(split(0, 0, 0, 0, 0, 0, 0, 0)); assertNull(split())
    }

    @Test fun `only the work beside the drawing is moved`() {
        for (n in listOf("Worker 1", "Worker 12", "DefaultDispatch", "DefaultDispatcher-w", "HeapTaskDaemon")) assertTrue(n, MapCores.beside(n))
        for (n in listOf("RenderThread", "RenderThread 82", "app.vela", "vela-cores", "vela-heading", "binder:1_2", "mali-cmar-backe")) assertFalse(n, MapCores.beside(n))
    }

    @Test fun `a short name after a long one keeps nothing of it`() {
        val room = ByteArray(32)
        fun name(s: String) = MapCores.name(s.byteInputStream(), room)
        assertEquals("DefaultDispatch", name("DefaultDispatch\n")); assertEquals("Worker 1", name("Worker 1\n")); assertEquals("", name(""))
    }
}
