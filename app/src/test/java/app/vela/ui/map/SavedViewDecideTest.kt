package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** When a start restores the open place or list: the system's saved state first, else a disk copy of at most 30 minutes unless the user force-stopped. */
class SavedViewDecideTest {
    private val place = SavedView.PlaceRef("g:1", "Paris", 48.85, 2.35, "0x1:0x2", null, "locality", null)
    private val open = SavedView.View(place, null)
    private val none = SavedView.View(null, null)
    private val min = 60_000L

    @Test fun theSavedStateBundleWins() {
        val d = SavedView.decide(open, SavedView.View(null, "pizza"), 99 * min, SavedView.Exit.USER_STOP)
        assertEquals(place, d.view.place)
        assertTrue(d.why, d.why.startsWith("restored from saved state"))
    }

    @Test fun aKillWithNoBundleRestoresTheDiskCopyWithinThirtyMinutes() {
        for (exit in listOf(SavedView.Exit.KILLED, SavedView.Exit.UNKNOWN)) {
            val d = SavedView.decide(none, open, 29 * min, exit)
            assertEquals(place, d.view.place)
            assertTrue(d.why, d.why.startsWith("restored from the disk copy"))
        }
    }

    @Test fun aForceStopNeverRestores() {
        val d = SavedView.decide(none, open, 1 * min, SavedView.Exit.USER_STOP)
        assertNull(d.view.place)
        assertTrue(d.why, d.why.contains("force-stopped"))
    }

    @Test fun anOldCopyOrAnEmptyOneDoesNot() {
        assertNull(SavedView.decide(none, open, 31 * min, SavedView.Exit.KILLED).view.place)
        assertTrue(SavedView.decide(none, open, 31 * min, SavedView.Exit.KILLED).why.contains("31 min old"))
        assertNull(SavedView.decide(none, null, 0, SavedView.Exit.KILLED).view.place)
        assertNull(SavedView.decide(none, none, 0, SavedView.Exit.KILLED).view.place)
    }

    @Test fun aSearchListRestoresToo() {
        val d = SavedView.decide(none, SavedView.View(null, "pizza"), 5 * min, SavedView.Exit.KILLED)
        assertEquals("pizza", d.view.query)
    }

    @Test fun aViewRestoredFromDiskMomentsBeforeTheLastDeathIsNotRestoredAgain() {
        val d = SavedView.decide(none, open, 1 * min, SavedView.Exit.UNKNOWN, sinceDiskRestoreMs = 30_000L)
        assertNull(d.view.place)
        assertTrue(d.why.contains("loop guard"))
    }

    @Test fun anOlderDiskRestoreOrNoneStillRestores() {
        assertEquals("g:1", SavedView.decide(none, open, 1 * min, SavedView.Exit.UNKNOWN, sinceDiskRestoreMs = 4 * min).view.place?.id)
        assertEquals("g:1", SavedView.decide(none, open, 1 * min, SavedView.Exit.UNKNOWN, sinceDiskRestoreMs = null).view.place?.id)
    }

    @Test fun theSavedStateBundleIgnoresTheLoopGuard() {
        assertEquals("g:1", SavedView.decide(open, open, 1 * min, SavedView.Exit.UNKNOWN, sinceDiskRestoreMs = 10_000L).view.place?.id)
    }

    @Test fun exitReasonsMap() {
        assertEquals(SavedView.Exit.UNKNOWN, SavedView.exitKind(null))
        assertEquals(SavedView.Exit.USER_STOP, SavedView.exitKind(10))
        assertEquals(SavedView.Exit.USER_STOP, SavedView.exitKind(11))
        assertEquals(SavedView.Exit.KILLED, SavedView.exitKind(3)) // low memory
        assertEquals(SavedView.Exit.KILLED, SavedView.exitKind(4)) // crash
    }
}
