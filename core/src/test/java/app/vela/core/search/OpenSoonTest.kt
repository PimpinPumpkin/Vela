package app.vela.core.search

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.util.OsmHours
import app.vela.core.util.PlaceZones
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** The Open now filter with "Include places opening soon" (#1027). The status and hours shapes are
 *  Google's, as the Davis search replies carried them (2026-12), in English and French. */
class OpenSoonTest {
    // A zone another test learned for Davis would move these clocks.
    @Before @After fun noZones() = PlaceZones.clear()

    /** 11 PM on the phone is 8 AM the next day in Tokyo: a place that opens at 7 there is open. */
    @Test fun aPlaceIsJudgedOnItsOwnClock() {
        val zone = ZoneId.systemDefault()
        val tokyoEight = LocalDateTime.of(2026, 12, 10, 8, 0).atZone(ZoneId.of("Asia/Tokyo")).toInstant().atZone(zone).toLocalDateTime()
        val shop = Place("t", "A cafe", LatLng(35.6812, 139.7671), featureId = "0x1:0xa", hours = sevenToSeven)
        PlaceZones.learn("0x1:0xa", 35.6812, 139.7671, "Asia/Tokyo")
        assertTrue(OpenSoon.keeps(shop, tokyoEight, 0))
        assertFalse(OpenSoon.keeps(shop, tokyoEight.minusHours(2), 0))
        assertTrue(OpenSoon.keeps(shop, tokyoEight.minusMinutes(80), 30))
    }

    private fun place(status: String?, open: Boolean?, hours: List<String>, temp: Boolean = false, perm: Boolean = false) =
        Place("p", "A cafe", LatLng(38.5449, -121.7405), statusText = status, openNow = open, hours = hours,
            temporarilyClosed = temp, permanentlyClosed = perm)

    // 2026-12-10 is a Thursday; Google's seven lines start with today.
    private fun thu(h: Int, m: Int = 0) = LocalDateTime.of(2026, 12, 10, h, m)
    private fun sun(h: Int, m: Int = 0) = LocalDateTime.of(2026, 12, 13, h, m)

    private val week = listOf("Thursday", "Friday", "Saturday", "Sunday", "Monday", "Tuesday", "Wednesday")
    private val sevenToSeven = week.map { "$it: 7\u202FAM–7\u202FPM" }
    private val opensSeven = place("Closed · Opens 7\u202FAM", false, sevenToSeven)

    @Test fun aPlaceOpeningWithinTheWindowPasses() {
        assertTrue(OpenSoon.opensWithin(opensSeven, thu(6, 45), 30))
        assertTrue(OpenSoon.opensWithin(opensSeven, thu(6, 30), 30))
        assertTrue(OpenSoon.keeps(opensSeven, thu(6, 45), 30))
        assertFalse(OpenSoon.opensWithin(opensSeven, thu(6, 15), 30))
        // Open now only: the window is 0.
        assertFalse(OpenSoon.keeps(opensSeven, thu(6, 45), 0))
    }

    @Test fun anOpenPlacePassesWhateverTheWindow() {
        val open = place("Open · Closes 7\u202FPM", true, sevenToSeven)
        assertTrue(OpenSoon.keeps(open, thu(12), 0))
        assertTrue(OpenSoon.keeps(open, thu(12), 30))
        assertFalse(OpenSoon.opensWithin(open, thu(12), 30))
    }

    @Test fun anOpeningOnAnotherDayDoesNot() {
        // Sunday 6:45 AM, closed Sundays: "Opens 7 AM Mon" reads 7 AM, and the hours say Monday.
        val sundays = listOf("Sunday: Closed", "Monday: 7\u202FAM–3\u202FPM", "Tuesday: 7\u202FAM–3\u202FPM")
        assertFalse(OpenSoon.opensWithin(place("Closed · Opens 7\u202FAM Mon", false, sundays), sun(6, 45), 30))
    }

    @Test fun theStatusKnowsAClosureTheHoursDoNot() {
        // A later opening than the hours say: the status wins.
        assertFalse(OpenSoon.opensWithin(place("Closed · Opens 11\u202FAM", false, sevenToSeven), thu(6, 45), 30))
        // Closed while the hours say open: not counted as opening.
        assertFalse(OpenSoon.keeps(place("Closed", false, sevenToSeven), thu(8), 30))
        assertFalse(OpenSoon.keeps(place(null, null, sevenToSeven, temp = true), thu(6, 45), 30))
        assertFalse(OpenSoon.keeps(place(null, null, sevenToSeven, perm = true), thu(6, 45), 30))
    }

    @Test fun noStatusAndNoHoursIsLeftOut() {
        assertFalse(OpenSoon.keeps(place(null, null, emptyList()), thu(6, 45), 30))
        // A status with no hours: open passes, opening soon cannot be told from another day.
        assertTrue(OpenSoon.keeps(place("Open 24 hours", true, emptyList()), thu(3), 30))
        assertFalse(OpenSoon.keeps(place("Closed · Opens 7\u202FAM", false, emptyList()), thu(6, 45), 30))
    }

    @Test fun velasOwnPlacesHaveHoursAndNoStatus() {
        // A place pack row: OSM's tag turned into lines from Monday, no status text.
        val pack = place(null, null, OsmHours.lines("Mo-Su 07:00-19:00"))
        assertTrue(OpenSoon.keeps(pack, thu(6, 45), 30))
        assertFalse(OpenSoon.keeps(pack, thu(6, 45), 0))
        assertTrue(OpenSoon.keeps(pack, thu(12), 0))
        assertFalse(OpenSoon.keeps(pack, thu(6), 30))
    }

    @Test fun frenchReadsTheStatusTimeAgainstTodaysLine() {
        val jours = listOf("jeudi", "vendredi", "samedi", "dimanche", "lundi", "mardi", "mercredi")
        val fr = place("Fermé · Ouvre à 07:00", false, jours.map { "$it: 07:00–19:00" })
        assertTrue(OpenSoon.opensWithin(fr, thu(6, 45), 30))
        assertFalse(OpenSoon.opensWithin(fr, thu(6), 30))
        // Sunday, closed: Monday's opening is not in Sunday's line.
        val semaine = listOf("dimanche: Fermé") + listOf("lundi", "mardi", "mercredi", "jeudi", "vendredi", "samedi").map { "$it: 07:00–15:00" }
        val dimanche = place("Fermé · Ouvre lun. à 07:00", false, semaine)
        assertFalse(OpenSoon.opensWithin(dimanche, sun(6, 45), 30))
        // After midnight's opening: tomorrow's line.
        val nuit = listOf("jeudi: 08:00–22:00") + jours.drop(1).map { "$it: 00:00–02:00" }
        assertTrue(OpenSoon.opensWithin(place("Fermé · Ouvre à 00:00", false, nuit), thu(23, 50), 30))
    }

    @Test fun aStatusNamingAnotherDayDoesNotPass() {
        // Monday 6:50 AM: the weekly hours open at 7, the status says Tuesday (a closure today).
        val mondayFirst = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday").map { "$it: 7\u202FAM–3\u202FPM" }
        val mon = LocalDateTime.of(2026, 12, 14, 6, 50)
        assertFalse(OpenSoon.opensWithin(place("Closed · Opens 7\u202FAM Tue", false, mondayFirst), mon, 30))
        assertTrue(OpenSoon.opensWithin(place("Closed · Opens 7\u202FAM", false, mondayFirst), mon, 30))
        val jours = listOf("lundi", "mardi", "mercredi", "jeudi", "vendredi", "samedi", "dimanche")
        assertFalse(OpenSoon.opensWithin(place("Fermé · Ouvre à 07:00 mar.", false, jours.map { "$it: 07:00–15:00" }), mon, 30))
    }

    @Test fun anotherLanguagesHoursNeedAWholeWeek() {
        // Google leaves out a day with no hours, so a short list does not say which line is today.
        val six = listOf("vendredi", "samedi", "dimanche", "lundi", "mardi", "mercredi").map { "$it: 07:00–19:00" }
        assertFalse(OpenSoon.opensWithin(place("Fermé · Ouvre à 07:00", false, six), thu(6, 45), 30))
    }

    private fun at(id: String, km: Double, lat: Double = 38.55, lng: Double = -121.74, fid: String? = id) =
        Place(id, id, LatLng(lat, lng), featureId = fid, distanceMeters = km * 1000)

    @Test fun theOpenNowAnswerJoinsInsideTheNarrowedView() {
        val plain = listOf(at("a", 1.0))
        val inside = at("in", 0.5, lat = 38.55)
        val outside = at("out", 0.2, lat = 38.70)
        val view = doubleArrayOf(38.50, -121.80, 38.60, -121.70) // south, west, north, east
        assertEquals(listOf("in", "a"), OpenSoon.join(plain, listOf(inside, outside), view, rank = true).map { it.id })
        // Nothing of it inside: none joins (the view's search does not widen).
        assertEquals(listOf("a"), OpenSoon.join(plain, listOf(outside), view, rank = true).map { it.id })
        // Not narrowed: all of it.
        assertEquals(listOf("out", "in", "a"), OpenSoon.join(plain, listOf(inside, outside), null, rank = true).map { it.id })
    }

    @Test fun rankedByTheDistancesBothAnswersCarry() {
        // "pizza near sacramento": both answers measured from the town, not from the user. The
        // join orders by those distances and measures nothing again.
        val plain = listOf(at("far-open", 6.0), at("near-plain", 0.3))
        val extra = listOf(at("mid", 2.0), at("near-plain", 0.3))
        assertEquals(listOf("near-plain", "mid", "far-open"), OpenSoon.join(plain, extra, null, rank = true).map { it.id })
        assertEquals(listOf(6000.0, 300.0), OpenSoon.join(plain, extra, null, rank = false).take(2).map { it.distanceMeters })
    }

    @Test fun unrankedTheNewPlacesFollowAndTheNearbyExtrasStayLast() {
        // A name keeps Google's order, and the appended nearby places stay appended.
        val plain = listOf(at("b", 5.0), at("a", 1.0))
        val after = listOf(at("ambient", 0.1, fid = null), at("dup", 0.4, fid = "x"))
        val extra = listOf(at("c", 0.2), Place("dup2", "dup", LatLng(38.55, -121.74), featureId = "x", distanceMeters = 400.0))
        assertEquals(listOf("b", "a", "c", "dup2", "ambient"), OpenSoon.join(plain, extra, null, rank = false, after = after).map { it.id })
    }
}
