package app.vela.core.timeline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The recorder's status log and permission chain (TL-3). */
class TimelineHealthTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun health(clock: () -> Long, keep: Int = 200) = TimelineHealth(File(tmp.root, "h.log"), clock, keep)

    @Test fun `entries read back in order with their tag and text`() {
        var now = 1_000L
        val h = health({ now })
        h.log(TimelineHealth.ARM, "transitions armed")
        now = 2_000L
        h.log(TimelineHealth.EVENT, "transition: vehicle+ | odd")
        val back = h.recent()
        assertEquals(listOf(1_000L, 2_000L), back.map { it.tMs })
        assertEquals("transition: vehicle+ / odd", back[1].text) // a pipe in the text cannot split the line
        assertEquals(2_000L, h.last(TimelineHealth.EVENT)?.tMs)
        assertNull(h.last(TimelineHealth.STAY))
    }

    @Test fun `the log is trimmed to the newest lines`() {
        var now = 0L
        val h = health({ ++now }, keep = 50)
        repeat(600) { h.log(TimelineHealth.FIX, "fixes written " + "x".repeat(60)) }
        val all = h.recent(1000)
        assertTrue(all.size in 50..400)
        assertEquals(600L, all.last().tMs)
    }

    @Test fun `a missing file is an empty log`() {
        assertTrue(health({ 0L }).recent().isEmpty())
    }

    @Test fun `the permission chain runs fine, activity, all the time, battery`() {
        assertEquals(SetupStep.FINE_LOCATION, TimelineSetup.nextStep(false, false, false, false, true))
        assertEquals(SetupStep.ACTIVITY_RECOGNITION, TimelineSetup.nextStep(true, false, false, false, true))
        assertEquals(SetupStep.BACKGROUND_LOCATION, TimelineSetup.nextStep(true, true, false, false, true))
        assertEquals(SetupStep.BATTERY_EXEMPTION, TimelineSetup.nextStep(true, true, true, false, true))
        assertEquals(SetupStep.DONE, TimelineSetup.nextStep(true, true, true, true, true))
    }

    @Test fun `without Play services only fine location and the battery exemption are asked`() {
        assertEquals(SetupStep.BATTERY_EXEMPTION, TimelineSetup.nextStep(true, false, false, false, false))
        assertEquals(SetupStep.DONE, TimelineSetup.nextStep(true, false, false, true, false))
    }

    @Test fun `status keeps the newest of each kind and shows a problem only if it is unresolved`() {
        val e = listOf(
            HealthEntry(100, TimelineHealth.ARM, "transitions armed"),
            HealthEntry(200, TimelineHealth.START, "sampling every 10 s / 20 m, batched 60 s"),
            HealthEntry(300, TimelineHealth.STAY, "stay confirmed after 12 fixes; no location requested until it moves"),
            HealthEntry(400, TimelineHealth.START, "foreground refused: SecurityException"),
        )
        val st = RecorderStatus.of(e)
        assertEquals(100L, st.armedMs)
        assertEquals(200L, st.lastRecordingMs)
        assertEquals(300L, st.lastStayMs)
        assertEquals(400L, st.problem?.tMs)
        // A later recording clears a refused start; an arm does not.
        assertEquals(400L, RecorderStatus.of(e + HealthEntry(500, TimelineHealth.ARM, "transitions armed")).problem?.tMs)
        assertNull(RecorderStatus.of(e + HealthEntry(500, TimelineHealth.START, "sampling every 20 s / 10 m, batched 60 s")).problem)
    }

    @Test fun `a missing permission stays a problem until an arm succeeds, whatever else went well`() {
        val e = listOf(
            HealthEntry(100, TimelineHealth.PERM, "activity recognition not granted"),
            HealthEntry(200, TimelineHealth.STAY, "stay confirmed after 3 fixes; no location requested until it moves"),
        )
        assertEquals(100L, RecorderStatus.of(e).problem?.tMs)
        assertNull(RecorderStatus.of(e + HealthEntry(300, TimelineHealth.ARM, "transitions armed")).problem)
    }
}
