package app.vela.core.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class AtomicFilesTest {
    @Test
    fun `replaces the file and leaves no temp behind`() {
        val dir = Files.createTempDirectory("atomic").toFile()
        val f = java.io.File(dir, "index.json")
        AtomicFiles.writeText(f, "[1]")
        AtomicFiles.writeText(f, "[1,2]")
        assertEquals("[1,2]", f.readText())
        assertFalse(java.io.File(dir, "index.json.tmp").exists())
        dir.deleteRecursively()
    }

    @Test
    fun `a staged file takes the target's place`() {
        val dir = Files.createTempDirectory("atomic").toFile()
        val target = java.io.File(dir, "ui.ttf").apply { writeText("old") }
        val staged = java.io.File(dir, "restore.tmp").apply { writeText("new") }
        assertTrue(AtomicFiles.replace(staged, target))
        assertEquals("new", target.readText())
        assertFalse(staged.exists())
        assertEquals(listOf("ui.ttf"), dir.list()!!.toList())
        dir.deleteRecursively()
    }

    @Test
    fun `a swap that fails keeps the old file`() {
        val dir = Files.createTempDirectory("atomic").toFile()
        val target = java.io.File(dir, "ui.ttf").apply { writeText("old") }
        // A staged file that cannot be moved in (here, one that was never written).
        val staged = java.io.File(dir, "restore.tmp")
        assertFalse(AtomicFiles.replace(staged, target))
        assertEquals("old", target.readText())
        assertEquals(listOf("ui.ttf"), dir.list()!!.toList())
        dir.deleteRecursively()
    }
}
