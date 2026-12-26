package app.vela.core.data.google.parse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Departure records as a UK rail stop's Google reply carried them (St Albans, trimmed from a
 * phone capture): `[[live tuple], null, null, null, <state>, null, [timetable tuple] | null, "<token>", "<platform>"]`.
 * State 1 = Google has a live fix; the live tuple equals the timetable one when the run is exactly on time.
 * The timetable tuple is the same run, not a second departure.
 */
class StopDeparturesLiveStateTest {

    private val tz = "Europe/London"

    // 1 minute late: live 3:58, timetable 3:57, state 1.
    private val late = """[[1796054280,"$tz","3:58 PM",0,1796054280],null,null,null,1,null,[1796054220,"$tz","3:57 PM",0,1796054220],"t1","3"]"""
    // live and exactly on time: both tuples equal, state 1.
    private val onTime = """[[1796055060,"$tz","4:11 PM",0,1796055060],null,null,null,1,null,[1796055060,"$tz","4:11 PM",0,1796055060],"t2","4"]"""
    // live 23 s after the timetable: still on time to the minute.
    private val seconds = """[[1796055323,"$tz","4:15 PM",0,1796055300],null,null,null,1,null,[1796055300,"$tz","4:15 PM",0,1796055300],"t3","4"]"""
    // timetable only: state 0, no second tuple.
    private val sched0 = """[[1796055180,"$tz","4:13 PM",0,1796055180],null,null,null,0,null,null,"t4","3"]"""
    // timetable only: state null.
    private val schedNull = """[[1796055720,"$tz","4:22 PM",0,1796055720],null,null,null,null,null,null,"t5","1"]"""

    private val transit = """
        ["St Albans City",
         [
          [null,"Train services",
           [
            [null,
             [
              ["Brighton",null,null,[$late, $onTime, $seconds, $sched0, $schedNull],null,null,null,null,null,"x"]
             ],null,null,null,["Thameslink",0,"#30104d","#ffffff"]
            ]
           ]
          ]
         ]
        ]
    """.trimIndent()

    private fun body(node: String): String {
        val place = "[" + "null,".repeat(62) + node + "]"
        return ")]}'\n[null,null,null,null,null,null,$place]"
    }

    private val deps get() = StopDeparturesParser.parse(body(transit))!!.lines.single().upcoming

    @Test
    fun `a record is one departure, not a live row plus a timetable row`() {
        assertEquals(5, deps.size)
        assertEquals(listOf("3:58 PM", "4:11 PM", "4:15 PM", "4:13 PM", "4:22 PM").sorted(), deps.map { it.clockText!! }.sorted())
    }

    @Test
    fun `state 1 is live, even when the live time equals the timetable`() {
        val onTimeRow = deps.single { it.epochSec == 1796055060L }
        assertTrue(onTimeRow.realtime)
        assertEquals(0, onTimeRow.delayMin)
    }

    @Test
    fun `delay is live minus timetable and the epoch stays the timetable`() {
        val lateRow = deps.single { it.epochSec == 1796054220L }
        assertTrue(lateRow.realtime)
        assertEquals(1, lateRow.delayMin)
        assertEquals("3:58 PM", lateRow.clockText)
        val secondsRow = deps.single { it.epochSec == 1796055300L }
        assertTrue(secondsRow.realtime)
        assertEquals(0, secondsRow.delayMin)
    }

    @Test
    fun `state 0 and null are timetable only`() {
        for (e in listOf(1796055180L, 1796055720L)) {
            val row = deps.single { it.epochSec == e }
            assertFalse(row.realtime)
            assertNull(row.delayMin)
        }
    }

    @Test
    fun `the board zone is the tuples own zone`() {
        assertEquals(tz, StopDeparturesParser.parse(body(transit))!!.zoneId)
    }
}
