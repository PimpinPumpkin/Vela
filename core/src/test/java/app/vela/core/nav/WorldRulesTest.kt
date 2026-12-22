package app.vela.core.nav

import app.vela.core.config.TuneOverride
import app.vela.core.data.RouteGeometry
import app.vela.core.i18n.EnNavStrings
import app.vela.core.i18n.NavStringsRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The country rules of guidance that need no network (SPEC 4.6, Guidance; 9.1): which route numbers
 * get an American shield, which countries sign miles, which way a roundabout goes round, how
 * English says a route number abroad. The live check over the captured world lines is
 * `WorldDrivesTest` (`-DvelaWorld=1`).
 */
class WorldRulesTest {
    @After fun reset() { TuneOverride.reader = null; RegionRules.phone = null }

    // ---- Shields ----

    /** Route numbers as the captured world routes and OpenStreetMap write them. None is an
     *  American route, so each is a plain chip on the turn card and along the line. */
    private val worldRefs = mapOf(
        "GB" to listOf("M25", "M23", "A23", "A1(M)", "M6", "A38(M)", "A45"),
        "IE" to listOf("M50", "M1", "N11", "R131", "N31"),
        "AU" to listOf("M4", "M8", "A1"),
        "NZ" to listOf("SH 20", "SH1", "SH16"),
        "ZA" to listOf("N1", "N3", "N12", "R24", "M1", "M60"),
        "JP" to listOf("E1", "C2"),
        "DE" to listOf("A 100", "A 113", "A 9", "B 96", "B2R"),
        "FR" to listOf("A 6", "A 86", "N 7", "D 301", "N1104"),
        "NL" to listOf("A10", "A4", "S112"),
        "ES" to listOf("M-30", "M-40", "A-2", "AP-7", "R-2"),
        "IT" to listOf("A91", "A1", "SS148"),
        "SE" to listOf("E 4", "E 20", "E4"),
        "PL" to listOf("S8", "DK61", "DW634"),
        "BR" to listOf("BR-116", "BR-610", "SP-150"),
        "MX" to listOf("MEX-57", "57D"),
        "EU" to listOf("E40", "E 40", "E 19"),
    )

    @Test fun `route numbers outside North America get no American shield`() {
        for ((country, refs) in worldRefs) for (ref in refs) {
            assertEquals("$country $ref", ShieldType.GENERIC, parseRouteRef(ref).type)
            assertNull("$country $ref is no US route family", routeKey(ref))
        }
    }

    @Test fun `American and Canadian route numbers keep their shields`() {
        assertEquals(ShieldType.INTERSTATE, parseRouteRef("I 80").type)
        assertEquals(ShieldType.US_ROUTE, parseRouteRef("US 50").type)
        assertEquals(ShieldType.STATE, parseRouteRef("CA 99").type)
        // A provincial route draws the state-route square, the only provincial shape there is.
        assertEquals(ShieldType.STATE, parseRouteRef("ON 401").type)
    }

    @Test fun `the turn card draws world route numbers as plain chips`() {
        val signs = TurnCard.roadSigns("Take the exit toward A 100", explicitRef = "A 100")
        assertEquals(listOf("A 100"), signs.filter { !it.isExit }.map { it.label })
        assertTrue(signs.all { it.isExit || parseRouteRef(it.label).type == ShieldType.GENERIC })
        // Spain's AP-7 and Brazil's BR-116 in the text are chips, not state shields.
        for (t in listOf("Merge onto AP-7", "Merge onto BR-116")) {
            assertTrue(t, TurnCard.roadSigns(t).filter { !it.isExit }.all { parseRouteRef(it.label).type == ShieldType.GENERIC })
        }
    }

    // ---- Units ----

    @Test fun `miles are the default only where roads are signed in miles`() {
        for (c in listOf("US", "GB", "LR", "MM")) assertTrue(c, RegionRules.milesByDefault(c))
        for (c in listOf("IE", "AU", "NZ", "IN", "ZA", "JP", "CA", "FR", "DE", "NL", "ES", "IT", "SE", "PL", "BR", "MX", "KR", "CZ", "IL")) {
            assertFalse(c, RegionRules.milesByDefault(c))
        }
        assertFalse(RegionRules.milesByDefault(null))
    }

