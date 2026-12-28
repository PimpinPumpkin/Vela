package app.vela.ui.map

import app.vela.core.model.SavedPlace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The search page's Recent rows: status line split, airport glyph, and the fresh-cache match (SearchHomeUi.kt). */
class SearchHomeUiTest {
    private val now = 1_000_000_000_000L
    private val hour = 60 * 60 * 1000L

    @Test fun `closed status splits into a red head and a quiet tail`() {
        val s = RecentLine.parse("Closed ⋅ Opens 9:30 a.m.", false)!!
        assertEquals("Closed", s.head)
        assertEquals("Opens 9:30 a.m.", s.tail)
        assertEquals(RecentStatus.Kind.CLOSED, s.kind)
    }

    @Test fun `middle dot separator and an open place`() {
        val s = RecentLine.parse("Open · Closes 9 PM", true)!!
        assertEquals("Open", s.head)
        assertEquals("Closes 9 PM", s.tail)
        assertEquals(RecentStatus.Kind.OPEN, s.kind)
    }

    @Test fun `a single segment has no tail and a wrongly true openNow cannot green a closed line`() {
        assertNull(RecentLine.parse("Open 24 hours", true)!!.tail)
        assertEquals(RecentStatus.Kind.CLOSED, RecentLine.parse("Closed ⋅ Opens 5 AM", true)!!.kind)
        assertEquals(RecentStatus.Kind.CLOSED, RecentLine.parse("Opens 9 AM", null)!!.kind)
    }

    @Test fun `blank or missing status shows no line`() {
        assertNull(RecentLine.parse(null, null))
        assertNull(RecentLine.parse("   ", true))
        assertNull(RecentLine.parse(" ⋅ x", null))
    }

    @Test fun `airports are recognized by name or category in several languages`() {
        assertTrue(RecentLine.isAirport("International Airport", null))
        assertTrue(RecentLine.isAirport("Aéroport de Nice", null))
        assertTrue(RecentLine.isAirport("Frankfurt am Main", "Flughafen"))
        assertFalse(RecentLine.isAirport("Coffee House", "Cafe"))
    }

    private fun cached(id: String, name: String, lat: Double, lng: Double, ageMs: Long, status: String) =
        RecentLine.Cached(id, name, lat, lng, now - ageMs, RecentInfo(status, false, null))

    @Test fun `a fresh record of the same id gives the status and a stale one does not`() {
        val recent = SavedPlace("p1", "Corner Store", 38.5, -121.7)
        val fresh = RecentLine.match(listOf(recent), listOf(cached("p1", "Corner Store", 38.5, -121.7, hour, "Closed ⋅ Opens 9 AM")), now)
        assertEquals("Closed ⋅ Opens 9 AM", fresh["p1"]?.statusText)
        val stale = RecentLine.match(listOf(recent), listOf(cached("p1", "Corner Store", 38.5, -121.7, 4 * hour, "Closed")), now)
        assertTrue(stale.isEmpty())
    }

    @Test fun `a record under a different id matches by name within 60 m only`() {
        val recent = SavedPlace("row-9", "Corner Store", 38.5000, -121.7000)
        val near = cached("ftid", "Corner Store", 38.50030, -121.7000, hour, "Open ⋅ Closes 9 PM")
        val far = cached("ftid2", "Corner Store", 38.5100, -121.7000, hour, "Open ⋅ Closes 10 PM")
        assertEquals("Open ⋅ Closes 9 PM", RecentLine.match(listOf(recent), listOf(far, near), now)["row-9"]?.statusText)
        assertTrue(RecentLine.match(listOf(recent), listOf(far), now).isEmpty())
    }

    @Test fun `the newest fresh record wins`() {
        val recent = SavedPlace("p1", "Corner Store", 38.5, -121.7)
        val older = cached("p1", "Corner Store", 38.5, -121.7, 2 * hour, "Closed")
        val newer = cached("p1", "Corner Store", 38.5, -121.7, hour / 2, "Open ⋅ Closes 9 PM")
        assertEquals("Open ⋅ Closes 9 PM", RecentLine.match(listOf(recent), listOf(older, newer), now)["p1"]?.statusText)
    }

    @Test fun `the sizes hold together`() {
        // Text starts 80 dp in; a two-line row's center line is 35 dp down; the shortcuts row is 65 dp, 5 dp under the bar.
        assertEquals(80f, SearchHome.TextStart.value, 0.01f)
        assertEquals(35f, SearchHome.TwoLineCenterY.value, 0.01f)
        assertEquals(70f, SearchHome.ShortcutRowTop.value + SearchHome.ShortcutRowH.value, 0.01f)
        assertEquals(8f, SearchHome.BandH.value, 0.01f)
    }
}
