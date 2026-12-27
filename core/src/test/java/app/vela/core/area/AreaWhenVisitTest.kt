package app.vela.core.area

import app.vela.core.data.google.GoogleResponse
import app.vela.core.data.google.parse.SearchParser
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The "When to visit" card: season ranges, month icons and which area kinds carry it (real replies resources/area/whenvisit). */
class AreaWhenVisitTest {
    private fun first(n: String): Place =
        SearchParser.parse(n, GoogleResponse.parse(javaClass.getResource("/area/whenvisit/$n.txt")!!.readText()), LatLng(0.0, 0.0)).places.first()

    private fun sheet(n: String): AreaSheetData {
        val rows = (1..12).map { MonthlyClimate(it, ClimateOrder.labelFor(it), 10.0, 2.0, popularity = 2) }
        return AreaSheetBuilder.build(first(n).copy(editorialSummary = "x"), openMeteoClimate = ClimateTable(rows, ClimateSource.SEARCH), currentMonth = 11)
    }

    @Test fun seasonRangesReadLikeGoogle() {
        assertEquals("Jul\u2013Oct", AreaSeasons.range(listOf(7, 8, 9, 10)))
        assertEquals("Mar\u2013Jun", AreaSeasons.range(listOf(6, 5, 4, 3)))
        assertEquals("Nov\u2013Feb", AreaSeasons.range(listOf(11, 12, 1, 2)))
        assertEquals("Jul", AreaSeasons.range(listOf(7)))
        assertEquals("Jan, Mar", AreaSeasons.range(listOf(1, 3)))
        assertNull(AreaSeasons.range(emptyList()))
        assertNull(AreaSeasons.range(listOf(0, 13)))
    }

    @Test fun onlyCitiesCarryTheCard() {
        for (c in listOf("Reykjavik", "Paris")) {
            val d = sheet(c)
            assertEquals(c, AreaKind.CITY, d.kind)
            assertTrue(c, AreaSection.CLIMATE in AreaSheetPolicy.sections(d))
        }
        for (c in listOf("Tokyo", "Iceland", "Japan", "Texas", "Europe")) {
            val d = sheet(c)
            assertFalse("$c ${d.kind}", AreaSection.CLIMATE in AreaSheetPolicy.sections(d))
        }
    }

    @Test fun eachReplyIsTheKindOfAreaItNames() {
        assertEquals(AreaKind.COUNTRY, AreaClassifier.classify(first("Iceland")))
        assertEquals(AreaKind.COUNTRY, AreaClassifier.classify(first("Japan")))
        assertEquals(AreaKind.REGION, AreaClassifier.classify(first("Texas")))
        // Google's "Tokyo" is the prefecture, an administrative area, not a city.
        assertEquals(AreaKind.REGION, AreaClassifier.classify(first("Tokyo")))
        assertEquals(AreaKind.CONTINENT, AreaClassifier.classify(first("Europe")))
    }

    private fun row(icon: WeatherIconKind, mm: Double? = null) = MonthlyClimate(1, "Jan", 3.0, -3.0, rainMm = mm, icon = icon)

    @Test fun monthIconsFollowTheConditionAndAmount() {
        assertEquals(MonthIconSpec(true, false, Precip.NONE, 0), MonthIcons.spec(row(WeatherIconKind.SUNNY)))
        assertEquals(MonthIconSpec(true, true, Precip.NONE, 0), MonthIcons.spec(row(WeatherIconKind.PARTLY_CLOUDY)))
        assertEquals(MonthIconSpec(false, true, Precip.NONE, 0), MonthIcons.spec(row(WeatherIconKind.CLOUDY)))
        assertEquals(MonthIconSpec(true, true, Precip.RAIN, 3), MonthIcons.spec(row(WeatherIconKind.RAIN, 90.0)))
        // Reykjavik: December a sun and one flake, November a cloud and two, January a cloud of flakes.
        assertEquals(MonthIconSpec(true, true, Precip.SNOW, 1), MonthIcons.spec(row(WeatherIconKind.SNOW, 40.0)))
        assertEquals(MonthIconSpec(false, true, Precip.SNOW, 2), MonthIcons.spec(row(WeatherIconKind.SNOW, 60.0)))
        assertEquals(MonthIconSpec(false, true, Precip.SNOW, 3), MonthIcons.spec(row(WeatherIconKind.SNOW, 90.0)))
    }

    @Test fun everyConditionKindHasAnIcon() {
        for (k in WeatherIconKind.values()) assertTrue(k.name, MonthIcons.spec(row(k, 10.0)).let { it.sun || it.cloud })
    }
}
