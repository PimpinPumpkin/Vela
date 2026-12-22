package app.vela.core.hazard

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

/** The alert sheet's chip colors and the popup rule: only an alert that covers you pops up. */
class HazardTonesTest {

    @Test fun severityTones() {
        assertEquals(HazardTone.DARK_RED, HazardTones.severity(HazardSeverity.EXTREME))
        assertEquals(HazardTone.RED, HazardTones.severity(HazardSeverity.SEVERE))
        assertEquals(HazardTone.ORANGE, HazardTones.severity(HazardSeverity.MODERATE))
        assertEquals(HazardTone.YELLOW, HazardTones.severity(HazardSeverity.MINOR))
        assertEquals(HazardTone.GRAY, HazardTones.severity(HazardSeverity.UNKNOWN))
    }

    @Test fun urgencyAndCertaintyTones() {
        assertEquals(HazardTone.RED, HazardTones.urgency("Immediate"))
        assertEquals(HazardTone.ORANGE, HazardTones.urgency(" expected "))
        assertEquals(HazardTone.BLUE_GRAY, HazardTones.urgency("Future"))
        assertEquals(HazardTone.GRAY, HazardTones.urgency("Past"))
        assertEquals(HazardTone.GRAY, HazardTones.urgency(null))
        assertEquals(HazardTone.RED, HazardTones.certainty("Observed"))
        assertEquals(HazardTone.ORANGE, HazardTones.certainty("LIKELY"))
        assertEquals(HazardTone.YELLOW, HazardTones.certainty("Possible"))
        assertEquals(HazardTone.GRAY, HazardTones.certainty("Unlikely"))
        assertEquals(HazardTone.GRAY, HazardTones.certainty("Unknown"))
    }

    private fun lum(argb: Int): Double {
        fun ch(v: Int): Double {
            val c = v / 255.0
            return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * ch((argb shr 16) and 0xFF) + 0.7152 * ch((argb shr 8) and 0xFF) + 0.0722 * ch(argb and 0xFF)
    }

    @Test fun everyChipIsReadableInBothThemes() {
        for (dark in listOf(false, true)) for (t in HazardTone.values()) {
            val a = lum(HazardTones.fill(t, dark))
            val b = lum(HazardTones.ink(t, dark))
            val ratio = (maxOf(a, b) + 0.05) / (minOf(a, b) + 0.05)
            assertTrue("$t dark=$dark ratio=$ratio", ratio >= 4.5)
        }
    }

    @Test fun fillsAreDistinctPerTheme() {
        for (dark in listOf(false, true)) {
            val fills = HazardTone.values().map { HazardTones.fill(it, dark) }
            assertEquals(fills.size, fills.toSet().size)
        }
    }

    // --- the popup rule ---
    private fun square(lat: Double, lng: Double, half: Double = 0.1) = listOf(
        listOf(
            listOf(
                LatLng(lat - half, lng - half), LatLng(lat - half, lng + half),
                LatLng(lat + half, lng + half), LatLng(lat + half, lng - half), LatLng(lat - half, lng - half),
            ),
        ),
    )

    private fun flood(
        id: String, lat: Double, lng: Double, sev: HazardSeverity = HazardSeverity.SEVERE,
        expires: Long? = null, polys: Boolean = true,
    ) = Hazard(
        id = id, source = HazardSource.NWS, kind = HazardKind.FLOOD, severity = sev, title = "Flood Warning",
        polygons = if (polys) square(lat, lng) else emptyList(), expiresMs = expires,
    )

    private val now = 1_000_000L

    @Test fun anAlertInYumaDoesNotPopUpAtSfo() {
        val yuma = flood("yuma", 32.69, -114.62, HazardSeverity.EXTREME)
        assertTrue(HazardPolicy.coveringPoint(listOf(yuma), 37.62, -122.38, now).isEmpty())
    }

    @Test fun anAlertCoveringYouPopsUpWorstFirst() {
        val sev = flood("sev", 37.62, -122.38)
        val ext = flood("ext", 37.60, -122.40, HazardSeverity.EXTREME)
        val far = flood("far", 32.69, -114.62, HazardSeverity.EXTREME)
        val got = HazardPolicy.coveringPoint(listOf(far, sev, ext), 37.62, -122.38, now).map { it.id }
        assertEquals(listOf("ext", "sev"), got)
    }

    @Test fun expiredAndOutlinelessAlertsNeverPopUp() {
        val old = flood("old", 37.62, -122.38, expires = now - 1)
        val bare = flood("bare", 37.62, -122.38, polys = false)
        assertTrue(HazardPolicy.coveringPoint(listOf(old, bare), 37.62, -122.38, now).isEmpty())
    }

    @Test fun onlyShownProductsPopUp() {
        // Every product at Moderate or worse shows; a Minor advisory or a statement does not pop up.
        val minor = flood("minor", 37.62, -122.38).copy(title = "Small Craft Advisory", severity = HazardSeverity.MINOR)
        val statement = flood("statement", 37.62, -122.38).copy(title = "Special Weather Statement")
        assertTrue(HazardPolicy.coveringPoint(listOf(minor, statement), 37.62, -122.38, now).isEmpty())
    }
}
