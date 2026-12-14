package app.vela.car

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarCacheWatchTest {
    @Test fun `three failed snapshots in a row hand the map to the files`() {
        val w = CarCacheWatch(failsMax = 3, waitMs = 8_000L)
        w.started(0); assertFalse(w.failed())
        w.started(1_000); assertFalse(w.failed())
        w.started(2_000); assertTrue(w.failed())
    }

    @Test fun `a snapshot that draws between failures starts the count again`() {
        val w = CarCacheWatch(failsMax = 3, waitMs = 8_000L)
        w.started(0); w.failed()
        w.started(1_000); w.failed()
        w.started(2_000); w.drew()
        w.started(3_000); assertFalse(w.failed())
        w.started(4_000); assertFalse(w.failed())
    }

    @Test fun `a snapshot out past the wait is stuck, one that came back is not`() {
        val w = CarCacheWatch(failsMax = 3, waitMs = 8_000L)
        w.started(10_000)
        assertFalse(w.stuck(18_000))
        assertTrue(w.stuck(18_001))
        w.drew()
        assertFalse(w.stuck(60_000))
        w.started(70_000); w.failed()
        assertFalse(w.stuck(90_000))
    }

    @Test fun `a new style counts nothing from before it`() {
        val w = CarCacheWatch(failsMax = 3, waitMs = 8_000L)
        w.started(0); w.failed()
        w.started(1_000); w.failed()
        w.started(2_000)
        w.reset()
        assertFalse(w.stuck(100_000))
        w.started(100_000); assertFalse(w.failed())
    }
}
