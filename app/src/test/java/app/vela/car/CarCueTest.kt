package app.vela.car

import app.vela.core.i18n.EnNavStrings
import app.vela.core.i18n.JaNavStrings
import app.vela.core.i18n.NavStrings
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The car cue's texts, longest first, for a narrow turn card (issue #1090). */
class CarCueTest {
    private fun step(
        type: ManeuverType,
        text: String,
        road: String? = null,
        ref: String? = null,
        banned: Boolean = false,
    ) = Maneuver(type, text, LatLng(38.5449, -121.7405), 300.0, 30.0, road = road, ref = ref, mayBeBanned = banned)

    private fun cue(m: Maneuver, note: String = "", strings: NavStrings = EnNavStrings) =
        ManeuverMapper.cueTexts(m, note, strings)

    private fun texts(m: Maneuver, note: String = "", strings: NavStrings = EnNavStrings) = cue(m, note, strings).texts

    /** The texts a narrow map sends, the first one shown. */
    private fun narrow(m: Maneuver, note: String = "", strings: NavStrings = EnNavStrings) = cue(m, note, strings).forMap(true)

    @Test fun `a turn onto a street ends with the street`() {
        assertEquals(
            listOf("Turn right onto Elm St", "Elm St"),
            texts(step(ManeuverType.TURN_RIGHT, "Turn right onto Elm Street", road = "Elm Street")),
        )
    }

    @Test fun `a continue onto a street ends with the street`() {
        assertEquals(
            listOf("Continue onto W Covell Blvd", "W Covell Blvd"),
            texts(step(ManeuverType.CONTINUE, "Continue onto West Covell Boulevard", road = "West Covell Boulevard")),
        )
    }

    @Test fun `an exit keeps its number while it fits, then the sign`() {
        assertEquals(
            listOf("Exit 72B toward CA 113 N, Woodland", "Exit 72B toward CA 113 N", "CA 113 N / Woodland", "CA 113 N"),
            texts(step(ManeuverType.RAMP_RIGHT, "Take exit 72B toward CA 113 North, Woodland: Davis")),
        )
    }

    @Test fun `a keep with one destination ends with it`() {
        assertEquals(
            listOf("Keep right toward I 80 E", "I 80 E"),
            texts(step(ManeuverType.KEEP_RIGHT, "Keep right toward I 80 East: Sacramento", ref = "I 80")),
        )
    }

    @Test fun `a route number with no name leads with the number`() {
        assertEquals(
            listOf("Turn right onto CA 1 N", "CA 1 N", "CA 1"),
            texts(step(ManeuverType.TURN_RIGHT, "Turn right onto CA 1 North", ref = "CA 1")),
        )
    }

    @Test fun `a banned turn keeps its note on every text`() {
        assertEquals(
            listOf("Turn left onto Elm St (may not be allowed)", "Elm St (may not be allowed)"),
            texts(step(ManeuverType.TURN_LEFT, "Turn left onto Elm Street", road = "Elm Street", banned = true), note = "may not be allowed"),
        )
    }

    @Test fun `a roundabout keeps the sentence with its exit count`() {
        assertEquals(
            listOf("At the roundabout, take the 2nd exit onto Elm St"),
            texts(step(ManeuverType.ROUNDABOUT, "At the roundabout, take the 2nd exit onto Elm Street", road = "Elm Street")),
        )
    }

    @Test fun `depart and arrival keep the sentence`() {
        assertEquals(listOf("Head out on Elm St"), texts(step(ManeuverType.DEPART, "Head out on Elm Street", road = "Elm Street")))
        assertEquals(listOf("Arrive at your destination"), texts(step(ManeuverType.ARRIVE, "Arrive at your destination")))
    }

    @Test fun `a turn without a road has nothing shorter`() {
        assertEquals(listOf("Make a U-turn"), texts(step(ManeuverType.UTURN, "Make a U-turn")))
        // The road is not in the text (a name the text does not use): the sentence stays.
        assertEquals(listOf("Turn right"), texts(step(ManeuverType.TURN_RIGHT, "Turn right", road = "Elm Street")))
    }

    @Test fun `a road inside a longer word is not taken for the road`() {
        assertEquals(
            listOf("Turn right onto Elmwood Avenue"),
            texts(step(ManeuverType.TURN_RIGHT, "Turn right onto Elmwood Avenue", road = "Elm")),
        )
    }

    @Test fun `a language that names the road after the verb leads with the road`() {
        assertEquals(
            listOf("右に曲がります、Elm St に入ります", "Elm St に入ります", "Elm St"),
            texts(step(ManeuverType.TURN_RIGHT, "右に曲がります、Elm St に入ります", road = "Elm St"), strings = JaNavStrings),
        )
    }

    @Test fun `a cue that already leads with the road drops only the words after it`() {
        assertEquals(
            listOf("Elm St を直進します", "Elm St"),
            texts(step(ManeuverType.CONTINUE, "Elm St を直進します", road = "Elm St"), strings = JaNavStrings),
        )
    }

