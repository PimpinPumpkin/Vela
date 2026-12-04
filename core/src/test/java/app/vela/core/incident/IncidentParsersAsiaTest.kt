package app.vela.core.incident

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Taiwan TDX, Korea UTIC and Japan JARTIC parsers, each on a small sample in the shape the service serves. */
class IncidentParsersAsiaTest {
    private val now = java.time.Instant.parse("2026-11-30T04:00:00Z").toEpochMilli()

    private fun res(name: String) = javaClass.getResource("/incident/$name")!!.readText()

    @Test fun taiwanMapsTypesToEnglishKindsAndSkipsCongestion() {
        val r = IncidentParsers.tdx(res("tdx_sample.json"), "tdx-test", null)
        assertEquals(
            listOf(IncidentKind.ACCIDENT, IncidentKind.LANE_CLOSURE, IncidentKind.CONSTRUCTION, IncidentKind.HAZARD, IncidentKind.CLOSURE, IncidentKind.HAZARD),
            r.map { it.kind },
        )
        assertEquals("Freeway 3 northbound, 45K+900", r[0].title)
        assertEquals("Freeway 1 northbound, 80K+900", r[1].title)
        assertEquals("Highway 62 westbound, 5K+700", r[2].title)
        assertEquals("Highway 17 northbound, 164K+385", r[4].title)
        assertTrue(r.none { it.detail.contains("壅塞") || it.title.contains("壅塞") })
        assertEquals("Freeway 1", IncidentParsers.twRoad("國道一號"))
        assertEquals("Freeway 1 Elevated", IncidentParsers.twRoad("國道一號高架"))
        assertEquals("Highway 7A", IncidentParsers.twRoad("台7甲"))
        // Sentinel lane tokens ("-1" none, "0" unspecified) are not numbered lanes even with a blockage.
        val edge = """{"LiveEvents":[
            {"EventID":"E1","EventType":2,"Positions":"POINT(121.0 25.0)","Impact":{"BlockWay":"1","BlockedLanes":"-1"},
             "Location":{"FreeExpressHighway":{"Road":"國道一號","Direction":"北向","StartKM":"1K+000"}}},
            {"EventID":"E2","EventType":2,"Positions":"POINT(121.1 25.1)","Impact":{"BlockWay":"1","BlockedLanes":"0,LS"},
             "Location":{"FreeExpressHighway":{"Road":"台1","Direction":"南向","StartKM":"2K+000"}}}]}"""
        assertEquals(
            listOf(IncidentKind.CONSTRUCTION, IncidentKind.CONSTRUCTION),
            IncidentParsers.tdx(edge, "tdx-test", null).map { it.kind },
        )
    }

    @Test fun koreaReadsCategoriesLanesAndExpiry() {
        val r = IncidentParsers.utic(res("utic_sample.xml"), "utic-test", null, now)
        assertEquals(listOf(IncidentKind.ACCIDENT, IncidentKind.CLOSURE, IncidentKind.LANE_CLOSURE), r.map { it.kind })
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

    @Test fun catalogCoversTaiwanAndKoreaWithBboxUrls() {
        val tw = IncidentFeeds.covering(IncidentBox(25.0, 121.4, 25.2, 121.7)).first { it.id == "tdx.transportdata.tw" }
        assertEquals(2, tw.urlsFor(IncidentBox(25.0, 121.4, 25.2, 121.7)).size)
        val kr = IncidentFeeds.covering(IncidentBox(37.4, 126.7, 37.7, 127.2)).first { it.id == "utic.go.kr" }
        val small = kr.urlsFor(IncidentBox(37.4, 126.7, 37.7, 127.2))
        assertEquals(1, small.size)
        assertTrue(small[0].contains("min_x=126.7") && small[0].contains("mapViewIncidentList.do"))
        assertTrue(kr.urlsFor(IncidentBox(33.0, 124.0, 43.0, 132.0)).isEmpty())
    }
}
