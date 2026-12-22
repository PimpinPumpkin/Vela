package app.vela.core.hazard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.OffsetDateTime

/** Mexico (SMN), Chile (DMC) and Colombia (IDEAM) national CAP lists, read from trimmed copies of the real feeds. */
class LatinAmericaCapFeedsTest {
    private fun res(name: String) = javaClass.getResource("/hazard/$name")!!.readText()
    private fun ms(iso: String) = OffsetDateTime.parse(iso).toInstant().toEpochMilli()
    private fun ids(lat: Double, lng: Double) = WorldAlertFeeds.covering(listOf(HazardPolicy.Box(lat, lng, lat, lng))).map { it.id }

    @Test fun mexicoIndexListsTheCapFilesWithTheirTimes() {
        val items = WorldAlertParser.parseFeedItems(res("mx_smn_index_sample.xml"))
        assertEquals(3, items.size)
        assertTrue(items.all { it.link.startsWith("https://") && it.link.endsWith("_cap.xml") && it.pubMs != null })
        assertEquals(ms("2026-11-24T11:00:00-06:00"), items[0].pubMs)
    }

    @Test fun mexicoSpanishFileGetsAnEnglishTitleAndKeepsTheOriginal() {
        val h = WorldAlertParser.parseCap(res("mx_smn_cap_sample.xml"), "SMN", "mx-smn", ms("2026-11-24T12:00:00-06:00")).single()
        assertEquals("mx-smn:avisossmn-LLuvias-490", h.id)
        assertEquals(HazardSeverity.MODERATE, h.severity)
        assertEquals("Moderate Heavy Rain Warning", h.title)
        assertEquals("Spanish", h.originalLanguage)
        assertTrue(h.originalText!!.contains("Frente núm. 8 y canal de baja presión"))
        assertEquals(1, h.polygons.size)
        assertNotNull(h.point)
        assertTrue(WorldAlertRules.isShown(h))
        // The same file after its expiry is gone.
        assertTrue(WorldAlertParser.parseCap(res("mx_smn_cap_sample.xml"), "SMN", "mx-smn", ms("2026-11-25T07:00:00-06:00")).isEmpty())
    }

    @Test fun aFileWithoutAnOutlineIsNeverDrawnOrInvented() {
        val bare = res("mx_smn_cap_sample.xml").replace(Regex("<polygon>.*?</polygon>"), "")
        assertTrue(WorldAlertParser.parseCap(bare, "SMN", "mx-smn", ms("2026-11-24T12:00:00-06:00")).isEmpty())
    }

    @Test fun chileRssListsTheCapFiles() {
        val items = WorldAlertParser.parseFeedItems(res("cl_meteo_index_sample.xml"))
        assertEquals(3, items.size)
        assertTrue(items.all { it.link.startsWith("https://archivos.meteochile.gob.cl/") && it.pubMs != null })
        assertTrue(items.all { WorldAlertRules.isWarningText(it.title) })
    }

    @Test fun chileFileKeepsEveryAreaOutlineAndEnglishTitle() {
        val h = WorldAlertParser.parseCap(res("cl_meteo_cap_sample.xml"), "DMC", "cl-meteo", ms("2026-12-01T15:30:00-03:00")).single()
        assertEquals(HazardSeverity.MODERATE, h.severity)
        assertEquals("Spanish", h.originalLanguage)
        assertEquals("Extreme Temperature Warning", h.title) // the event already names the severity: the level word is not repeated
        assertTrue(h.polygons.size >= 4) // 4 polygons over 3 areas
        assertTrue(h.areaDesc!!.contains("Araucanía"))
        assertTrue(WorldAlertRules.isShown(h))
        val minor = res("cl_meteo_cap_sample.xml").replace("<severity>Moderate</severity>", "<severity>Minor</severity>")
        assertFalse(WorldAlertRules.isShown(WorldAlertParser.parseCap(minor, "DMC", "cl-meteo", ms("2026-12-01T15:30:00-03:00")).single()))
    }

    @Test fun colombiaAtomUsesRelatedCapLinks() {
        val items = WorldAlertParser.parseFeedItems(res("co_ideam_index_sample.xml"))
        assertEquals(2, items.size)
        assertTrue(items.all { it.link.startsWith("https://alertascap.ideam.gov.co/ospa/xml/cap/") && it.link.endsWith(".xml") })
    }

    @Test fun colombiaEnglishInfoIsUsedAsIs() {
        val h = WorldAlertParser.parseCap(res("co_ideam_cap_sample.xml"), "IDEAM", "co-ideam", ms("2026-12-01T13:00:00-05:00")).single()
        assertEquals(HazardSeverity.SEVERE, h.severity)
        assertEquals("Wind and waves warning", h.title)
        assertNull(h.originalText)
        assertEquals("Caribbean central", h.areaDesc)
        assertEquals(1, h.polygons.size)
        assertTrue(WorldAlertRules.isShown(h))
    }

    @Test fun eachFeedIsAskedOnlyInItsOwnCountry() {
        assertTrue("mx-smn" in ids(19.43, -99.13)) // Mexico City
        assertTrue("cl-meteo" in ids(-33.45, -70.66)) // Santiago
        assertTrue("co-ideam" in ids(4.71, -74.07)) // Bogota
        assertFalse(ids(38.55, -121.74).any { it in setOf("mx-smn", "cl-meteo", "co-ideam") }) // Davis
        assertFalse("mx-smn" in ids(-33.45, -70.66))
        assertFalse("cl-meteo" in ids(4.71, -74.07))
        assertFalse("co-ideam" in ids(19.43, -99.13))
    }
}
