package app.vela.ui.map

import app.vela.core.airport.AirportIdentity
import app.vela.core.airport.AirportWait
import app.vela.core.airport.Checkpoint
import app.vela.core.airport.CheckpointKind
import app.vela.core.airport.CheckpointStatus
import app.vela.core.airport.WaitFigure
import app.vela.core.airport.WaitSeverity
import app.vela.core.airport.chipFigure
import app.vela.core.airport.isFresh
import app.vela.ui.place.AirportWaits
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Toronto (YYZ) case of the map chip: every gate before the draw passes, so the draw itself has to work. */
class AirportWaitChipYyzTest {
    private val now = 1_000_000L

    private fun yyz() = AirportWait(
        airport = "YYZ",
        checkpoints = listOf(
            Checkpoint("PBS Domestic", kind = CheckpointKind.SECURITY, minMinutes = 0, maxMinutes = 5, status = CheckpointStatus.OPEN),
            Checkpoint("PBS International", kind = CheckpointKind.SECURITY, minMinutes = 0, maxMinutes = 5, status = CheckpointStatus.OPEN),
        ),
        source = "www.catsa-acsta.gc.ca",
        fetchedAtMs = now - 20_000L,
    )

    @Test fun `the tile's iata for Toronto is a registered and supported airport`() {
        assertEquals("YYZ", AirportIdentity.registered("YYZ"))
        assertEquals("YYZ", AirportIdentity.registered(" yyz "))
        assertTrue(AirportWaits.repository.isSupported("YYZ"))
    }

    @Test fun `a fresh under-five-minutes answer gives a green chip figure`() {
        val w = yyz()
        assertTrue(w.isFresh(now))
        assertEquals(WaitFigure(5, openEnded = false), w.chipFigure())
        assertEquals(WaitSeverity.GREEN, w.severity)
        assertEquals("#81C995", AirportWaitChip.colorFor(w.severity, pale = true))
    }

    @Test fun `the chip wraps Toronto's label to two lines like the map draws it`() {
        // Seen on the phone: "Toronto Pearson International" over "Airport" (two lines).
        assertEquals(2, AirportWaitChip.nameLines("Toronto Pearson International Airport"))
    }

    @Test fun `the chip takes the basemap label's glyph stack and never a stack the hosts 404`() {
        assertArrayEquals(arrayOf("Noto Sans Regular"), AirportWaitChip.chipFont(arrayOf("Noto Sans Regular")))
        assertArrayEquals(arrayOf("Noto Sans Regular"), AirportWaitChip.chipFont(null))
        assertArrayEquals(arrayOf("Noto Sans Regular"), AirportWaitChip.chipFont(emptyArray()))
        // The bundled offline style names its own stack; the chip follows it.
        assertArrayEquals(arrayOf("Roboto Regular"), AirportWaitChip.chipFont(arrayOf("Roboto Regular")))
    }

    @Test fun `the chip source names no hard coded Roboto stack`() {
        val src = listOf("src/main/java", "app/src/main/java")
            .map { File("$it/app/vela/ui/map/AirportWaitChip.kt") }.firstOrNull { it.isFile }
        assertNotNull("AirportWaitChip.kt not found from ${File(".").absolutePath}", src)
        val code = src!!.readLines().filter { l -> l.trim().let { !it.startsWith("*") && !it.startsWith("/*") && !it.startsWith("//") } }
        assertFalse(code.any { it.contains("arrayOf(\"Roboto") })
    }
}
