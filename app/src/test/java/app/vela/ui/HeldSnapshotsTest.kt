package app.vela.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The snapshots the sheet and chrome transitions hold beside `AnimatedContent` ([HeldSnapshots]):
 * one per key, gone once that key's content has left. Compose keeps every target it is handed
 * under one content key, so a transition given the screen state kept each dismissed route.
 */
class HeldSnapshotsTest {
    @Test fun `a key keeps only its latest snapshot`() {
        val held = HeldSnapshots<String, Int>()
        repeat(500) { held.put("DIRECTIONS", it) }
        assertEquals(1, held.size)
        assertEquals(499, held["DIRECTIONS"])
    }

    @Test fun `a key that has left drops its snapshot`() {
        val held = HeldSnapshots<String, Int>()
        held.put("DIRECTIONS", 1)
        held.put("PLACE", 2)
        held.left("DIRECTIONS", current = "PLACE")
        assertNull(held["DIRECTIONS"])
        assertEquals(2, held["PLACE"])
        assertEquals(1, held.size)
    }

    @Test fun `a key that came back before its old content left keeps its snapshot`() {
        val held = HeldSnapshots<Boolean, String>()
        held.put(false, "browse")
        held.put(true, "drive")
        held.put(false, "browse again")
        held.left(false, current = false)
        assertEquals("browse again", held[false])
    }

    /** Read from the sources: a composable cannot be composed in a JVM test. */
    @Test fun `no AnimatedContent is handed the screen state`() {
        val calls = File("src/main/java/app/vela").walkTopDown().filter { it.extension == "kt" }.flatMap { f ->
            val text = f.readText()
            Regex("""AnimatedContent\(\s*targetState\s*=\s*([^\n]+?),?\n""").findAll(text).map { f.name to it.groupValues[1].trim() }
        }.toList()
        assertTrue("no AnimatedContent calls found; the pattern is stale", calls.isNotEmpty())
        for ((file, target) in calls) {
            val bad = target == "state" || target.endsWith("Frame") || "Frame(" in target || "MapUiState" in target
            assertTrue("$file: AnimatedContent is handed $target; give it a small key (HeldSnapshots)", !bad)
        }
    }
}
