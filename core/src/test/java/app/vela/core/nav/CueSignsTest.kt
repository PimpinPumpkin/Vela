package app.vela.core.nav

import app.vela.core.i18n.EnNavStrings
import app.vela.core.i18n.NavStringsRegistry
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.nav.CueSigns.Badge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CueSignsTest {
    private val turn = Maneuver(ManeuverType.KEEP_LEFT, "Keep left", LatLng(38.54, -121.74), 180.0, 10.0)
    private fun signs(cue: String, step: Maneuver = turn) =
        CueSigns.inText(cue, step, EnNavStrings).map { (range, badge) -> cue.substring(range) to badge }

    @Test fun `exit artwork replaces only the named exit in either position`() {
        val tab = Badge("Exit 9")
        val north = Badge("5", ShieldType.INTERSTATE, "N")
        assertEquals(listOf("Exit 9" to tab), signs("Exit 9 toward Davis"))
        assertEquals(listOf("exit 9" to tab), signs("Take exit 9 on the right toward Davis"))
        assertEquals(listOf("exit 9" to tab, "I-5 N" to north), signs("Keep left past exit 9 toward I-5 N"))
    }

    @Test fun `a branch suffix is part of the number and a separate cardinal belongs to the sign`() {
        assertEquals(listOf("I-35W" to Badge("35W", ShieldType.INTERSTATE),
            "I-35 W" to Badge("35", ShieldType.INTERSTATE, "W"),
            "I-35W North" to Badge("35W", ShieldType.INTERSTATE, "N")),
            signs("I-35W, I-35 W, I-35W North"))
        assertEquals(listOf("US 50" to Badge("50", ShieldType.US_ROUTE),
            "CA 113 S" to Badge("113", ShieldType.STATE, "S")), signs("US 50 toward CA 113 S"))
        assertEquals(listOf("U.S. Highway 50 E" to Badge("50", ShieldType.US_ROUTE, "E")),
            signs("Keep right toward U.S. Highway 50 E"))
    }

    @Test fun `unsupported and partial identifiers stay text`() {
        for (cue in listOf("Take the exit toward Davis", "Take exit I-5", "Keep right onto Exit 9 Road",
            "Exit 9th", "Exit 1234", "Exit 9-XYZ", "Take exit 9 or 10", "Exit 9 or exit 10", "Exit A9",
            "ZZ-9", "I-5ABC", "I-5 N/S", "I-5 North or South", "I-5 NE", "US 40 Hist", "Historic US 40",
            "US 50 Business", "on 5th St")) {
            assertTrue(cue, signs(cue).isEmpty())
        }
        assertTrue(signs("Take exit 2", turn.copy(type = ManeuverType.ROUNDABOUT, roundaboutExit = 2)).isEmpty())
        assertTrue(signs("Exit 9 Rd", turn.copy(instruction = "", road = "Exit 9 Road")).isEmpty())
        assertTrue(signs("Keep right onto I-5 Service Rd", turn.copy(road = "I-5 Service Road")).isEmpty())
    }

    @Test fun `a translated off ramp replaces its number without taking the verb`() {
        for (lang in listOf("fr", "he", "zh")) {
            val strings = NavStringsRegistry.forLanguage(lang)
            val cue = strings.phrase("off ramp", null, null, "Davis", "9", null)
            val (range, badge) = CueSigns.inText(cue, turn.copy(instruction = cue), strings).single()
            assertEquals("9", cue.substring(range))
            assertEquals(Badge("9"), badge)
        }
    }

    @Test fun `an entered signed road can fill just the road operand of a localized Continue`() {
        val step = turn.copy(type = ManeuverType.CONTINUE, road = "5", ref = "I-5", refHeading = "N")
        for (language in listOf("en", "fr", "ja", "zh")) {
            val strings = NavStringsRegistry.forLanguage(language)
            for (operand in listOf("5", "I-5")) {
                val cue = CueSigns.cue(strings.continueOn(operand), step, strings)
                assertEquals(strings.continueOn("I-5 N"), cue.text)
                val (range, badge) = cue.signs.single()
                assertEquals("I-5 N", cue.text.substring(range))
                assertEquals(Badge("5", ShieldType.INTERSTATE, "N"), badge)
            }
        }
        assertEquals("Continue onto I 5 N", CueSigns.cue("Continue onto I 5", step, EnNavStrings).text)
        val numberOnly = CueSigns.cue("Continue on 5", step.copy(refHeading = null), EnNavStrings)
        assertEquals("Continue on I-5", numberOnly.text)
        assertEquals(Badge("5", ShieldType.INTERSTATE), numberOnly.signs.single().second)
        assertEquals("I-5 S", CueSigns.cue("5", step.copy(ref = "I-5 S", refHeading = null), EnNavStrings).text)
        assertEquals("Continue on I-35W N", CueSigns.cue("Continue on 35W", step.copy(road = "35W", ref = "I-35W"), EnNavStrings).text)
    }

    @Test fun `missing conflicting and incidental numbers do not add a heading`() {
        val step = turn.copy(type = ManeuverType.CONTINUE, road = "5", ref = "I-5", refHeading = "N")
        for (other in listOf(step.copy(ref = null, refHeading = null), step.copy(ref = "5"), step.copy(ref = null), step.copy(ref = "I-55"),
            step.copy(ref = "I-5 / US 5"), step.copy(ref = "I-5 S"), step.copy(refHeading = "NE"),
            step.copy(road = "I-5 S"), step.copy(road = "5th Street"), step.copy(type = ManeuverType.KEEP_RIGHT))) {
            assertEquals("Continue on 5", CueSigns.cue("Continue on 5", other, EnNavStrings).text)
        }
        for (cue in listOf("Continue toward 5", "Continue past exit 5", "Continue on I-5 S", "Continue on US 5",
            "Continue on 5th St", "Continue on 5 toward Davis", "Continue north", "Continue on 5 for 5 miles")) {
            assertEquals(cue, CueSigns.cue(cue, step, EnNavStrings).text)
        }
        assertEquals("Continue on I-35W", CueSigns.cue("Continue on I-35W", step.copy(road = null, ref = "I-35", refHeading = "W"), EnNavStrings).text)
        assertEquals("Continue on CA 5", CueSigns.cue("Continue on CA 5", step.copy(road = null, ref = "OR 5"), EnNavStrings).text)
    }
}
