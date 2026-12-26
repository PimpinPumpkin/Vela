package app.vela.core.data.transit

import app.vela.core.model.LatLng
import java.util.Locale
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Fares and alerts out of Transitous plan replies (trimmed live captures, 2026-11-28) and the Google-to-plan match. */
class TransitExtrasParserTest {
    private val o = LatLng(37.0, -122.0)
    private val d = LatLng(37.1, -122.1)
    private fun res(name: String) = javaClass.getResourceAsStream("/transitous/$name")!!.bufferedReader().readText()
    private fun first(name: String): JSONObject = JSONObject(res(name)).getJSONArray("itineraries").getJSONObject(0)

    @Test fun `a two leg A_AB fare is the first leg adult price, paid by card or phone`() {
        val it = first("plan-fares-portland.json")
        val f = TransitExtrasParser.fareOf(it, Locale.US)!!
        assertEquals("$2", f.first) // the first leg's $2.00; the $2.80 second leg is covered by the transfer rule
        assertEquals("HOP Fastpass, Open Payment", f.second)
    }

    @Test fun `with no default rider category the Adult product prices the trip`() {
        val f = TransitExtrasParser.fareOf(first("plan-fares-sandiego.json"), Locale.US)!!
        assertEquals("$3", f.first)
        assertEquals("PRONTO Card (Digital), PRONTO Card (Physical)", f.second)
    }

    @Test fun `a plan itinerary with fares carries them in its extras with the agency fare page`() {
        val trips = Transitous.parsePlan(res("plan-fares-portland.json"), o, d)
        val x = trips[0].extras!!
        assertNotNull(x.fare)
        assertEquals("https://trimet.org/fares/", x.agencyUrl)
        assertTrue(trips[0].steps.first { it.line != null }.tripId?.isNotBlank() == true) // kept for the occupancy lookup
    }

    @Test fun `a leg without fare data leaves no fare, never a partial one`() {
        val j = JSONObject("""{"fareTransfers":[{"effectiveFareLegProducts":[[]]},{"effectiveFareLegProducts":[[]]}]}""")
        assertNull(TransitExtrasParser.fareOf(j, Locale.US))
        assertNull(TransitExtrasParser.fareOf(JSONObject("{}"), Locale.US))
    }

    @Test fun `alerts outside the leg time are dropped, the active one keeps its text and link`() {
        val it = first("plan-alerts-sydney.json")
        val a = TransitExtrasParser.alertsOf(it.getJSONArray("legs"))
        assertEquals(1, a.size) // three metro alerts are dated 2 to 8 days ahead, the bus one runs for a year
        assertTrue(a[0].header.startsWith("Bus changes for"))
        assertEquals("https://transportnsw.info/alerts/details#/ems-76676", a[0].url)
        assertTrue(a[0].body!!.startsWith("Monday 14 September 2026"))
    }

    @Test fun `alerts with no period are always active and html entities are cleaned`() {
        val a = TransitExtrasParser.alertsOf(first("plan-alerts-saltlake.json").getJSONArray("legs"))
        assertEquals(2, a.size)
        assertEquals("Bus Stop Info", a[0].header)
        assertTrue(!a[0].body!!.contains("&nbsp;"))
    }

    @Test fun `plain strips tags and entities`() {
        assertEquals("a b\nc", TransitExtrasParser.plain("a&nbsp;<b>b</b>\n c"))
    }

    @Test fun `money drops the cents of a whole price`() {
        assertEquals("$4", TransitExtrasParser.money(4.0, "USD", Locale.US))
        assertEquals("$2.25", TransitExtrasParser.money(2.25, "USD", Locale.US))
    }

    @Test fun `a Google trip matches the plan trip with the same lines and boarding clock`() {
        val plans = Transitous.parsePlan(res("plan-fares-portland.json"), o, d)
        val ride = plans[0].steps.first { it.line != null }
        val shown = ride.boardStop!!.timeText!!
        fun withBoard(text: String, line: String? = null) = plans[0].copy(
            extras = null,
            steps = plans[0].steps.map { s ->
                if (s.line == null) s
                else s.copy(boardStop = s.boardStop?.copy(timeText = if (s === ride) text else s.boardStop?.timeText), line = if (s === ride && line != null) s.line!!.copy(name = line) else s.line)
            },
        )
        assertEquals(plans[0], TransitExtrasParser.match(plans, withBoard(shown)))
        assertNull(TransitExtrasParser.match(plans, withBoard(shiftHour(shown))))
        assertNull(TransitExtrasParser.match(plans, withBoard(shown, line = "999")))
    }

    /** The same clock text an hour later (12 or 24 hour text, only the hour digits move). */
    private fun shiftHour(text: String): String {
        val m = Regex("""(\d{1,2}):(\d{2})""").find(text)!!
        val h = (m.groupValues[1].toInt() % 12) + 1
        return text.replaceRange(m.range, "$h:${m.groupValues[2]}")
    }
}
