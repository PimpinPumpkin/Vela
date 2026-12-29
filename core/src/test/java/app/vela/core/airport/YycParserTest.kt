package app.vela.core.airport

import org.junit.Assert.assertEquals
import org.junit.Test

class YycParserTest {

    @Test fun `YycParser extracts checkpoints, wait ranges, status, and timings`() {
        val html = """
            <table>
              <tr><td>Canada</td><td>ABC Security</td><td>&lt; 5 minutes</td><td>NORMAL</td><td>04:00 - 01:45</td></tr>
              <tr><td>Canada/International</td><td>Concourse D</td><td>&lt; 5 minutes</td><td>NORMAL</td><td>03:15 - 01:30</td></tr>
              <tr><td>USA</td><td>Concourse E</td><td>10 - 15 minutes</td><td>NORMAL</td><td>04:00 - 20:00</td></tr>
            </table>
        """.trimIndent()
        val list = YycParser.parse(html)
        assertEquals(3, list.size)
        assertEquals("ABC Security", list[0].name)
        assertEquals("Canada", list[0].serves)
        assertEquals(0, list[0].minMinutes)
        assertEquals(5, list[0].maxMinutes)
        assertEquals(CheckpointStatus.OPEN, list[0].status)
        assertEquals("Concourse E", list[2].name)
        assertEquals(10, list[2].minMinutes)
        assertEquals(15, list[2].maxMinutes)
    }
}
