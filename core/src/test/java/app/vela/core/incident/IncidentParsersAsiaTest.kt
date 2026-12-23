package app.vela.core.incident

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The parsers for Korea's UTIC and Japan's JARTIC, each on a small sample in the shape the service serves. */
class IncidentParsersAsiaTest {
    private val now = java.time.Instant.parse("2026-11-30T04:00:00Z").toEpochMilli()

    private fun res(name: String) = javaClass.getResource("/incident/$name")!!.readText()

    @Test fun northernTerritoryAndWesternAustraliaKeepWhatStopsACar() {
        val nt = IncidentParsers.northernTerritory(res("nt_sample.json"), "nt-test", null)
        assertEquals("Arnhem Highway CONSTRUCTION, Wildman River 4Wd CLOSURE, Batchelor Road HAZARD, Kirkimbie Propacc CLOSURE, The Garden Road HAZARD, Jim Jim Falls Road CLOSURE, Point Stuart 4Wd CLOSURE", nt.joinToString { "${it.title} ${it.kind}" })
        assertEquals(-12.6577, nt[0].lat, 0.001)
        val wa = IncidentParsers.westernAustralia(res("wa_sample.json"), "wa-test", null)
        assertEquals(
            listOf(IncidentKind.HAZARD, IncidentKind.HAZARD, IncidentKind.LANE_CLOSURE, IncidentKind.HAZARD, IncidentKind.WEATHER, IncidentKind.ACCIDENT, IncidentKind.WEATHER, IncidentKind.CLOSURE, IncidentKind.WEATHER, IncidentKind.CLOSURE, IncidentKind.LANE_CLOSURE, IncidentKind.HAZARD),
            wa.map { it.kind },
        )
        assertEquals("South Coast Hwy", wa[1].title); assertEquals("Flooded road \u00B7 Marble Bar Rd", wa[4].title)
        for (bad in listOf("", "<html>Request rejected</html>", res("wa_sample.json").take(900), "{\"error\":{\"code\":400}}")) assertTrue(IncidentParsers.westernAustralia(bad, "x", null).isEmpty() && IncidentParsers.northernTerritory(bad, "x", null).isEmpty())
    }

    @Test fun koreaReadsCategoriesLanesAndExpiry() {
        val r = IncidentParsers.utic(res("utic_sample.xml"), "utic-test", null, now)
        // The first row is a pothole a driver reported, which the service files under "accident".
        assertEquals(listOf(IncidentKind.HAZARD, IncidentKind.CLOSURE, IncidentKind.LANE_CLOSURE), r.map { it.kind })
        assertTrue(r[1].line.size >= 2)
        assertTrue(r.all { it.title.isEmpty() && it.detail.isEmpty() })
        val ctrl = """<content><list><INCIDENT_ID>K1</INCIDENT_ID><LOCATION_TYPE_CD>C0101</LOCATION_TYPE_CD>
            <LOCATION_DATA_X>127.0</LOCATION_DATA_X><LOCATION_DATA_Y>37.5</LOCATION_DATA_Y>
            <START_DATE>2026년 11월 30일  09시 22분</START_DATE><END_DATE>2026년 11월 30일  16시 52분</END_DATE>
            <INCIDENT_TITLE>&lt;통제&gt;::평천로::해든교회::삼산삼거리::1차로::공사::공사</INCIDENT_TITLE>
            <INCIDENT_TYPE_CD>5</INCIDENT_TYPE_CD></list>
            <list><INCIDENT_ID>K2</INCIDENT_ID><LOCATION_TYPE_CD>C0101</LOCATION_TYPE_CD>
            <LOCATION_DATA_X>127.1</LOCATION_DATA_X><LOCATION_DATA_Y>37.6</LOCATION_DATA_Y>
            <START_DATE>2026년 11월 20일  09시 00분</START_DATE><END_DATE>2026년 11월 21일  09시 00분</END_DATE>
            <INCIDENT_TITLE>&lt;사고&gt;::old</INCIDENT_TITLE><INCIDENT_TYPE_CD>1</INCIDENT_TYPE_CD></list></content>"""
        val c = IncidentParsers.utic(ctrl, "utic-test", null, now)
        assertEquals(IncidentKind.ACCIDENT, IncidentParsers.utic(ctrl, "utic-test", null, java.time.Instant.parse("2026-11-20T03:00:00Z").toEpochMilli()).single().kind)
        assertEquals(listOf("K1"), c.map { it.id.substringAfter("kr:") })
        assertEquals(IncidentKind.LANE_CLOSURE, c[0].kind)
    }

    @Test fun japanReadsRegulationsAndSkipsCongestionAndGeometries() {
        val r = IncidentParsers.jartic(res("jartic_sample.json"), "jartic-test", null)
        assertEquals(
            listOf(IncidentKind.CLOSURE, IncidentKind.LANE_CLOSURE, IncidentKind.HAZARD, IncidentKind.HAZARD, IncidentKind.LANE_CLOSURE),
            r.map { it.kind },
        )
        assertTrue(r[0].line.size > 1)
        assertTrue(r.all { it.title.isEmpty() })
    }

    @Test fun catalogCoversKorea() {
        val kr = IncidentFeeds.covering(IncidentBox(37.4, 126.7, 37.7, 127.2)).first { it.id == "utic.go.kr" }
        val small = kr.urlsFor(IncidentBox(37.4, 126.7, 37.7, 127.2))
        assertEquals(1, small.size)
        assertTrue(small[0].contains("min_x=126.7") && small[0].contains("mapViewIncidentList.do"))
        assertTrue(kr.urlsFor(IncidentBox(33.0, 124.0, 43.0, 132.0)).isEmpty())
    }
}
