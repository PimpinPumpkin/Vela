package app.vela.core.area

import app.vela.core.data.google.GoogleResponse
import app.vela.core.data.google.parse.SearchParser
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AreaHotelAttractionTest {
    private fun place(name: String, rating: Double?, reviews: Int?, closed: Boolean = false) = Place(
        id = "g:$name", name = name, location = LatLng(38.5449, -121.7405),
        rating = rating, reviewCount = reviews, permanentlyClosed = closed,
    )

    @Test fun priceParsingExtractsAmountAndCurrency() {
        val ca = HotelParser.parsePrice("CA$97")
        assertEquals(97.0, ca!!.amount, 0.001); assertEquals("CAD", ca.currency); assertEquals("CA$97", ca.raw)
        val us = HotelParser.parsePrice("$113")
        assertEquals(113.0, us!!.amount, 0.001); assertEquals("USD", us.currency)
        assertEquals(1234.0, HotelParser.parsePrice("CA$1,234")!!.amount, 0.001)
        assertEquals(88.5, HotelParser.parsePrice("88.50 USD")!!.amount, 0.001)
        assertNull(HotelParser.parsePrice(null))
        assertNull(HotelParser.parsePrice(""))
        assertNull(HotelParser.parsePrice("Free"))
        assertNull(HotelParser.parsePrice("CA$"))
    }

    @Test fun missingPriceStaysNullNeverZero() {
        val offer = HotelParser.fromPlace(place("Davis Hotel", 4.0, 100))
        assertNull(offer.priceText); assertNull(offer.priceAmount); assertNull(offer.priceCurrency)
    }

    @Test fun starClassParsing() {
        assertEquals(3, HotelParser.starCount("3 stars"))
        assertEquals(4, HotelParser.starCount("4-star"))
        assertEquals(null, HotelParser.starCount(null))
        assertEquals(null, HotelParser.starCount("Hotel"))
    }

    @Test fun hotelBlockParsesFromSearchReplyNode() {
        // One hotel entry as the category search returns it: hotel block at node [35].
        val root = GoogleResponse.parse(hotelReply())
        val result = SearchParser.parse("hotels", root, near = LatLng(49.05, -122.30))
        assertEquals(1, result.places.size)
        val hotel = result.places[0]
        assertEquals("CA$97", hotel.hotelPriceText)
        assertEquals("3 stars", hotel.hotelStarClass)
        assertEquals("2026-12-06", hotel.hotelCheckIn)
        assertEquals("2026-12-07", hotel.hotelCheckOut)
        val offer = HotelParser.fromPlace(hotel)
        assertEquals(97.0, offer.priceAmount!!, 0.001)
        assertEquals("CAD", offer.priceCurrency)
        assertEquals(3, offer.starCount)
        assertEquals("2026-12-06", offer.checkIn)
    }

    @Test fun fanFavoritesRankMeasuredAbbotsfordList() {
        // Measured list in sources.md (rating / reviews).
        val places = listOf(
            place("Sunset Swing", 4.7, 88),
            place("Welcome To Abbotsford Sign", 4.0, 4),
            place("International Friendship Garden", 4.5, 268),
            place("Steam Alley", 5.0, 2),
            place("Fraser River Heritage Park", 4.7, 1260),
            place("Mill Lake Park", 4.6, 4251),
            place("Eagle Mountain Park", 4.6, 419),
            place("Gardner Park", 4.4, 285),
            place("Castle Fun Park", 4.4, 6606),
        )
        val ranked = AttractionRanking.rank(places)
        val names = ranked.map { it.name }
        assertTrue("Mill Lake Park" in names)
        assertTrue("Castle Fun Park" in names)
        // The two measured leaders rank above the low-review rows, which are dropped entirely.
        assertTrue(names.indexOf("Mill Lake Park") < names.indexOf("International Friendship Garden"))
        assertTrue(names.indexOf("Castle Fun Park") < names.indexOf("International Friendship Garden"))
        assertTrue("Welcome To Abbotsford Sign" !in names)
        assertTrue("Steam Alley" !in names)
        // Rating with too few reviews never qualifies, even at 5.0.
        assertTrue(ranked.all { (it.reviewCount ?: 0) >= 50 && it.rating != null })
    }

    @Test fun rankingDropsClosedCapsAtTenAndNeedsRating() {
        val many = (1..15).map { place("Place $it", 4.0 + it * 0.01, 100 + it * 100) } +
            listOf(place("Closed Gem", 5.0, 9999, closed = true), place("No Rating", null, 9999), place("Few Reviews", 5.0, 49))
        val ranked = AttractionRanking.rank(many)
        assertEquals(10, ranked.size)
        assertTrue(ranked.none { it.permanentlyClosed })
        assertTrue(ranked.none { it.name == "No Rating" || it.name == "Few Reviews" })
        // Score is rating weighted by log of reviews: a 5.0 with 50 reviews beats a 4.0 with 60.
        val pair = AttractionRanking.rank(listOf(place("Low Rated", 4.0, 60), place("High Rated", 5.0, 50)))
        assertEquals("High Rated", pair[0].name)
    }

    @Test fun policyShowsOnlySectionsWithDataAndNeverEvents() {
        val city = Place(
            id = "g:city", name = "Davis", location = LatLng(38.5449, -121.7405),
            areaType = "locality", address = "Sacramento Valley, CA, United States",
            editorialSummary = "Davis is a city in California.",
            descriptionSourceLabel = "Wikipedia",
            descriptionSourceUrl = "https://en.wikipedia.org/wiki/Davis,_California",
        )
        val empty = AreaSheetBuilder.build(city.copy(editorialSummary = null, address = null), currentMonth = 11)
        assertEquals(emptyList<AreaSection>(), AreaSheetPolicy.sections(empty))
        val full = AreaSheetBuilder.build(
            city,
            hotels = listOf(place("Davis Hotel", 4.2, 300)),
            attractions = listOf(place("Park", 4.6, 500)),
            currentMonth = 11,
        )
        assertEquals(
            listOf(AreaSection.DESCRIPTION, AreaSection.HOTELS, AreaSection.ATTRACTIONS, AreaSection.REGION),
            AreaSheetPolicy.sections(full),
        )
        assertEquals("Wikipedia", full.description!!.sourceLabel)
        assertEquals(AreaKind.CITY, full.kind)
    }

    private fun hotelReply(): String {
        val node = MutableList(260) { "null" }
        node[9] = "[null,null,49.0377,-122.3342]"
        node[11] = "\"Best Western Plus Regency Inn\""
        node[13] = "[\"Hotel\"]"
        node[4] = "[null,null,null,null,null,null,null,4.1,1710]"
        val hotel = MutableList(54) { "null" }
        hotel[0] = "\"2026-12-06\""; hotel[1] = "\"2026-12-07\""; hotel[6] = "\"3 stars\""; hotel[9] = "\"CA$97\""; hotel[37] = "\"CA$97\""
        node[35] = hotel.joinToString(",", "[", "]")
        val entry = "[null,${node.joinToString(",", "[", "]")}]"
        val root = MutableList(65) { "null" }
        root[64] = "[$entry]"
        return root.joinToString(",", "[", "]")
    }
}
