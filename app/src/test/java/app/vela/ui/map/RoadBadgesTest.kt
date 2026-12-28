package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Region and road to badge, with the tags the basemap's own tiles carry and the badge it wears. */
class RoadBadgesTest {
    private fun badge(country: String, network: String?, cls: String, route: String?, ref: String, drive: Boolean = false) =
        RoadBadges.of(country, network, cls, route, ref, drive)?.let { "${it.form} ${it.text}" }

    @Test fun northAmerica() {
        assertEquals("int.b 80", badge("US", "us-interstate", "motorway", "US:I", "80"))
        assertEquals("us.w 101", badge("US", "us-highway", "motorway", "US:US", "101"))
        assertEquals("round.w 113", badge("US", "us-state", "motorway", "US:CA", "113"))
        assertEquals("round.w 9A", badge("US", "us-state", "trunk", "US:NY", "NY 9A"))
        assertEquals("rect.w E6", badge("US", null, "secondary", null, "CR E6"))
        assertNull(badge("US", null, "secondary", null, "CR E6", drive = true))
        assertEquals("leaf.L 1", badge("CA", "ca-transcanada", "trunk", "CA:transcanada", "1"))
        assertEquals("chev.w 201", badge("CA", "ca-provincial", "motorway", "CA:AB:primary", "201"))
        assertEquals("chev.b 440", badge("CA", "ca-provincial-arterial", "motorway", "CA:QC:A", "440"))
        assertEquals("chev.g 344", badge("CA", "ca-provincial", "trunk", "CA:QC:R", "344"))
        assertEquals("chev.b 102", badge("CA", "ca-provincial", "motorway", "CA:NS:H", "102"))
        assertEquals("mx.w 15D", badge("MX", "road", "motorway", null, "MEX 15D"))
    }

    @Test fun europe() {
        assertEquals("b M25", badge("GB", "gb-motorway", "motorway", "omt-gb-motorway", "M25"))
        assertEquals("G A40", badge("GB", "gb-trunk", "trunk", "omt-gb-trunk", "A40"))
        assertEquals("b M50", badge("IE", "ie-motorway", "motorway", "omt-ie-motorway", "M50"))
        assertEquals("r N104", badge("FR", "road", "trunk", "FR:N-road", "N 104"))
        assertEquals("y D170", badge("FR", "road", "trunk", "FR:95:D-road", "D 170"))
        assertEquals("hexw.b 92", badge("DE", "road", "motorway", "BAB", "A 92"))
        assertEquals("y 96", badge("DE", "road", "trunk", "DE:national", "B 96"))
        assertEquals("oct.g A91", badge("IT", "road", "motorway", "IT:A-road", "A91"))
        assertEquals("hex.r 1", badge("CH", "road", "motorway", "CH:motorway", "A1"))
        assertEquals("r 6", badge("CZ", "road", "motorway", "CZ:national", "D6"))
        assertEquals("b 608", badge("CZ", null, "secondary", null, "II/608"))
        assertEquals("b A6", badge("PT", "road", "motorway", "PT:national", "A 6"))
        assertEquals("b 91", badge("GR", "road", "trunk", "GR:national", "ΕΟ91"))
        assertEquals("b M03", badge("UA", "road", "trunk", "e-road", "М-03"))
        assertEquals("g M-11", badge("RU", "road", "motorway", "ru:national", "М-11"))
        assertEquals("rect.g E6", badge("XX", "road", "trunk", "e-road", "E 6"))
    }