    @Test fun `a narrow map leads with the street and a wide one with the sentence`() {
        val m = step(ManeuverType.TURN_LEFT, "Turn left onto West Covell Boulevard", road = "West Covell Boulevard")
        assertEquals(listOf("W Covell Blvd"), narrow(m))
        assertEquals(listOf("Turn left onto W Covell Blvd", "W Covell Blvd"), cue(m).forMap(false))
    }

    @Test fun `a narrow map leads an exit with its destinations and keeps the shorter one after`() {
        val m = step(ManeuverType.RAMP_RIGHT, "Take exit 72B toward CA 113 North, Woodland: Davis")
        assertEquals(listOf("CA 113 N / Woodland", "CA 113 N"), narrow(m))
    }

    @Test fun `a narrow map leads a route number with its direction`() {
        assertEquals(listOf("CA 1 N", "CA 1"), narrow(step(ManeuverType.TURN_RIGHT, "Turn right onto CA 1 North", ref = "CA 1")))
    }

    @Test fun `a narrow map keeps a banned turn's note`() {
        val m = step(ManeuverType.TURN_LEFT, "Turn left onto Elm Street", road = "Elm Street", banned = true)
        assertEquals(listOf("Elm St (may not be allowed)"), narrow(m, note = "may not be allowed"))
    }

    @Test fun `a narrow map keeps the sentence when nothing leads with the place`() {
        assertEquals(listOf("Make a U-turn"), narrow(step(ManeuverType.UTURN, "Make a U-turn")))
        val round = step(ManeuverType.ROUNDABOUT, "At the roundabout, take the 2nd exit onto Elm Street", road = "Elm Street")
        assertEquals(listOf("At the roundabout, take the 2nd exit onto Elm St"), narrow(round))
        assertEquals(listOf("Head out on Elm St"), narrow(step(ManeuverType.DEPART, "Head out on Elm Street", road = "Elm Street")))
    }

    @Test fun `a cue that already leads with the road is sent whole on a narrow map`() {
        val m = step(ManeuverType.CONTINUE, "Elm St を直進します", road = "Elm St")
        assertEquals(0, cue(m, strings = JaNavStrings).place)
        assertEquals(listOf("Elm St を直進します", "Elm St"), narrow(m, strings = JaNavStrings))
    }

    @Test fun `a turn into the destination's parking lot shortens to the lot in English`() {
        val m = step(ManeuverType.TURN_LEFT, EnNavStrings.intoLot(true))
        assertEquals(listOf("Turn left into the parking lot", "Parking lot"), texts(m))
        assertEquals(listOf("Parking lot"), narrow(m))
        // A language that has not given its short form keeps the sentence.
        val ja = step(ManeuverType.TURN_LEFT, JaNavStrings.intoLot(true))
        assertEquals(listOf(JaNavStrings.intoLot(true)), narrow(ja, strings = JaNavStrings))
    }

    @Test fun `the width rule`() {
        assertFalse(ManeuverMapper.narrowCue(0)) // not handed over yet
        assertTrue(ManeuverMapper.narrowCue(450)) // split screen on an 800 by 480 unit
        assertTrue(ManeuverMapper.narrowCue(599))
        assertFalse(ManeuverMapper.narrowCue(600))
        assertFalse(ManeuverMapper.narrowCue(750)) // full width on an 800 by 480 unit
        assertFalse(ManeuverMapper.narrowCue(1200)) // full width at 1280 by 720
    }

    // A variant's text comes back through Android's SpannableString, which is a stub here, so this
    // counts the variants; the texts are checked through cueTexts above.
    @Test fun `the car step carries the shorter texts as variants`() {
        val m = step(ManeuverType.TURN_RIGHT, "Turn right onto Elm Street", road = "Elm Street")
        val cue = ManeuverMapper.carStep(m, lanes = false).cue!!
        assertEquals("Turn right onto Elm St", cue.toString())
        assertEquals(1, cue.variants.size)
        val plain = ManeuverMapper.carStep(m, lanes = false, variants = false).cue!!
        assertEquals("Turn right onto Elm St", plain.toString())
        assertEquals(0, plain.variants.size)
        val tight = ManeuverMapper.carStep(m, lanes = false, narrow = true).cue!!
        assertEquals("Elm St", tight.toString())
        assertEquals(0, tight.variants.size)
        // Below car API 2 a narrow map still sends the street, alone.
        assertEquals("Elm St", ManeuverMapper.carStep(m, lanes = false, variants = false, narrow = true).cue.toString())
    }

    @Test fun aStepsWidthRuleChangesOnceThenHolds() {
        val latch = ManeuverMapper.NarrowLatch()
        // A host whose card is as wide as its words: the long text narrows the map, the short one
        // widens it. The card takes the short text once and keeps it for the step.
        assertFalse(latch.of(1 to 1, want = false))
        assertTrue(latch.of(1 to 1, want = true))
        assertTrue(latch.of(1 to 1, want = false))
        assertTrue(latch.of(1 to 1, want = true))
        assertTrue(latch.of(1 to 1, want = false))
        // The next step decides afresh.
        assertFalse(latch.of(1 to 2, want = false))
        // Split screen opened mid-step: the one change goes through.
        assertTrue(latch.of(1 to 2, want = true))
        // A new route is a new step too.
        assertFalse(latch.of(2 to 2, want = false))
    }
}
