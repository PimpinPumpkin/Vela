package app.vela.core.util

import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TogetherTest {
    private val pool = Executors.newCachedThreadPool()
    private val went = Collections.synchronizedList(ArrayList<Pair<Int, List<String>>>())
    private fun together(ms: Long) = Together<String>({ ms }) { level, members, _ -> went += level to members.sorted() }

    /** A tile whose making ends when its latch opens. */
    private inner class Tile(t: Together<String>, level: Int, val name: String, fails: Boolean = false) {
        private val started = CountDownLatch(1)
        private val ready = CountDownLatch(1)
        val result: Future<String> = pool.submit<String> {
            t.make(level, name) { started.countDown(); ready.await(); if (fails) error("no $name") else name }
        }
        init { assertTrue(started.await(5, TimeUnit.SECONDS)) }
        fun finish() = ready.countDown()
        fun waits(): Boolean { Thread.sleep(60); return !result.isDone }
        fun arrives() = assertEquals(name, result.get(5, TimeUnit.SECONDS))
    }

    @After fun stop() { pool.shutdownNow() }

    @Test fun `tiles of one level go when the last is ready`() {
        val t = together(60_000)
        val a = Tile(t, 14, "a"); val b = Tile(t, 14, "b")
        a.finish()
        assertTrue(a.waits())
        assertTrue(went.isEmpty())
        b.finish()
        a.arrives(); b.arrives()
        assertEquals(listOf(14 to listOf("a", "b")), went)
    }

    @Test fun `a slow one is waited for no longer than the limit, and then comes alone`() {
        val t = together(80)
        val a = Tile(t, 14, "a"); val b = Tile(t, 14, "b")
        a.finish()
        a.arrives()
        assertFalse(b.result.isDone)
        b.finish()
        b.arrives()
        assertEquals(listOf(14 to listOf("a")), went)
    }

    @Test fun `levels do not wait for each other`() {
        val t = together(60_000)
        val a = Tile(t, 14, "a"); val b = Tile(t, 12, "b")
        a.finish()
        a.arrives()
        assertTrue(b.waits())
        b.finish()
        b.arrives()
    }

    @Test fun `a failure is waited for by nobody`() {
        val t = together(60_000)
        val a = Tile(t, 14, "a"); val b = Tile(t, 14, "b", fails = true)
        a.finish()
        assertTrue(a.waits())
        b.finish()
        a.arrives()
        assertTrue(runCatching { b.result.get(5, TimeUnit.SECONDS) }.isFailure)
        assertEquals(listOf(14 to listOf("a")), went)
    }

    @Test fun `one alone goes at once`() {
        val a = Tile(together(60_000), 14, "a")
        a.finish()
        a.arrives()
    }
}
