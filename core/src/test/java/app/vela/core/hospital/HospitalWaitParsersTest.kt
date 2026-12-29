package app.vela.core.hospital

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HospitalWaitParsersTest {

    @Test fun `parseErDurationMinutes handles hours, minutes, and bare numbers`() {
        assertEquals(303, parseErDurationMinutes("5 hr 3 min"))
        assertEquals(45, parseErDurationMinutes("45 min"))
        assertEquals(120, parseErDurationMinutes("2 hours"))
        assertEquals(90, parseErDurationMinutes("90"))
        assertNull(parseErDurationMinutes(""))
        assertNull(parseErDurationMinutes("Unavailable"))
    }

    @Test fun `formatErWaitMinutes formats minutes and hours cleanly`() {
        assertEquals("45 min", formatErWaitMinutes(45))
        assertEquals("2 hr", formatErWaitMinutes(120))
        assertEquals("5 hr 3 min", formatErWaitMinutes(303))
    }

    @Test fun `isHospitalPlace detects hospitals and urgent care without false positives`() {
        assertTrue(isHospitalPlace("University of Alberta Hospital", "General hospital"))
        assertTrue(isHospitalPlace("Royal Infirmary", "Emergency room"))
        assertTrue(isHospitalPlace("Downtown Clinic", "Urgent care center"))
        assertFalse(isHospitalPlace("Corner Coffee", "Cafe"))
        assertFalse(isHospitalPlace("City Park", "Park"))
    }

    @Test fun `parseAhsJson parses live Alberta Health Services entries with coordinates`() {
        val sample = """
            {
              "Edmonton": {
                "Emergency": [
                  {
                    "Name": "University of Alberta Hospital",
                    "Category": "Emergency",
                    "WaitTime": "4 hr 12 min",
                    "URL": "https://www.albertahealthservices.ca/findhealth/facility.aspx?id=1000001",
                    "Note": "Open 24 hours<br />Adults &amp; trauma",
                    "TimesUnavailable": "False",
                    "GoogleMapsLinkDirection": "https://www.google.com/maps/search/?api=1&query=53.5206,-113.5214"
                  },
                  {
                    "Name": "Offline Clinic",
                    "Category": "Urgent Care",
                    "WaitTime": "1 hr",
                    "TimesUnavailable": "True"
                  }
                ]
              }
            }
        """.trimIndent()
        val entries = HospitalWaitParsers.parseAhsJson(sample, fetchedAtMs = 1_000L)
        assertEquals(1, entries.size)
        val e = entries.first()
        assertEquals("University of Alberta Hospital", e.name)
        assertEquals(252, e.wait.waitMinutes)
        assertFalse(e.wait.isEstimate)
        assertEquals("Open 24 hours Adults & trauma", e.wait.note)
        assertEquals(53.5206, e.location!!.lat, 0.0001)
        assertEquals(-113.5214, e.location!!.lng, 0.0001)
        assertEquals(ErWaitSeverity.RED, e.wait.severity)
    }

    @Test fun `parseErstatJson distinguishes live, predicted, and closed facilities`() {
        val sample = """
            [
              {
                "name": "Ottawa Civic Hospital",
                "lat": 45.3923,
                "lng": -75.7219,
                "er_wait_minutes": 115,
                "er_patients_waiting": 18,
                "wait": { "state": "live", "wait_minutes": 115, "source_name": "The Ottawa Hospital" }
              },
              {
                "name": "Regional General Hospital",
                "lat": 49.0419,
                "lng": -122.2951,
                "er_wait_minutes": null,
                "predicted_wait_minutes": 180,
                "wait": { "state": "predicted", "wait_minutes": 180, "wait_lower": 120, "wait_upper": 240 }
              },
              {
                "name": "Rural Health Centre",
                "lat": 51.6377,
                "lng": -121.2931,
                "official_status": "closed",
                "advisory_message": "Closed overnight",
                "wait": { "state": "closed" }
              }
            ]
        """.trimIndent()
        val entries = HospitalWaitParsers.parseErstatJson(sample, fetchedAtMs = 2_000L)
        assertEquals(3, entries.size)

        val live = entries[0].wait
        assertEquals(115, live.waitMinutes)
        assertEquals(18, live.patientsWaiting)
        assertFalse(live.isEstimate)
        assertEquals(ErWaitSeverity.AMBER, live.severity)

        val pred = entries[1].wait
        assertEquals(180, pred.waitMinutes)
        assertTrue(pred.isEstimate)

        val closed = entries[2].wait
        assertTrue(closed.isClosed)
        assertNull(closed.waitMinutes)
        assertEquals("Closed overnight", closed.note)
    }

    @Test fun `parseAeWaitTimesUkHtml extracts UK emergency department waits`() {
        val sample = """
            self.__next_f.push([1,"{\"name\":\"Addenbrooke's Hospital\",\"slug\":\"addenbrookes-hospital\",\"type\":\"AE\",\"lat\":52.175,\"lng\":0.14,\"trust_name\":\"Cambridge University Hospitals NHS Foundation Trust\",\"wait_minutes\":42,\"patients_waiting\":14,\"freshness\":\"live\"}"])
        """.trimIndent()
        val entries = HospitalWaitParsers.parseAeWaitTimesUkHtml(sample, fetchedAtMs = 3_000L)
        assertEquals(1, entries.size)
        val e = entries.first()
        assertEquals("Addenbrooke's Hospital", e.name)
        assertEquals(42, e.wait.waitMinutes)
        assertEquals(14, e.wait.patientsWaiting)
        assertFalse(e.wait.isEstimate)
        assertEquals(ErWaitSeverity.GREEN, e.wait.severity)
    }

    @Test fun `matchHospitalEntry matches by proximity and name and rejects distant unrelated places`() {
        val wait = HospitalWait(
            hospitalName = "University of Alberta Hospital",
            waitMinutes = 95,
            sourceName = "Alberta Health Services",
            sourceUrl = "https://www.albertahealthservices.ca/",
            fetchedAtMs = 1_000L,
        )
        val entries = listOf(
            HospitalFeedEntry("University of Alberta Hospital", LatLng(53.5206, -113.5214), wait),
        )
        val hit = matchHospitalEntry("University of Alberta Hospital ER", LatLng(53.5210, -113.5210), entries)
        assertNotNull(hit)
        assertEquals(95, hit!!.waitMinutes)

        val miss = matchHospitalEntry("Unrelated Hospital", LatLng(53.6000, -113.6000), entries)
        assertNull(miss)
    }

    @Test fun `region routing resolves Canadian provinces and UK`() {
        assertEquals("AB", HospitalWaitRepository.caProvinceFor(LatLng(53.5206, -113.5214)))
        assertEquals("ON", HospitalWaitRepository.caProvinceFor(LatLng(45.3923, -75.7219)))
        assertEquals("BC", HospitalWaitRepository.caProvinceFor(LatLng(49.2610, -123.1230)))
        assertNull(HospitalWaitRepository.caProvinceFor(LatLng(38.5449, -121.7405)))
        assertTrue(HospitalWaitRepository.isInUk(LatLng(52.175, 0.14)))
        assertFalse(HospitalWaitRepository.isInUk(LatLng(38.5449, -121.7405)))
    }
}