    @Test fun `the speed sign is the American rectangle only in the US, the UK in mph gets the ring`() {
        assertTrue(RegionRules.rectangleSpeedSign("US", imperial = true))
        assertTrue(RegionRules.rectangleSpeedSign("PR", imperial = true))
        assertFalse(RegionRules.rectangleSpeedSign("GB", imperial = true))
        assertFalse(RegionRules.rectangleSpeedSign("IE", imperial = false))
        assertFalse(RegionRules.rectangleSpeedSign("CA", imperial = false))
        // A region the phone does not give keeps the old rule: the rectangle with miles.
        assertTrue(RegionRules.rectangleSpeedSign(null, imperial = true))
        // Canada signs a white rectangle of its own, the rest of the world the ring.
        assertEquals(
            listOf(SpeedSign.US, SpeedSign.US, SpeedSign.CANADA, SpeedSign.RING, SpeedSign.RING, SpeedSign.US, SpeedSign.RING),
            listOf("US" to true, "PR" to false, "CA" to false, "GB" to true, "XX" to true, null to true, null to false)
                .map { (region, imperial) -> RegionRules.speedSign(region, imperial) },
        )
        assertFalse(RegionRules.rectangleSpeedSign(null, imperial = false))
        // Switched off, the units decide, as before.
        TuneOverride.reader = { k -> if (k == "speedSignByRegion") 0.0 else null }
        assertTrue(RegionRules.rectangleSpeedSign("GB", imperial = true))
        assertFalse(RegionRules.rectangleSpeedSign("US", imperial = false))
    }

    @Test fun `distances are said in the units of the country's signs`() {
        val en = EnNavStrings
        // A km country: meters, then kilometers; never miles or feet.
        for (m in listOf(60.0, 150.0, 400.0, 800.0, 1200.0, 3200.0, 9000.0)) {
            val t = en.spokenDistance(m, imperial = false)
            assertFalse("$m m: $t", Regex("""\b(mile|miles|feet|foot)\b""").containsMatchIn(t))
        }
        // Miles with no UK phone: feet, then quarter, half and whole miles.
        assertEquals("800 feet", en.spokenDistance(244.0, imperial = true))
        assertEquals("half a mile", en.spokenDistance(800.0, imperial = true))
        // The two-mile exit line (NavEngine.EXIT_EARLY_M) in a km country is said in kilometers.
        assertEquals("2 miles", en.spokenLength(NavEngine.EXIT_EARLY_M, imperial = true))
        assertEquals("3 kilometers", en.spokenLength(NavEngine.EXIT_EARLY_M, imperial = false))
    }

    @Test fun `a UK phone hears yards and junctions`() {
        val en = EnNavStrings
        RegionRules.phone = "GB"
        assertEquals("50 yards", en.spokenDistance(46.0, imperial = true))
        assertEquals("250 yards", en.spokenDistance(229.0, imperial = true))
        assertEquals("400 yards", en.spokenDistance(345.0, imperial = true))
        assertEquals("a quarter of a mile", en.spokenDistance(400.0, imperial = true))
        assertEquals("half a mile", en.spokenDistance(800.0, imperial = true))
        assertEquals("2 miles", en.spokenLength(NavEngine.EXIT_EARLY_M, imperial = true))
        // "Use miles" off: meters, as anywhere.
        assertEquals("150 meters", en.spokenDistance(150.0, imperial = false))
        assertEquals("At junction 9, take the exit, toward Gatwick", en.expandForSpeech("Take exit 9 toward Gatwick"))
        assertEquals("Keep left, then at junction 10A, take the exit", en.expandForSpeech("Keep left, then take exit 10A"))
        assertEquals("At junction 7, use the left 2 lanes to take the exit", en.expandForSpeech("Use the left 2 lanes to take exit 7"))
        assertEquals("In 300 yards, At junction 7, use the left 2 lanes to take the exit, toward M6",
            en.expandForSpeech("In 300 yards, Use the left 2 lanes to take exit 7 toward M6"))
        assertEquals("Keep left. Then at junction 9, you'll take the exit", en.expandForSpeech("Keep left. Then you'll take exit 9"))
        // The switch off, or a US phone: feet and exits.
        TuneOverride.reader = { k -> if (k == "ukEnglish") 0.0 else null }
        assertEquals("750 feet", en.spokenDistance(229.0, imperial = true))
        assertEquals("take the 9 exit, toward Gatwick", en.expandForSpeech("Take exit 9 toward Gatwick").replaceFirstChar { it.lowercase() })
        TuneOverride.reader = null
        RegionRules.phone = "US"
        assertEquals("750 feet", en.spokenDistance(229.0, imperial = true))
        assertEquals("a quarter mile", en.spokenDistance(400.0, imperial = true))
    }

    // ---- Roundabouts ----

