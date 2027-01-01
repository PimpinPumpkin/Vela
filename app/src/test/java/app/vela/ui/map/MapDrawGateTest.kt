package app.vela.ui.map

import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** One picture per step of the followed drive camera ([MapDrawGate], SPEC 4.7 Frame rate). */
class MapDrawGateTest {
    private val step = 40_000_000L

    private fun ms(block: () -> Unit): Long {
        val t = System.nanoTime()
        block()
        return (System.nanoTime() - t) / 1_000_000
    }

    @Test fun `with no hold every frame goes`() {
        val gate = MapDrawGate()
        assertTrue(ms { repeat(200) { gate.await() } } < 50)
    }

    @Test fun `a camera that does not step holds a frame for one and a half steps`() {
        val gate = MapDrawGate()
        gate.hold(step)
        gate.await()
        val took = ms { repeat(3) { gate.await() } }
        assertTrue("$took ms", took in 170..400)
    }

    @Test fun `a step lets one frame go, and a step that came while the frame was drawn is not lost`() {
        val gate = MapDrawGate()
        gate.hold(step * 100)
        gate.open()
        assertTrue(ms { gate.await() } < 500)
        gate.open()
        assertTrue(ms { gate.await() } < 500)
        val frames = AtomicInteger()
        val renderer = thread(isDaemon = true) { while (frames.get() < 5) { gate.await(); frames.incrementAndGet() } }
        Thread.sleep(100)
        assertEquals(0, frames.get())
        for (n in 1..5) {
            gate.open()
            val by = System.nanoTime() + 2_000_000_000L
            while (frames.get() < n && System.nanoTime() < by) Thread.sleep(2)
            Thread.sleep(20)
            assertEquals(n, frames.get())
        }
        renderer.join(2000)
    }

    @Test fun `a synchronous query releases a waiting renderer without supplying a camera step`() {
        val gate = MapDrawGate()
        gate.hold(step * 100)
        val steps = AtomicInteger()
        gate.drew = { steps.incrementAndGet() }
        val renderer = thread(isDaemon = true) { gate.await() }
        Thread.sleep(50)
        assertTrue(renderer.isAlive)
        gate.query { renderer.join(1000) }
        assertTrue(!renderer.isAlive)
        // A wait that starts inside the query must also let the renderer answer.
        assertTrue(ms { gate.query { gate.await() } } < 500)
        assertEquals(0, steps.get())
    }

    @Test fun `a failed query restores pacing and preserves a pending step`() {
        val gate = MapDrawGate()
        gate.hold(step)
        gate.open()
        runCatching { gate.query { error("style changed") } }
        val steps = AtomicInteger()
        gate.drew = { steps.incrementAndGet() }
        gate.await()
        assertTrue(ms { gate.await() } >= 40)
        assertEquals(1, steps.get())
    }

    @Test fun `taking the gate away lets a waiting frame go`() {
        val gate = MapDrawGate()
        gate.hold(step * 100)
        val renderer = thread(isDaemon = true) { gate.await() }
        Thread.sleep(50)
        assertTrue(renderer.isAlive)
        gate.hold(0L)
        renderer.join(2000)
        assertTrue(!renderer.isAlive)
    }

    @Test fun `a picture is shown the same time after its step, whatever the screen's own clock`() {
        val hz120 = 8_333_333L
        for (phase in longArrayOf(0L, 1_000_000L, 4_000_000L, 20_000_000L, -2_000_000L, -8_000_000L)) {
            val shown = MapDrawGate.showAtNs(1_000_000_000L, phase, hz120, 33_000_000L) - 1_000_000_000L
            assertTrue("$phase: $shown", shown in 28_000_000L..38_000_000L)
            assertEquals(phase.mod(hz120), (shown + hz120 / 2).mod(hz120))
            assertEquals(2 * hz120, MapDrawGate.showAtNs(1_000_000_000L + 2 * hz120, phase, hz120, 33_000_000L) - 1_000_000_000L - shown)
        }
    }

    @Test fun `with no lag or no known refresh a picture is shown when it is ready`() {
        assertEquals(MapDrawGate.AT_ONCE, MapDrawGate.showAtNs(5L, 0L, 8_333_333L, 0L))
        assertEquals(MapDrawGate.AT_ONCE, MapDrawGate.showAtNs(5L, 0L, 0L, 33_000_000L))
    }

    @Test fun `a gesture holds the frames too, and a drive's own pace goes before it`() {
        val gate = MapDrawGate()
        gate.holdHand(step)
        gate.await()
        val hand = ms { repeat(3) { gate.await() } }
        assertTrue("$hand ms", hand in 170..400)
        gate.hold(step / 10)
        gate.await()
        val drive = ms { repeat(3) { gate.await() } }
        assertTrue("$drive ms", drive < 60)
        gate.hold(0L)
        gate.holdHand(0L)
        assertTrue(ms { repeat(200) { gate.await() } } < 50)
    }

    @Test fun `only a frame that draws a step is timed`() {
        val gate = MapDrawGate()
        val took = ArrayList<Long>()
        gate.drew = { took += it }
        gate.holdHand(step)
        gate.await() // no step yet: what follows is not a step's picture
        gate.open()
        gate.await()
        assertEquals(0, took.size)
        Thread.sleep(20)
        gate.await()
        assertEquals(1, took.size)
        assertTrue("${took[0]}", took[0] in 19_000_000L..60_000_000L)
        gate.await()
        assertEquals(1, took.size)
    }
}
