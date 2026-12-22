package app.vela.core.hazard

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BomAustraliaTest {
    private val now = 1_795_000_000_000L // 2026-11-29 late evening UTC

    private val list = """{"data":[
      {"id":"IDW30100","type":"fire_weather_warning","title":"Fire Weather Warning","short_title":"Fire Weather Warning","state":"WA","states":["WA"],"issue_time":"2026-11-29T05:41:39Z","expiry_time":"2099-01-01T00:00:00Z","phase":"new"},
      {"id":"IDN21033","type":"severe_thunderstorm_warning","short_title":"Severe Thunderstorm Warning","state":"NSW","states":["NSW"],"issue_time":"2026-11-29T10:42:46Z","expiry_time":"2099-01-01T00:00:00Z","phase":"cancelled"},
      {"id":"IDV36641","type":"flood_warning","short_title":"Flood Warning","state":"VIC","states":["VIC"],"issue_time":"2026-11-29T01:09:05Z","expiry_time":"2020-01-01T00:00:00Z","phase":"new"}
    ],"metadata":{}}"""

    private val cap = """<?xml version="1.0" encoding="UTF-8"?>
<alert xmlns="urn:oasis:names:tc:emergency:cap:1.2">
  <identifier>AusBoM-IDW30100-2026-11-29T05:41:39+00:00</identifier>
  <sent>2026-11-29T05:41:39+00:00</sent><status>Actual</status><msgType>Alert</msgType><scope>Public</scope>
  <info>
    <language>en-AU</language><category>Met</category><event>Fire Weather</event>
    <urgency>Unknown</urgency><severity>Severe</severity><certainty>Unknown</certainty>
    <effective>2026-11-29T16:00:00+00:00</effective><expires>2099-01-01T00:00:00+00:00</expires>
    <senderName>Australian Government Bureau of Meteorology</senderName>
    <headline>Extreme Fire Weather Warning for two fire districts for 30 November</headline>
    <instruction>Action your Bushfire Survival Plan now.</instruction>
    <web>http://www.bom.gov.au/australia/warnings</web>
    <area><areaDesc>Western Australia: two districts</areaDesc>
      <geocode><valueName>AMOC-AreaCode</valueName><value>WA_FW056</value></geocode>
      <geocode><valueName>AMOC-AreaCode</valueName><value>WA_FW999</value></geocode>
    </area>
  </info>
  <info>
    <language>en-AU</language><category>Met</category><event>Fire Weather</event><severity>Minor</severity>
    <expires>2099-01-01T00:00:00+00:00</expires><headline>Fire Weather Warning for nowhere known</headline>
    <area><areaDesc>x</areaDesc><geocode><valueName>AMOC-AreaCode</valueName><value>WA_FW777</value></geocode></area>
  </info>
</alert>"""

    @Test fun listKeepsLiveWarningsOnly() {
        val items = BomAustralia.parseList(list, now)
        assertEquals(listOf("IDW30100"), items.map { it.id })
        assertEquals(listOf("WA"), items[0].states)
        assertEquals("Fire Weather Warning", items[0].shortTitle)
    }

    @Test fun badListTextGivesNothing() {
        assertTrue(BomAustralia.parseList("<html>proxy error</html>", now).isEmpty())
        assertTrue(BomAustralia.parseList("""{"data":[{"id":"x",""", now).isEmpty())
    }

    @Test fun areaCodesAreReadFromTheFile() {
        assertEquals(setOf("WA_FW056", "WA_FW999", "WA_FW777"), BomAustralia.areaCodes(cap))
    }

    @Test fun capJoinsAreaCodesToShapes() {
        val square = listOf(listOf(listOf(LatLng(-30.0, 116.0), LatLng(-30.0, 117.0), LatLng(-31.0, 117.0), LatLng(-30.0, 116.0))))
        val hz = BomAustralia.parse(cap, null, mapOf("WA_FW056" to square), now)
        // The second info has no known shape: no hazard for it; the first has one polygon (WA_FW999 has no shape).
        assertEquals(1, hz.size)
        val h = hz[0]
        assertEquals("Extreme Fire Weather Warning", h.title)
        assertEquals(HazardSeverity.SEVERE, h.severity)
        assertEquals(HazardKind.FIRE, h.kind)
        assertEquals(1, h.polygons.size)
        assertTrue(h.id.startsWith("au-bom:"))
        assertTrue(WorldAlertRules.isShown(h))
        assertEquals("Australian Government Bureau of Meteorology", h.issuer)
    }

    @Test fun cancelGivesNothing() {
        val c = cap.replace("<msgType>Alert</msgType>", "<msgType>Cancel</msgType>")
        assertTrue(BomAustralia.parse(c, null, emptyMap(), now).isEmpty())
    }

    @Test fun bundledShapesCoverTheAreaClasses() {
        val got = BomAustralia.outlines(setOf("NSW_PW001", "WA_FW056", "VIC_RC093", "TAS_MW005", "QLD_FL057", "NOPE_XX1"))
        assertEquals(setOf("NSW_PW001", "WA_FW056", "VIC_RC093", "TAS_MW005", "QLD_FL057"), got.keys)
        for ((code, polys) in got) {
            assertTrue(code, polys.isNotEmpty() && polys.all { p -> p.all { ring -> ring.size >= 4 } })
            // Every vertex is inside Australia's box (lat/lng not swapped).
            assertTrue(code, polys.flatten().flatten().all { it.lat in -45.0..-9.0 && it.lng in 112.0..154.0 })
        }
        assertFalse(got.containsKey("NOPE_XX1"))
    }

    @Test fun adapterCoversAustraliaOnly() {
        val sydney = HazardPolicy.Box(-33.9, 151.2, -33.9, 151.2)
        val perth = HazardPolicy.Box(-31.95, 115.86, -31.95, 115.86)
        val davis = HazardPolicy.Box(38.54, -121.74, 38.54, -121.74)
        assertTrue(WorldAlertFeeds.covering(listOf(sydney)).any { it.id == "au-bom" })
        assertTrue(WorldAlertFeeds.covering(listOf(perth)).any { it.id == "au-bom" })
        assertFalse(WorldAlertFeeds.covering(listOf(davis)).any { it.id == "au-bom" })
    }
}
