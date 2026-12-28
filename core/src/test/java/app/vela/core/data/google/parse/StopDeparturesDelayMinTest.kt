package app.vela.core.data.google.parse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The parser's delay magnitude (the coordinator's text fix for the stop-board
 * merge): a live time after the timetable carries delayMin, equal times carry null.
 */
class StopDeparturesDelayMinTest {

    private fun tuple(rt: Long, sched: Long, clock: String) =
        """[[$rt,"America/New_York","$clock",-14400,$sched]]"""

    private val transit = """
        ["Delay Stop",
         [
          [null,"Subway services",
           [
            [null,
             [
              ["Downtown",null,null,
               [
                ${tuple(1783845480, 1783845300, "4:35 AM")},
                ${tuple(1783846320, 1783846320, "4:52 AM")}
               ],
               null,null,null,null,null,"Downtown 7"
              ]
             ]
            ]
           ]
          ]
         ]
        ]
    """.trimIndent()

    /** Wrap the transit node into a place at root[6], transit at place[62], via null padding. */
    private fun body(transitNode: String): String {
        val place = "[" + "null,".repeat(62) + transitNode + "]"
        val root = "[null,null,null,null,null,null,$place]"
        return ")]}'\n$root"
    }

    @Test
    fun `a live time 180 s after the timetable gives delayMin 3`() {
        val d = StopDeparturesParser.parse(body(transit))!!
        val first = d.lines.single().upcoming[0]
        assertTrue(first.realtime)
        assertEquals(3, first.delayMin)
        assertEquals(1783845300L, first.epochSec)
    }

    @Test
    fun `equal live and timetable times give no delay`() {
        val d = StopDeparturesParser.parse(body(transit))!!
        val second = d.lines.single().upcoming[1]
        assertFalse(second.realtime)
        assertNull(second.delayMin)
        assertEquals(1783846320L, second.epochSec)
    }
}