    @Test fun theRestOfTheWorld() {
        assertEquals("tri.b 58", badge("JP", "road", "trunk", "JP:national", "58"))
        assertEquals("half.g C1", badge("JP", "road", "motorway", null, "C1"))
        assertEquals("flower.f 3", badge("TW", "road", "motorway", "TW:freeway", "3"))
        assertEquals("tri.r 61", badge("TW", "road", "trunk", "TW:expressway", "61"))
        assertEquals("crown.q 400", badge("KR", "road", "motorway", "KR:expressway", "400"))
        assertEquals("cn.g G2", badge("CN", "road", "motorway", "AsianHighway", "G2"))
        assertEquals("cns.g S32", badge("CN", "road", "motorway", "CN:SH:expressway", "S32"))
        assertEquals("r G318", badge("CN", "road", "trunk", "CN:national", "G318"))
        assertEquals("chev.y 148NA", badge("IN", "road", "trunk", "IN:NH", "NH148NA"))
        assertEquals("chev.w 116", badge("BR", "road", "motorway", "BR", "BR-116"))
        assertEquals("w SP-070", badge("BR", "road", "motorway", "BR:SP", "SP-070"))
        assertEquals("esc.r 1", badge("NZ", "road", "motorway", "NZ:SH", "SH 1"))
        assertEquals("G M1", badge("AU", "road", "motorway", "AU:NSW", "M1"))
        assertEquals("esc.b 8", badge("AU", "road", "motorway", "AU:WA:S", "8"))
        assertEquals("pent.n 2", badge("ZA", "road", "motorway", "za:national", "N2"))
        assertEquals("il.b 6", badge("IL", "road", "motorway", null, "6"))
        assertEquals("th.w 3454", badge("TH", null, "secondary", null, "3454"))
    }

    @Test fun aRouteTagBeatsTheBorderAndTheFirstOfSeveralNumbersCounts() {
        assertEquals("r A35", badge("DE", "road", "motorway", "FR:A-road", "A 35"))
        assertEquals("round.w 4", badge("US", "us-state", "trunk", "US:NJ", "4;5"))
        assertNull(badge("US", null, "primary", null, ""))
    }

    @Test fun everyRowCanBeDrawn() {
        for ((country, rows) in RoadBadges.allRules()) for ((key, form) in rows) {
            assertTrue("$country $key=$form", RoadBadges.known(form))
            assertTrue("$country $key", key.isNotEmpty())
        }
        assertTrue(RoadBadges.allRules().size > 120)
    }

    @Test fun colorsByDayByNightAndInADriveByNight() {
        assertEquals(listOf("7D92B4", "1A2536", "749FDA", "1A2536"), RoadBadges.colors("int.b", RoadBadges.Look.NIGHT))
        assertEquals(listOf("98ACCF", "FFFFFF", "3878C7", "FFFFFF"), RoadBadges.colors("int.b", RoadBadges.Look.DAY))
        assertEquals(listOf("444443", "EDEDED", "DFE4EC", "444443"), RoadBadges.colors("round.w", RoadBadges.Look.DRIVE_NIGHT))
        assertEquals(16f, RoadBadges.fillWidth("int.b", 11.3f), .01f) // "5" and "80" share a width
        assertTrue(RoadBadges.fillWidth("int.b", 17f) > 19f)
    }

    /** The overview of a 20 minute drive stands at zoom 9.7. */
    @Test fun theOverviewHasItsBadges() {
        assertEquals(8, RoadBadges.minZoom("us-interstate", "motorway", "80"))
        assertEquals(9, RoadBadges.minZoom("us-state", "secondary", "84"))
        assertEquals(14, RoadBadges.minZoom(null, "secondary", "CR E6"))
        val name = RoadShields.image(drive = false, interstate = true, country = "\"US\"")
        assertTrue(name.startsWith("""["step", ["zoom"], ["concat", "vela-badge|b|", "US", "|8|""""))
        assertTrue("9, [\"concat\"" in name)
        assertFalse("vela-badge|n|" in name)
        assertTrue("vela-badge|n|" in RoadShields.image(drive = true, interstate = true, country = "\"US\""))
    }

    @Test fun oneCountryIsAWordAndABorderIsBoxes() {
        val box = doubleArrayOf(40.0, 0.0, 54.0, 14.0)
        assertEquals("\"DE\"", BadgeCountry.expression(box) { _, _ -> "DE" })
        assertNull(BadgeCountry.expression(box) { _, _ -> "XX" })
        assertEquals("\"DE\"", BadgeCountry.expression(box) { lat, _ -> if (lat < 42) "XX" else "DE" }) // the sea has no say
        val two = BadgeCountry.expression(box) { _, lng -> if (lng < 5) "FR" else "DE" }!!
        assertTrue(two.startsWith("""["case", ["any", ["within", """) && two.endsWith(""""FR", "DE"]"""))
        assertEquals(1, Regex("within").findAll(two).count()) // the rows of one run are one box
        assertTrue("[5.0, 40.0]" in two)
    }
}
