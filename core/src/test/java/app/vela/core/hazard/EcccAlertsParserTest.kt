package app.vela.core.hazard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.OffsetDateTime

class EcccAlertsParserTest {

    /** A reply of the MSC GeoMet weather-alerts collection, cut to five alerts. */
    private val sample = javaClass.getResource("/hazard/eccc_alerts_sample.json")!!.readText()

    private fun ms(iso: String) = OffsetDateTime.parse(iso).toInstant().toEpochMilli()

    private val nowMs = ms("2026-10-24T20:40:00Z")

    @Test fun keepsWarningsAndDropsAdvisoriesAndStatements() {
        val out = EcccAlertsParser.parseAlerts(sample, french = false, nowMs = nowMs)
        assertEquals(3, out.size)
        assertEquals(
            listOf("Snowfall Warning", "Winter Storm Warning", "Wind Warning"),
            out.map { it.title },
        )
        assertTrue(out.all { it.source == HazardSource.ECCC })
        assertTrue(out.all { it.polygons.isNotEmpty() && it.point != null })
    }

    @Test fun severityFollowsTheWarningColor() {
        val out = EcccAlertsParser.parseAlerts(sample, french = false, nowMs = nowMs)
        assertEquals(HazardSeverity.MODERATE, out[0].severity) // yellow snowfall warning
        assertEquals(HazardSeverity.SEVERE, out[1].severity)   // orange winter storm warning
        assertEquals(HazardSeverity.MODERATE, out[2].severity) // yellow wind warning
        assertEquals(HazardKind.WINTER, out[0].kind)
        assertEquals(HazardKind.WINTER, out[1].kind)
        assertEquals(HazardKind.WIND, out[2].kind)
    }

    @Test fun englishFieldsAreFilledFromTheFeature() {
        val h = EcccAlertsParser.parseAlerts(sample, french = false, nowMs = nowMs).first()
        assertEquals("Snowfall, with total amounts of 20 to 30 cm continues.", h.headline)
        assertTrue(h.description.startsWith("An additional"))
        assertEquals("Inverness County - Mabou and north", h.areaDesc)
        assertEquals("Yellow", h.magnitudeText)
        assertEquals(ms("2026-10-24T16:50:52.717Z"), h.issuedMs)
        assertEquals(ms("2026-10-24T16:49:00.000Z"), h.startsMs)
        // The card's "Until" is the event end, not the earlier bulletin expiry.
        assertEquals(ms("2026-10-25T04:00:00.000Z"), h.expiresMs)
        assertTrue(h.url!!.startsWith("https://weather.gc.ca/en/location/index.html?coords="))
        assertNull(h.instruction)
    }

    @Test fun frenchTextWhenAskedFor() {
        val h = EcccAlertsParser.parseAlerts(sample, french = true, nowMs = nowMs).first()
        assertEquals("Avertissement de neige", h.title)
        assertEquals("Jaune", h.magnitudeText)
        assertTrue(h.areaDesc!!.contains("Mabou"))
        assertTrue(h.url!!.startsWith("https://meteo.gc.ca/fr/location/index.html?coords="))
        assertTrue(h.headline!!.startsWith("De la neige"))
    }

    @Test fun expiredAlertsNeverShow() {
        // After the first warning's event end (04:00Z) only the other two are left.
        val at0500 = EcccAlertsParser.parseAlerts(sample, false, ms("2026-10-25T05:00:00Z"))
        assertEquals(listOf("Winter Storm Warning", "Wind Warning"), at0500.map { it.title })
        // The winter storm bulletin lapsed at 08:45Z although its event end is 12:01Z.
        val at0900 = EcccAlertsParser.parseAlerts(sample, false, ms("2026-10-25T09:00:00Z"))
        assertEquals(listOf("Wind Warning"), at0900.map { it.title })
        assertTrue(EcccAlertsParser.parseAlerts(sample, false, ms("2026-10-27T00:00:00Z")).isEmpty())
    }

    @Test fun watchesAreSevereAndEndedOrPolygonlessAlertsAreSkipped() {
        val ring = "[[[-100.0,50.0],[-99.0,50.0],[-99.0,51.0],[-100.0,50.0]]]"
        fun feat(id: String, type: String, code: String, nameEn: String, colorEn: String?, status: String, geom: String) = """
            {"id":"$id","type":"Feature",
             "geometry":$geom,
             "properties":{"alert_code":"$code","alert_type":"$type","alert_name_en":"$nameEn","alert_name_fr":null,
               "alert_text_en":"Text.","alert_text_fr":null,"risk_colour_en":${colorEn?.let { "\"$it\"" }},
               "risk_colour_fr":null,"feature_name_en":"Area","feature_name_fr":"Zone","status_en":"$status","status_fr":null,
               "publication_datetime":"2026-10-24T18:00:00.000Z","validity_datetime":"2026-10-24T18:00:00.000Z",
               "expiration_datetime":"2026-10-25T00:00:00.000Z","event_end_datetime":"2026-10-25T01:00:00.000Z"}}
        """.trimIndent()
        val poly = """{"type":"Polygon","coordinates":$ring}"""
        val json = """{"features":[
            ${feat("w", "watch", "TOW", "tornado watch", null, "issued", poly)},
            ${feat("r", "warning", "TOR", "tornado warning", "red", "issued", poly)},
            ${feat("n", "warning", "ECW", "extreme cold warning", null, "continued", poly)},
            ${feat("e", "warning", "SFW", "snowfall warning", "yellow", "ended", poly)},
            ${feat("g", "warning", "WDW", "wind warning", "yellow", "issued", "null")},
            ${feat("a", "advisory", "FGA", "fog advisory", "yellow", "issued", poly)}
        ]}"""
        val out = EcccAlertsParser.parseAlerts(json, false, nowMs)
        assertEquals(listOf("w", "r", "n"), out.map { it.id })
        assertEquals(HazardSeverity.SEVERE, out[0].severity)
        assertEquals(HazardKind.TORNADO, out[0].kind)
        assertEquals(HazardSeverity.EXTREME, out[1].severity)
        assertEquals(HazardSeverity.SEVERE, out[2].severity)  // no color: a warning is still severe
        assertEquals(HazardKind.WINTER, out[2].kind)
        // No French text in the feature: the English one stands.
        assertEquals("Tornado Watch", EcccAlertsParser.parseAlerts(json, true, nowMs)[0].title)
        assertNotNull(out[0].issuedMs)
    }

    @Test fun severityAndKindTables() {
        assertEquals(HazardSeverity.EXTREME, EcccAlertsParser.severityFor("warning", "Red"))
        assertEquals(HazardSeverity.EXTREME, EcccAlertsParser.severityFor("warning", "rouge"))
        assertEquals(HazardSeverity.SEVERE, EcccAlertsParser.severityFor("warning", "orange"))
        assertEquals(HazardSeverity.MODERATE, EcccAlertsParser.severityFor("warning", "jaune"))
        assertEquals(HazardSeverity.SEVERE, EcccAlertsParser.severityFor("watch", "yellow"))
        assertEquals(HazardKind.FLOOD, EcccAlertsParser.kindFor("rainfall warning"))
        assertEquals(HazardKind.WINTER, EcccAlertsParser.kindFor("freezing rain warning"))
        assertEquals(HazardKind.WINTER, EcccAlertsParser.kindFor("extreme cold warning"))
        assertEquals(HazardKind.THUNDERSTORM, EcccAlertsParser.kindFor("severe thunderstorm watch"))
        assertEquals(HazardKind.MARINE, EcccAlertsParser.kindFor("storm surge warning"))
    }
}
