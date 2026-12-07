package app.vela.core.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The GNSS status callback is registered and let go on its own thread, in order (GnssWatch). */
class GnssWatchTest {
    /** An executor that only queues: nothing runs until [drain]. */
    private class Queue : java.util.concurrent.Executor {
        val tasks = ArrayList<Runnable>()
        override fun execute(command: Runnable) { tasks += command }
        fun drain() { while (tasks.isNotEmpty()) tasks.removeAt(0).run() }
    }

    @Test fun `neither call runs on the caller's thread, and they run in order`() {
        val q = Queue()
        val calls = ArrayList<String>()
        val w = GnssWatch(q, register = { calls += "register"; true }, unregister = { calls += "unregister" })
        w.start()
        w.stop()
        assertTrue("nothing ran on the caller's thread", calls.isEmpty())
        q.drain()
        assertEquals(listOf("register", "unregister"), calls)
    }

    @Test fun `a callback the system did not take is not let go`() {
        val q = Queue()
        val calls = ArrayList<String>()
        val w = GnssWatch(q, register = { calls += "register"; throw SecurityException("no permission") }, unregister = { calls += "unregister" })
        w.start(); w.stop(); q.drain()
        assertEquals(listOf("register"), calls)
    }
}
