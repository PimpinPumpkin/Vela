package app.vela.core.placedata

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BingPlaceCardTest {
    private fun parse(f: String) = BingPlaceCard.parse(Fixtures.text(f))

    @Test fun `a single place card reads entity fields weekly hours description reviews and photos`() {
        val all = parse("bing_coop.html")
        assertEquals(1, all.size)
        val p = all.single()
        assertEquals("Davis Food Co-op", p.name)
        assertEquals("620 G St, Davis, CA 95616", p.address)
        assertEquals("+1 530-758-2667", p.phone)
        assertEquals("http://davisfood.coop/", p.website)
        assertEquals("Grocery store", p.category)
        assertEquals(38.5494, p.location!!.lat, 1e-3)
        assertEquals(RatingInfo(4.0, 305, "Yelp", true), p.rating)
        assertEquals("Closed now, opens at 7 a.m.", p.statusText)
        // The table lists Friday first; the lines are Monday first. Thursday carries a short day.
        assertEquals("Monday: 7 AM–10 PM", p.hours[0])
        assertEquals("Thursday: 7 AM–1 PM", p.hours[3])
        assertEquals(7, p.hours.size)
        assertTrue(p.description!!.startsWith("The Davis Food Co-op is"))
        assertEquals(3, p.reviews.size)
        assertEquals("Erin H.", p.reviews[0].author)
        assertEquals(5.0, p.reviews[0].rating!!, 0.0)
        assertEquals("Nov 9, 2026", p.reviews[0].dateText)
        assertEquals(6, p.photoUrls.size)
        assertTrue(p.photoUrls.all { it.startsWith("https://www.bing.com/th?id=OLC.") && !it.contains("Yelp") })
    }

    @Test fun `a 24 hour card with no table still gives seven day lines`() {
        val p = parse("bing_ucdmc.html").first()
        assertEquals("UC Davis Medical Center", p.name)
        assertEquals("Open 24 hours", p.statusText)
        assertEquals(List(7) { "${HoursText.DAYS[it]}: Open 24 hours" }, p.hours)
        assertEquals("Medical center", p.category)
        assertNull(p.rating)
    }

    @Test fun `a list answer gives every candidate as entity data only and no hours table`() {
        val all = parse("bing_peets_list.html")
        assertEquals(4, all.size)
        assertEquals("232 Shields Ave, Davis, CA 95616", all[0].address)
        assertEquals(RatingInfo(4.0, 7, "Yelp", true), all[0].rating)
        assertTrue(all.all { it.name.startsWith("Peet") })
        assertTrue(all.all { it.reviews.isEmpty() && it.description == null })
    }

    @Test fun `a closed business card is flagged and has no hours`() {
        val p = parse("bing_redrum.html").single()
        assertTrue(p.permanentlyClosed)
        assertTrue(p.hours.isEmpty())
        assertEquals("978 Olive Dr, Davis, CA 95616", p.address)
    }

    @Test fun `the bike parking card for the station is parsed under its own name so the matcher can refuse it`() {
        val p = parse("bing_amtrak.html").single()
        assertTrue(p.name.startsWith("BikeLink"))
        assertEquals("Bike parking", p.category)
        assertFalse(PlaceMatcher.evaluate(Fixtures.amtrak, p).accepted)
    }

    @Test fun `hour ranges are rewritten in the Google style`() {
        assertEquals("7 AM–10 PM", BingPlaceCard.rangeText("7 a.m. - 10 p.m."))
        assertEquals("10:30 AM–12 PM", BingPlaceCard.rangeText("10:30 a.m. - noon"))
        assertEquals("12 AM–5 PM", BingPlaceCard.rangeText("midnight - 5 p.m."))
        assertEquals("Open 24 hours", BingPlaceCard.rangeText("Open 24 hours"))
        assertEquals("Closed", BingPlaceCard.rangeText("closed"))
        assertEquals("By appointment", BingPlaceCard.rangeText("By appointment"))
    }

    @Test fun `html entities in attributes decode`() {
        assertEquals("a \"b\" & c's ·", BingPlaceCard.unescape("a &quot;b&quot; &amp; c&#39;s &#183;"))
    }

    @Test fun `garbage gives an empty list`() {
        assertTrue(BingPlaceCard.parse("<html>captcha</html>").isEmpty())
        assertTrue(BingPlaceCard.parse("data-entity=\"{&quot;entity&quot;:\"").isEmpty())
    }

    @Test fun `the request has the query the point and the cookie`() {
        val req = BingPlaceCard.request("Davis Food Co-op 620 G St Davis", LatLng(38.54931, -121.74002))
        assertTrue(req.url.startsWith("https://www.bing.com/maps/overlaybfpr?q=Davis%20Food%20Co-op%20620%20G%20St%20Davis&"))
        assertTrue(req.url.contains("bmpoint=38.549310%2C-121.740020"))
        assertNotNull(req.headers["Cookie"])
    }
}
