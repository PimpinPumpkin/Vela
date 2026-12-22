package app.vela.core.data.google.parse

import app.vela.core.model.TransitItinerary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The window and duration of a transit row must agree: arrival after departure, duration = arrival minus departure as
 * Google states it. The fixture is the trimmed trips of a saved San Francisco transit reply (2026-12-01, about 5 km,
 * evening, five itineraries, two with a transfer).
 */
class TransitRowTimesTest {
    private fun read(path: String) = javaClass.getResourceAsStream(path)!!.bufferedReader().readText()
    private val sf by lazy { read("/google_transit/sf_short_five_trips.txt") }

    private fun assertAgree(label: String, t: TransitItinerary) {
        val d = t.departureEpochSec; val a = t.arrivalEpochSec
        if (d == null || a == null) return
        assertTrue("$label: arrival ${t.arrivalText} not after departure ${t.departureText}", a > d)
        val stated = t.durationText?.let { minutes(it) } ?: return
        assertTrue("$label: duration ${t.durationText} vs window ${(a - d) / 60} min", kotlin.math.abs(stated - (a - d) / 60.0) <= 3.0)
    }

    private fun minutes(text: String): Double? {
        if (Regex("day").containsMatchIn(text)) return null
        val h = Regex("""(\d+)\s*hr""").find(text)?.groupValues?.get(1)?.toInt() ?: 0
        val m = Regex("""(\d+)\s*min""").find(text)?.groupValues?.get(1)?.toInt() ?: 0
        return (h * 60 + m).toDouble()
    }

    @Test fun `every itinerary of the saved reply has arrival after departure and the stated duration`() {
        val trips = TransitParser.parse(sf)
        assertEquals(5, trips.size)
        val expect = listOf("35 min" to 2149L, "35 min" to 2115L, "31 min" to 1895L, "35 min" to 2142L, "44 min" to 2621L)
        trips.forEachIndexed { i, t ->
            assertAgree("trip $i", t)
            assertEquals(expect[i].first, t.durationText)
            assertEquals(expect[i].second, t.arrivalEpochSec!! - t.departureEpochSec!!)
        }
        assertEquals("6:57 PM", trips[0].departureText?.replace(' ', ' '))
        assertEquals("7:32 PM", trips[0].arrivalText?.replace(' ', ' '))
    }

    @Test fun `every saved transit reply keeps arrival after departure`() {
        for (path in listOf("/google_transit/sf_short_five_trips.txt", "/google_transit/tokyo-en.json")) {
            TransitParser.parse(read(path)).forEachIndexed { i, t -> assertAgree("$path $i", t) }
        }
    }

    @Test fun `a summary whose arrival precedes its departure is rebuilt from the legs`() {
        val bad = sf.replaceFirst("[1796182669,", "[1796180000,")
        val t = TransitParser.parse(bad)[3]
        assertEquals(1796180527L, t.departureEpochSec)
        assertEquals(1796182669L, t.arrivalEpochSec)
        assertEquals("7:02 PM", t.departureText)
        assertEquals("7:37 PM", t.arrivalText)
        assertAgree("rebuilt", t)
    }

    @Test fun `a duration that contradicts the window is replaced by the window`() {
        val bad = sf.replaceFirst("[2142,\"35 min\",2100]", "[75,\"1 min\",60]")
        val t = TransitParser.parse(bad)[3]
        assertNotNull(t.durationText)
        assertEquals("36 min", t.durationText)
        assertAgree("duration", t)
    }
}
