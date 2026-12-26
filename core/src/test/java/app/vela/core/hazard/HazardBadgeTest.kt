package app.vela.core.hazard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HazardBadgeTest {
    private fun h(kind: HazardKind, sev: HazardSeverity) = Hazard("x", HazardSource.CAP, kind, sev, "t")

    @Test fun hazardKindsMapToSpecificWeatherGlyphs() {
        assertEquals("flood-severe", HazardBadge.imageKey(h(HazardKind.FLOOD, HazardSeverity.SEVERE)))
        assertEquals("winter-extreme", HazardBadge.imageKey(h(HazardKind.WINTER, HazardSeverity.EXTREME)))
        assertEquals("wind-moderate", HazardBadge.imageKey(h(HazardKind.WIND, HazardSeverity.MODERATE)))
        assertEquals("fire-severe", HazardBadge.imageKey(h(HazardKind.FIRE, HazardSeverity.SEVERE)))
        assertEquals("storm-moderate", HazardBadge.imageKey(h(HazardKind.THUNDERSTORM, HazardSeverity.MODERATE)))
        assertEquals("heat-severe", HazardBadge.imageKey(h(HazardKind.HEAT, HazardSeverity.SEVERE)))
        assertEquals("alert-moderate", HazardBadge.imageKey(h(HazardKind.OTHER, HazardSeverity.MODERATE)))
        assertEquals("flood-moderate", HazardBadge.imageKey(h(HazardKind.FLOOD, HazardSeverity.MINOR)))
    }

    @Test fun everyKeyHasAColorAndTheMapDrawsAllOfThem() {
        assertEquals(21, HazardBadge.KEYS.size)
        assertEquals(HazardBadge.COLOR_SEVERE, HazardBadge.colorOf("flood-severe"))
        assertEquals(HazardBadge.COLOR_EXTREME, HazardBadge.colorOf("winter-extreme"))
        assertEquals(HazardBadge.COLOR_MODERATE, HazardBadge.colorOf("wind-moderate"))
        val all = HazardKind.values().flatMap { k -> HazardSeverity.values().map { s -> HazardBadge.imageKey(h(k, s)) } }
        assertTrue(HazardBadge.KEYS.containsAll(all))
    }
}
