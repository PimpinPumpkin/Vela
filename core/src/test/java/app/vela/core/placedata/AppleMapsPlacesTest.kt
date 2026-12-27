package app.vela.core.placedata

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppleMapsPlacesTest {
    private fun parse(f: String) = AppleMapsPlaces.parse(Fixtures.text(f))

    @Test fun `a grocery store reads name address contact hours rating reviews and photos`() {
        val p = parse("apple_coop.json").first()
        assertEquals("Davis Food Co-op", p.name)
        assertEquals("620 G St, Davis, CA 95616", p.address)
        assertEquals("+1 (530) 758-2667", p.phone)
        assertEquals("http://davisfood.coop", p.website)
        assertEquals("Grocery Store", p.category)
        assertEquals(38.5494534, p.location!!.lat, 1e-6)
        assertEquals(7, p.hours.size)
        assertEquals("Monday: 7 AM–10 PM", p.hours[0])
        assertEquals("Sunday: 7 AM–10 PM", p.hours[6])
        assertEquals(RatingInfo(4.1, 305, "Yelp", true), p.rating)
        assertEquals(2, p.reviews.size)
        assertEquals(4.0, p.reviews[0].rating!!, 0.0)
        assertTrue(p.reviews[0].text.startsWith("I was so excited"))
        assertEquals(3, p.photoUrls.size)
        assertTrue(p.photoUrls.all { it.startsWith("https://is1-ssl.mzstatic.com/image/thumb/") && it.endsWith("/800x600bb.jpg") })
        assertFalse(p.permanentlyClosed)
    }

    @Test fun `other candidates of the same reply are returned in order`() {
        assertEquals(listOf("Davis Food Co-op", "Taqueria Davis", "Mercado Davis"), parse("apple_coop.json").map { it.name })
    }

    @Test fun `a hospital has 24 hour hours and its emergency room is a child with its own hours`() {
        val all = parse("apple_ucdmc.json")
        val parent = all.first { it.name == "UC Davis Medical Center" }
        assertEquals("Open 24 hours", parent.hours.first().substringAfter(": "))
        assertEquals("4301 X St, Sacramento, CA 95817", parent.address)
        val rows = AppleMapsPlaces.childHours(parent, all)
        assertEquals(1, rows.size)
        assertEquals("Emergency Room", rows[0].label)
        assertEquals(List(7) { "${HoursText.DAYS[it]}: Open 24 hours" }, rows[0].lines)
    }

    @Test fun `Apple own 0 to 100 score is rescaled and not marked as stars`() {
        val r = parse("apple_ucdmc.json").first().rating!!
        assertEquals(4.25, r.value, 1e-9)
        assertEquals(66, r.count)
        assertFalse(r.isStars)
        assertEquals("Apple Maps", r.provider)
    }

    @Test fun `a permanent closure flag and the closure hours set both mark the place closed with no hours`() {
        val p = parse("apple_redrum.json").single()
        assertTrue(p.permanentlyClosed)
        assertTrue(p.hours.isEmpty())
        assertEquals("978 Olive Dr, Davis, CA 95616", p.address)
    }

    @Test fun `a date bounded special hours set is kept apart from the normal week`() {
        val shop = parse("apple_peets.json").first { it.name == "Philz Coffee" }
        assertEquals(7, shop.hours.size)
        assertEquals(1, shop.specialHours.size)
        val s = shop.specialHours[0]
        assertEquals(1795766400L, s.fromEpochSec)
        assertTrue(s.toEpochSec!! > s.fromEpochSec!!)
        assertEquals(7, s.lines.size)
    }

    @Test fun `a transit record keeps its short address and the country line is dropped`() {
        val p = parse("apple_amtrak.json").single()
        assertEquals("Davis Station", p.name)
        assertEquals("Davis, CA", p.address)
        assertEquals("Train Station", p.category)
        assertEquals(3.2, p.rating!!.value, 1e-9)
        assertNull(p.phone)
    }

    @Test fun `garbage and a changed format give an empty list not an exception`() {
        assertTrue(AppleMapsPlaces.parse("<html>blocked</html>").isEmpty())
        assertTrue(AppleMapsPlaces.parse("{\"mapsResult\":[{\"place\":{\"component\":[{\"type\":\"X\"}]}},5,null]}").isEmpty())
        assertTrue(AppleMapsPlaces.parse("{}").isEmpty())
    }

    @Test fun `the request carries the name and the point`() {
        val req = AppleMapsPlaces.request("Davis Food Co-op", LatLng(38.54931, -121.74002))
        assertEquals("https://maps.apple.com/data/search", req.url)
        assertTrue(req.jsonBody!!.contains("\"q\":\"Davis Food Co-op\""))
        assertTrue(req.jsonBody!!.contains("\"lat\":38.54931"))
        assertNotNull(req.headers["Origin"])
    }

    @Test fun `a blank or half filled photo template falls back to the regular url`() {
        fun reply(template: String) = """{"mapsResult":[{"place":{"component":[
            {"type":"COMPONENT_TYPE_ENTITY","valuesAvailable":true,"value":[{"entity":{"name":[{"stringValue":"X"}]}}]},
            {"type":"COMPONENT_TYPE_CATEGORIZED_PHOTOS","valuesAvailable":true,"value":[{"categorizedPhotos":{"photo":[{"photo":{"photoVersion":[
              {"urlType":"URL_TYPE_AMP_TEMPLATE","url":"$template"},{"urlType":"URL_TYPE_REGULAR","url":"https://img.test/p.jpg"}]}}]}}]}]}}]}"""
        assertEquals(listOf("https://img.test/p.jpg"), AppleMapsPlaces.parse(reply("")).single().photoUrls)
        assertEquals(listOf("https://img.test/p.jpg"), AppleMapsPlaces.parse(reply("https://t.test/{w}x{h}{c}.{f}")).single().photoUrls)
        assertEquals(listOf("https://t.test/800x600.jpg"), AppleMapsPlaces.parse(reply("https://t.test/{w}x{h}.{f}")).single().photoUrls)
    }

    @Test fun `a corrupt review time or a null rating category does not lose the place or its rating`() {
        val body = """{"mapsResult":[{"place":{"component":[
            {"type":"COMPONENT_TYPE_ENTITY","valuesAvailable":true,"value":[{"entity":{"name":[{"stringValue":"X"}]}}]},
            {"type":"COMPONENT_TYPE_RATING","valuesAvailable":true,"value":[{"rating":{"ratingType":"APPLE_RATING","score":80,"maxScore":100,"appleRatingCategory":null}}]},
            {"type":"COMPONENT_TYPE_REVIEW","valuesAvailable":true,"value":[{"review":{"snippet":[{"stringValue":"Fine"}],"reviewTime":1e18}}]}]}}]}"""
        val p = AppleMapsPlaces.parse(body).single()
        assertEquals(4.0, p.rating!!.value, 1e-9)
        assertNull(p.reviews.single().dateText)
    }

    @Test fun `a user rating on a ten point scale is rescaled to five`() {
        val body = """{"mapsResult":[{"place":{"component":[
            {"type":"COMPONENT_TYPE_ENTITY","valuesAvailable":true,"value":[{"entity":{"name":[{"stringValue":"X"}]}}]},
            {"type":"COMPONENT_TYPE_RATING","valuesAvailable":true,"value":[{"rating":{"ratingType":"USER_RATING","score":8.6,"maxScore":10}}]}]}}]}"""
        assertEquals(4.3, AppleMapsPlaces.parse(body).single().rating!!.value, 1e-9)
    }

    @Test fun `a hospital emergency room named with or without a dash is a row and its surgery and cardiac units are not`() {
        val at = LatLng(37.0, -122.0)
        val night = listOf("Monday: Open 24 hours")
        val day = listOf("Monday: 8 AM–5 PM")
        fun p(name: String, hours: List<String>, near: LatLng? = at) = ParsedPlace(PlaceDataSource.APPLE, name, near, hours = hours)
        val parent = p("Lakeside General Hospital", night)
        val all = listOf(
            parent,
            p("Lakeside General Hospital Emergency Room", night),
            p("Lakeside General Hospital - General Surgery Unit", day),
            p("Lakeside General Hospital - Cardiac Intensive Care", day),
            p("Lakeside General Hospital - Urgent Care", day),
            p("Other Hospital Emergency Room", night),
            p("Lakeside General Hospital Emergency Room Annex", night, LatLng(37.1, -122.0)),
        )
        val rows = AppleMapsPlaces.childHours(parent, all)
        assertEquals(listOf("Emergency Room", "Urgent Care"), rows.map { it.label })
        assertEquals(night, rows[0].lines)
    }
}
