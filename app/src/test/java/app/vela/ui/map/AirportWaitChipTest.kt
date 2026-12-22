package app.vela.ui.map

import app.vela.core.airport.WaitSeverity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AirportWaitChipTest {
    @Test fun `a short name takes one line and a long one wraps`() {
        assertEquals(1, AirportWaitChip.nameLines("Dublin Airport"))
        assertEquals(2, AirportWaitChip.nameLines("Salt Lake City Airport"))
        assertEquals(2, AirportWaitChip.nameLines("Vancouver International Airport"))
        assertEquals(3, AirportWaitChip.nameLines("Detroit Metropolitan Wayne County Airport International Terminal"))
    }

    @Test fun `the chip sits lower under a longer name`() {
        val one = AirportWaitChip.offsetEm(1)
        val two = AirportWaitChip.offsetEm(2)
        val three = AirportWaitChip.offsetEm(3)
        assertTrue(one in 1.5f..2.6f)
        assertTrue(two > one && three > two)
    }

    @Test fun `colors follow severity and go pale on dark ground`() {
        assertEquals("#188038", AirportWaitChip.colorFor(WaitSeverity.GREEN, pale = false))
        assertEquals("#81C995", AirportWaitChip.colorFor(WaitSeverity.GREEN, pale = true))
        assertEquals("#E8923D", AirportWaitChip.colorFor(WaitSeverity.AMBER, pale = true))
        assertEquals("#F28B82", AirportWaitChip.colorFor(WaitSeverity.RED, pale = true))
    }
}
