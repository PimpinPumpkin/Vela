package app.vela.offline

import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class TrafficRoadsTest {
    @Test fun `four children share one road read and a miss can be retried`() {
        val loads = AtomicInteger()
        val roads = TrafficTiles.Roads { z, x, y ->
            assertEquals(listOf(14, 10, 5), listOf(z, x, y))
            if (loads.incrementAndGet() == 1) null else emptyList()
        }
        assertNull(roads.get(14, 10, 5))
        val start = CyclicBarrier(4)
        val pool = Executors.newFixedThreadPool(4)
        try {
            List(4) { i ->
                pool.submit<Boolean> {
                    start.await()
                    roads.get(15, 20 + i % 2, 10 + i / 2) != null
                }
            }.forEach { assertEquals(true, it.get(5, TimeUnit.SECONDS)) }
        } finally {
            pool.shutdownNow()
        }
        assertEquals(2, loads.get())
        roads.clear()
        assertNotNull(roads.get(14, 10, 5))
        assertEquals(3, loads.get())
    }

    @Test fun `a slow parent can still be cached when other tiles filled the cache first`() {
        val loads = AtomicInteger()
        lateinit var roads: TrafficTiles.Roads
        roads = TrafficTiles.Roads { _, x, _ ->
            if (x == 0) {
                loads.incrementAndGet()
                for (other in 1..8) roads.get(14, other, 0)
            }
            emptyList()
        }
        assertNotNull(roads.get(15, 0, 0))
        assertNotNull(roads.get(15, 1, 1))
        assertEquals(1, loads.get())
    }
}
