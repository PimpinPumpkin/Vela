package app.vela.core.hazard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HazardLinkAndColorTest {

    @Test fun onlyWebLinksWithAHostOpen() {
        val gdacs = "https://www.gdacs.org/report.aspx?eventid=1001341&episodeid=7&eventtype=TC"
        assertEquals(gdacs, HazardPolicy.safeLinkUrl(" $gdacs "))
        assertEquals("http://inciweb.example.org/incident/1", HazardPolicy.safeLinkUrl("http://inciweb.example.org/incident/1"))
        assertEquals("HTTPS://alerts.example.gov/x", HazardPolicy.safeLinkUrl("HTTPS://alerts.example.gov/x"))
        assertNull(HazardPolicy.safeLinkUrl(null))
        assertNull(HazardPolicy.safeLinkUrl("  "))
        assertNull(HazardPolicy.safeLinkUrl("file:///sdcard/secret.txt"))
        assertNull(HazardPolicy.safeLinkUrl("intent://scan/#Intent;scheme=zxing;end"))
        assertNull(HazardPolicy.safeLinkUrl("market://details?id=x"))
        assertNull(HazardPolicy.safeLinkUrl("javascript:alert(1)"))
        assertNull(HazardPolicy.safeLinkUrl("https:///nohost"))
        assertNull(HazardPolicy.safeLinkUrl("www.gdacs.org/report.aspx"))
    }

    @Test fun riskColorFallsBackToTheOtherLanguage() {
        val ring = "[[[-100.0,50.0],[-99.0,50.0],[-99.0,51.0],[-100.0,50.0]]]"
        val json = """{"features":[
            {"id":"x","type":"Feature",
             "geometry":{"type":"Polygon","coordinates":$ring},
             "properties":{"alert_code":"SFW","alert_type":"warning","alert_name_en":"snowfall warning",
               "alert_name_fr":"avertissement de neige","alert_text_en":"Text.","alert_text_fr":"Texte.",
               "risk_colour_en":"yellow","risk_colour_fr":"  ","feature_name_en":"Area","feature_name_fr":"Zone",
               "status_en":"issued","status_fr":null,
               "publication_datetime":"2026-10-24T18:00:00.000Z","validity_datetime":"2026-10-24T18:00:00.000Z",
               "expiration_datetime":"2026-10-25T00:00:00.000Z","event_end_datetime":"2026-10-25T01:00:00.000Z"}}
        ]}"""
        val now = java.time.OffsetDateTime.parse("2026-10-24T20:00:00Z").toInstant().toEpochMilli()
        assertEquals("Yellow", EcccAlertsParser.parseAlerts(json, french = false, nowMs = now).single().magnitudeText)
        // French app, blank French color: the English one still gives the chip.
        assertEquals("Yellow", EcccAlertsParser.parseAlerts(json, french = true, nowMs = now).single().magnitudeText)
    }
}
