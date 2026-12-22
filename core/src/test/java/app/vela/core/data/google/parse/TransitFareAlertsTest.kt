package app.vela.core.data.google.parse

import app.vela.core.data.transit.TransitOrder
import app.vela.core.model.TransitItinerary
import app.vela.core.model.TransitLine
import app.vela.core.model.TransitMode
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The fare and the service alerts of a Google transit trip, and the order of the list.
 *
 * The shapes are those of a live capture on 2026-11-28 (fare `trip[0][11]` = `[4, "CA$4.00", "CAD"]`; alert
 * `leg[0][9][k]` and a copy at `trip[15]` = `[1, headline, paragraph, ..., [start], [end]]`), re-dressed with
 * a Davis to Sacramento trip, a US dollar fare and a Davis station name.
 */
class TransitFareAlertsTest {

    private fun node(raw: String): JsonElement = Json.parseToJsonElement(raw)

    private val alertNode =
        """[1,"Elevator closed: Davis Station","Nov 9 - Dec 3: the elevator at Davis Station is closed for upgrades.\nUse the stairs.",""" +
            """null,null,null,[1793966400,"America/Los_Angeles","11/6/2026, 6:00 AM",-28800,1793966400],[1796286600,"America/Los_Angeles","12/3/2026, 2:30 AM",-28800,1796286600],20]"""

    /** A ride leg: summary [0] carries the alerts at [9] and a line badge at [14]; [5] is the stop block. */
    private fun rideLeg(alerts: String) =
        """[[null,null,null,[null,"30 min"],null,null,[null,null,null,null,[["Yolobus","id",null,null,"1 (530) 555-0100"]]],null,null,$alerts,null,null,null,null,""" +
            """[[4,null,[3,"bus2.png",null,"Bus"]],[5,["42B",1,"#2872e0","#ffffff"]]]],null,null,null,null,""" +
            """[["Davis Station","1",null,[1795879500,"America/Los_Angeles","9:25 AM"],null,null,null,null,null,null,0],""" +
            """["Sacramento Valley Station","2",[1795880880,"America/Los_Angeles","9:48 AM"],null,null,null,null,null,null,null,0],3,"#2872e0"]]"""

    /** One trip: summary [0] (duration, clock window, fare at [11]), legs at [1][0][1], trip-level alert at [15]. */
    private fun trip(minutes: Int, fare: String, legAlerts: String = "null", tripAlert: String = "null"): String {
        val summary = """[3,"every 10 min",[6395,"6.4 mi",0],[${minutes * 60},"$minutes min",${minutes * 60}],null,""" +
            """[[1795879401,"America/Los_Angeles","9:23 AM"],[1795881208,"America/Los_Angeles","9:53 AM"]],null,null,null,null,null,$fare,null,null,""" +
            """[[4,null,[3,"bus2.png",null,"Bus"]],[5,["42B",1,"#2872e0","#ffffff"]]]]"""
        return "[$summary,[[null,[${rideLeg(legAlerts)}]]],null,null,null,null,null,null,null,null,null,null,null,null,null,$tripAlert]"
    }

    private fun parse(vararg trips: String) = TransitParser.parse(Json.parseToJsonElement("""[[null,[${trips.joinToString(",")}]]]"""))

    @Test
    fun `fare tuple is read and shown in the device locale like Google's app`() {
        val t = node("""[3,"x",null,[1800,"30 min",1800],null,null,null,null,null,null,null,[4,"CA${'$'}4.00","CAD"]]""")
        assertEquals("${'$'}4", TransitParser.parseFare(t, Locale.CANADA))
        val us = TransitParser.parseFare(t, Locale.US)!!
        assertTrue(us, us.endsWith("4") && "${'$'}" in us)
        // The whole parse carries it on every trip.
        val list = parse(trip(30, """[2,"${'$'}2.25","USD"]"""), trip(36, """[2,"${'$'}2.25","USD"]"""))
        assertEquals(listOf("${'$'}2.25", "${'$'}2.25"), list.map { it.fare })
    }

    @Test
    fun `decimal comma and thousands comma amounts`() {
        val eur = node("""[3,"x",null,null,null,null,null,null,null,null,null,[3,"€2,55","EUR"]]""")
        assertTrue(TransitParser.parseFare(eur, Locale.FRANCE)!!.contains("2,55"))
        val big = node("""[3,"x",null,null,null,null,null,null,null,null,null,[3,"${'$'}1,250.50","USD"]]""")
        assertTrue(TransitParser.parseFare(big, Locale.US)!!.contains("1,250.50"))
    }

    @Test
    fun `without the fare node a lone currency string in the summary still counts, else null`() {
        val lone = node("""[3,"x",null,[1800,"30 min",1800],null,null,null,null,null,null,null,null,null,null,["${'$'}3.10"]]""")
        assertEquals("${'$'}3.10", TransitParser.parseFare(lone, Locale.US))
        val none = node("""[3,"x",null,[1800,"30 min",1800],null,null]""")
        assertNull(TransitParser.parseFare(none, Locale.US))
    }

    @Test
    fun `alert headline and paragraph come from the same node and the trip level copy is merged`() {
        val list = parse(trip(30, "null", legAlerts = "[$alertNode]", tripAlert = alertNode))
        val t = list.single()
        assertEquals(listOf("Elevator closed: Davis Station"), t.alerts)
        val a = t.alertDetails.single()
        assertEquals("Elevator closed: Davis Station", a.header)
        assertTrue(a.body!!.startsWith("Nov 9 - Dec 3"))
        assertNull(t.fare)
    }

    @Test
    fun `older alert shape with a generic label first keeps showing the headline from the third slot`() {
        val old = """[2,"Information","Route 9 / 9A - Southbound Midtown Detour"]"""
        val t = parse(trip(30, "null", legAlerts = "[$old]")).single()
        assertEquals(listOf("Route 9 / 9A - Southbound Midtown Detour"), t.alerts)
        assertNull(t.alertDetails.single().body)
    }

    private fun itin(min: String, rides: Boolean = true) =
        TransitItinerary(durationText = min, lines = if (rides) listOf(TransitLine("1", TransitMode.BUS)) else emptyList())

    @Test
    fun `a bad headline slot falls back to the paragraph, the body-carrying copy wins, a price range keeps its text`() {
        val shortHead = """[2,"ab","Route 9 / 9A - Southbound Midtown Detour"]"""
        assertEquals(listOf("Route 9 / 9A - Southbound Midtown Detour"), parse(trip(30, "null", legAlerts = "[$shortHead]")).single().alerts)
        val bare = """[1,"Elevator closed: Davis Station"]"""
        val a = parse(trip(30, "null", legAlerts = "[$bare]", tripAlert = alertNode)).single().alertDetails.single()
        assertTrue(a.body != null)
        val range = node("""[3,"x",null,null,null,null,null,null,null,null,null,[3,"${'$'}2.50 - ${'$'}4.00","USD"]]""")
        assertEquals("${'$'}2.50 - ${'$'}4.00", TransitParser.parseFare(range, Locale.US))
    }
}
