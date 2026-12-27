package app.vela.core.area

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class AreaReviewFixesTest {
    private fun b64(s: String): String = Base64.getEncoder().encodeToString(s.toByteArray(Charsets.ISO_8859_1))
    private fun cityPlace(url: String?): Place = Place(
        id = "g:city", name = "Davis", location = LatLng(38.5449, -121.7405),
        areaType = "locality", address = "Sacramento Valley, CA, United States",
        editorialSummary = "Davis is a city in California.",
        descriptionSourceLabel = "Wikipedia", descriptionSourceUrl = url,
    )

    @Test fun decodePrefersLocalityOverPoliticalAndNeedsBoundaries() {
        assertEquals("locality", AreaClassifier.decodePlaceType(b64("Davis locality political")))
        assertEquals("country", AreaClassifier.decodePlaceType(b64("places country political")))
        assertNull(AreaClassifier.decodePlaceType(b64("real_estate_agency")))
        assertNull(AreaClassifier.decodePlaceType(b64("city_hall")))
        assertNull(AreaClassifier.decodePlaceType(b64("country_club")))
    }

    @Test fun starCountIgnoresDecimalPoint() {
        assertEquals(3, HotelParser.starCount("3.5 stars"))
        assertEquals(2, HotelParser.starCount("2.5-star hotel"))
        assertEquals(3, HotelParser.starCount("3 stars"))
        assertNull(HotelParser.starCount("0 stars"))
    }

    @Test fun parsePriceHandlesDecimalComma() {
        assertEquals(97.5, HotelParser.parsePrice("€97,50")!!.amount, 0.001)
        assertEquals("EUR", HotelParser.parsePrice("€97,50")!!.currency)
        assertEquals(120.0, HotelParser.parsePrice("120,00 EUR")!!.amount, 0.001)
        assertEquals(1234.0, HotelParser.parsePrice("CA$1,234")!!.amount, 0.001)
    }

    @Test fun searchClimateKeepsValidJsonWithEscapedQuotes() {
        val base = searchHydrated()
        val withQuote = base.replace("average high", "average \\\"mild\\\" high")
        val table = SearchClimateParser.parse(withQuote, currentMonth = 11)
        assertNotNull(table)
        assertEquals(12, table!!.rows.size)
        assertEquals(10.0, table.rows.first { it.month == 11 }.highC, 0.001)
        val escaped = base.replace("\\", "\\\\").replace("\"", "\\\"")
        assertNotNull(SearchClimateParser.parse(escaped, currentMonth = 1))
    }

    @Test fun extractBlockSkipsSiblingAndEarlierMarker() {
        val rows = (1..12).joinToString(",") { m ->
            val label = ClimateOrder.labelFor(m)
            "[\"$label\",[\"x\",1],[\"y\",2],[\"z\",3],\"t\"]"
        }
        val sibling = "[[0, 1], \"Temperatures\", [$rows]]"
        val block = SearchClimateParser.extractBlock(sibling, "\"Temperatures\"")
        assertNotNull(block)
        assertEquals(false, block == "[0, 1]")
        assertEquals(true, block!!.contains("\"Jan\""))
        val withPrefix = "{\"title\":\"Temperatures\"} " + searchHydrated()
        assertNotNull(SearchClimateParser.parse(withPrefix, currentMonth = 11))
    }

    @Test fun builderRotatesClimateAndFiltersUrl() {
        val rows = (1..12).map {
            MonthlyClimate(it, ClimateOrder.labelFor(it), highC = 10.0 + it, lowC = 1.0, icon = WeatherIconKind.SUNNY)
        }
        val janFirst = ClimateTable(rows, ClimateSource.SEARCH)
        val built = AreaSheetBuilder.build(cityPlace("https://en.wikipedia.org/wiki/Davis,_California"), searchClimate = janFirst, currentMonth = 7)
        assertEquals(7, built.climate!!.rows.first().month)
        assertEquals(listOf(7, 8, 9, 10, 11, 12, 1, 2, 3, 4, 5, 6), built.climate.rows.map { it.month })
        val js = AreaSheetBuilder.build(cityPlace("javascript:alert(1)"), currentMonth = 7)
        assertEquals("Davis is a city in California.", js.description!!.text)
        assertNull(js.description.sourceUrl)
        val blank = AreaSheetBuilder.build(cityPlace("   "), currentMonth = 7)
        assertNull(blank.description!!.sourceUrl)
    }

    private fun searchHydrated(): String = """
        {"x":[["Temperatures",10,[["Jan",["3°",3],["0°",0],["7°",7],"January's average high text"],["Feb",["5°",5],["1°",1],["9°",9],"February text"],["Mar",["7°",7],["3°",3],["11°",11],"March text"],["Apr",["10°",10],["5°",5],["15°",15],"April text"],["May",["13°",13],["8°",8],["18°",18],"May text"],["Jun",["16°",16],["10°",10],["21°",21],"June text"],["Jul",["18°",18],["12°",12],["24°",24],"July text"],["Aug",["18°",18],["12°",12],["25°",25],"August text"],["Sep",["15°",15],["10°",10],["21°",21],"September text"],["Oct",["11°",11],["6°",6],["15°",15],"October text"],["Nov",["6°",6],["3°",3],["10°",10],"November text"],["Dec",["3°",3],["0°",0],["6°",6],"December text"]],"Lows","Highs","(°C)","Average temperatures by month"]],
        ["Rainfall",10,["Days",[[null,101.6]]],[[["Jan",["201.6",201.6],16,"January rain"],["Feb",["134.1",134.1],13,"February rain"],["Mar",["147.3",147.3],15,"March rain"],["Apr",["113.1",113.1],12,"April rain"],["May",["92.4",92.4],10,"May rain"],["Jun",["67.4",67.4],8,"June rain"],["Jul",["41.4",41.4],4,"July rain"],["Aug",["44.7",44.7],4,"August rain"],["Sep",["79.6",79.6],8,"September rain"],["Oct",["150.3",150.3],12,"October rain"],["Nov",["232.7",232.7],17,"November rain"],["Dec",["197.1",197.1],17,"December rain"]]],"(millimeters)","Average rainfall by month"]]}
    """.trimIndent()

    private fun hotelReplyBlank9(): String {
        val node = MutableList(260) { "null" }
        node[9] = "[null,null,49.0377,-122.3342]"
        node[11] = "\"Best Western Plus Regency Inn\""
        node[13] = "[\"Hotel\"]"
        node[4] = "[null,null,null,null,null,null,null,4.1,1710]"
        val hotel = MutableList(54) { "null" }
        hotel[0] = "\"2026-12-06\""; hotel[1] = "\"2026-12-07\""; hotel[6] = "\"3 stars\""; hotel[9] = "\"\""; hotel[37] = "\"CA$97\""
        node[35] = hotel.joinToString(",", "[", "]")
        val entry = "[null,${node.joinToString(",", "[", "]")}]"
        val root = MutableList(65) { "null" }
        root[64] = "[$entry]"
        return root.joinToString(",", "[", "]")
    }
}