    /** OSRM's bearings at real roundabouts on the captured world routes (2026-12-07): the entry
     *  step's before and after, the exit step's before and after. */
    private fun ring(a: Double, b: Double, c: Double, d: Double) =
        RouteGeometry.roundaboutGeoms(listOf(RouteGeometry.RbStep("rotary", a, b), RouteGeometry.RbStep("exit rotary", c, d)))[0]

    @Test fun `roundabouts on left-hand roads go round clockwise`() {
        // Dublin Airport, Auckland (Queenstown Road), Johannesburg (Laurie Road), Trafalgar Square.
        for ((place, b) in listOf(
            "Dublin" to listOf(54.0, 26.0, 132.0, 125.0), "Auckland" to listOf(348.0, 310.0, 36.0, 16.0),
            "Johannesburg" to listOf(317.0, 285.0, 39.0, 0.0), "London" to listOf(275.0, 222.0, 336.0, 312.0),
        )) assertEquals(place, true, ring(b[0], b[1], b[2], b[3])!!.clockwise)
    }

    @Test fun `roundabouts on right-hand roads go round counterclockwise`() {
        // Arlanda (Nordanleden), Lyon Saint-Exupery, Madrid (Paseo del Prado).
        for ((place, b) in listOf(
            "Stockholm" to listOf(97.0, 139.0, 108.0, 153.0), "Lyon" to listOf(199.0, 229.0, 119.0, 150.0),
            "Madrid" to listOf(305.0, 324.0, 324.0, 330.0),
        )) assertEquals(place, false, ring(b[0], b[1], b[2], b[3])!!.clockwise)
    }

    @Test fun `a roundabout's exit is counted the same way on either side of the road`() {
        val en = EnNavStrings
        assertEquals("At the roundabout, take the 2nd exit onto M23", en.phrase("roundabout", "left", "M23", null, null, 2))
        assertEquals("At the roundabout, take the 2nd exit onto M23", en.phrase("roundabout", "right", "M23", null, null, 2))
    }

    // ---- Spoken route numbers ----

    private fun say(t: String) = EnNavStrings.expandForSpeech(t)

    @Test fun `English never says Interstate or eye for a route outside the US`() {
        for ((_, refs) in worldRefs) for (ref in refs) {
            val v = say("Merge onto $ref toward Stockholm").lowercase()
            assertFalse("$ref: $v", Regex("""\beye\b|\binterstate\b""").containsMatchIn(v))
        }
    }

    @Test fun `a world route number is not read as a compass word or a state route`() {
        assertEquals("Merge onto E4", say("Merge onto E 4"))
        assertEquals("Turn right onto N7", say("Turn right onto N 7"))
        assertEquals("In 150 meters, Merge onto N186b", say("In 150 meters, Merge onto N 186b"))
        assertEquals("Take the exit, toward A100: Berlin", say("Take the exit toward A 100: Berlin"))
        assertEquals("Merge onto AP-7", say("Merge onto AP-7"))
        assertEquals("Merge onto BR-116", say("Merge onto BR-116"))
        // A Canadian province's route is a highway, Quebec's a route.
        assertEquals("Continue on Highway four oh one for 11 kilometers", say("Continue on ON 401 for 11 kilometers"))
        assertEquals("Merge onto Highway four oh one East", say("Merge onto ON-401 E"))
        assertEquals("Turn right onto Route one thirty two", say("Turn right onto QC 132"))
        // American ones keep their reading.
        assertEquals("Merge onto eye 80", say("Merge onto I 80"))
        assertEquals("Merge onto State Route 99", say("Merge onto CA-99"))
        assertEquals("Turn left onto North 1st Street", say("Turn left onto N 1st St"))
        assertEquals("Turn left onto West 7 Mile Road", say("Turn left onto W 7 Mile Rd"))
    }

    @Test fun `the world route rules switch off`() {
        TuneOverride.reader = { k -> if (k == "letterRouteJoin" || k == "stateRouteKnownCodes" || k == "provinceHighway") 0.0 else null }
        assertEquals("Merge onto East 4", say("Merge onto E 4"))
        assertEquals("Merge onto State Route 7", say("Merge onto AP-7"))
        assertEquals("Continue on State Route four oh one", say("Continue on ON 401"))
    }

    @Test fun `every language table names a roundabout exit by its count`() {
        for (lang in listOf("en", "fr", "de", "es", "it", "pt", "pt-br", "nl", "sv", "pl", "ja", "he", "zh", "ru")) {
            val t = NavStringsRegistry.forLanguage(lang)
            val second = t.phrase("roundabout", "left", "Main", null, null, 2)
            val third = t.phrase("roundabout", "left", "Main", null, null, 3)
            assertTrue("$lang: $second", second.isNotBlank() && second != third)
        }
    }
}
