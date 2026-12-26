package app.vela.core.hazard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * F9c ruling: the app may arrange an alert's text, never rewrite its WORDS.
 * HazardText strips only structure markers (a leading "*", leading/trailing
 * "..." runs, "&&" separators) and joins hard-wrapped lines inside one
 * paragraph (single newline to space, blank line stays a break). A known NWS
 * label line keeps the issuer's exact characters. ECCC text gets outer trim
 * plus the same hard-wrap join only. Fixtures use the Sacramento / Davis
 * area, Delaware / Kentucky, and Nova Scotia, never near the maintainer.
 */
class HazardTextTest {
    /**
     * Every non-whitespace character of the input, minus only the stripped
     * markers, appears in the output in the same order. Case-sensitive and
     * punctuation-sensitive: "TORONTO" must not come back "Toronto", and a
     * "..." the issuer wrote must still be there.
     */
    private fun skeleton(s: String): String = s.filterNot { it.isWhitespace() }

    private fun stripMarkers(input: String): String =
        input.replace("&&", "")
            .replace("*", "")
            .replace(Regex("\\.{2,}|\u2026+"), "")

    private fun assertWordsKept(input: String, output: String) {
        // Equality, not containment: nothing dropped, nothing added, nothing re-cased.
        // Marker characters are removed from both sides; the exact-equality tests
        // below pin where a marker may and may not be stripped.
        assertEquals(skeleton(stripMarkers(input)), skeleton(stripMarkers(output)))
    }

    @Test
    fun frenchAllCapsSentenceComesBackExactly() {
        val raw = "AVERTISSEMENT DE PLUIE EN VIGUEUR. IL EST PREVU 50 MM DE PLUIE A HALIFAX, NS."
        val out = HazardText.cleanInstruction(raw, HazardSource.ECCC)
        assertEquals(raw, out)
        assertWordsKept(raw, out!!)
    }

    @Test
    fun torontoOnDotsLineIsUntouched() {
        val raw = "TORONTO, ON... heavy rain"
        val out = HazardText.cleanInstruction(raw)
        assertEquals(raw, out)
        assertWordsKept(raw, out!!)
    }

    @Test
    fun unknownLabelLookalikeIsUntouched() {
        val raw = "NOTE...this is not a label"
        val out = HazardText.cleanInstruction(raw)
        assertEquals(raw, out)
        assertWordsKept(raw, out!!)
    }

    @Test
    fun middleDotsLineIsUntouched() {
        val raw = "Winds 20 to 30 mph...with gusts to 50 mph."
        val out = HazardText.cleanInstruction(raw)
        assertEquals(raw, out)
        assertWordsKept(raw, out!!)
    }

    @Test
    fun hardWrappedParagraphJoinsWithSingleSpaces() {
        val raw = "MINOR FLOODING IS FORECAST\nFOR THE SACRAMENTO RIVER NEAR\nSACRAMENTO, CA."
        val out = HazardText.cleanInstruction(raw)
        assertEquals(
            "MINOR FLOODING IS FORECAST FOR THE SACRAMENTO RIVER NEAR SACRAMENTO, CA.",
            out,
        )
        assertWordsKept(raw, out!!)
    }

    @Test
    fun allCapsBodyKeepsCaseExactly() {
        val raw = "MINOR FLOODING IS OCCURRING NEAR DAVIS. TURN AROUND, DON'T DROWN."
        val out = HazardText.cleanInstruction(raw)
        assertEquals(raw, out)
        assertWordsKept(raw, out!!)
    }

    @Test
    fun labelLinesKeepIssuerCharactersExactly() {
        val raw = "* WHAT...MINOR FLOODING IS FORECAST NEAR FRANKFORT, KY."
        val out = HazardText.cleanInstruction(raw)
        assertEquals("WHAT...MINOR FLOODING IS FORECAST NEAR FRANKFORT, KY.", out)
        assertWordsKept(raw, out!!)
    }

    @Test
    fun bareLabelLineKeepsCaseAndLosesOnlyDots() {
        val raw = "PRECAUTIONARY/PREPAREDNESS ACTIONS..."
        val out = HazardText.cleanInstruction(raw)
        assertEquals("PRECAUTIONARY/PREPAREDNESS ACTIONS", out)
        assertWordsKept(raw, out!!)
    }

    @Test
    fun unknownAllCapsWordIsNotALabel() {
        val raw = "RIVER...MINOR FLOODING IS FORECAST NEAR DAVIS."
        val out = HazardText.cleanInstruction(raw)
        assertEquals(raw, out)
        assertWordsKept(raw, out!!)
    }

    @Test
    fun markersAndAmpersandsAreStructuralOnly() {
        val raw = "...* TURN AROUND, DON'T DROWN NEAR SACRAMENTO. ...\n&&\n* WHERE...SACRAMENTO RIVER AT DAVIS."
        val out = HazardText.cleanInstruction(raw)
        assertEquals(
            "TURN AROUND, DON'T DROWN NEAR SACRAMENTO.\n\nWHERE...SACRAMENTO RIVER AT DAVIS.",
            out,
        )
        assertWordsKept(raw, out!!)
    }

    @Test
    fun sentenceEndingInDotsKeepsThem() {
        val raw = "Stay alert...\n\nRain * snow mix is possible north-\nwest of Davis."
        val out = HazardText.cleanInstruction(raw)
        assertEquals("Stay alert...\n\nRain * snow mix is possible north- west of Davis.", out)
        assertWordsKept(raw, out!!)
    }

    @Test
    fun headlineParagraphLosesItsDotPair() {
        val raw = "...FLOOD WARNING REMAINS IN EFFECT UNTIL 4 PM PDT...\n\nTurn around, don't drown."
        val out = HazardText.cleanProduct(raw)
        assertEquals("FLOOD WARNING REMAINS IN EFFECT UNTIL 4 PM PDT\n\nTurn around, don't drown.", out)
        assertWordsKept(raw, out!!)
    }

    @Test
    fun dashListLinesStayOnTheirOwnLines() {
        val raw = "Locations affected include:\n- Davis\n- Woodland\n- Winters"
        val out = HazardText.cleanProduct(raw)
        assertEquals("Locations affected include:\n\n- Davis\n\n- Woodland\n\n- Winters", out)
        assertWordsKept(raw, out!!)
    }

    @Test
    fun productSectionsStaySeparate() {
        val raw = "THE FLOOD WARNING CONTINUES FOR KENT COUNTY, DE...\n" +
            "* WHAT...MINOR FLOODING IS FORECAST.\n" +
            "* WHERE...ST JONES RIVER NEAR DOVER."
        val out = HazardText.cleanProduct(raw)
        assertEquals(
            "THE FLOOD WARNING CONTINUES FOR KENT COUNTY, DE...\n\n" +
                "WHAT...MINOR FLOODING IS FORECAST.\n\n" +
                "WHERE...ST JONES RIVER NEAR DOVER.",
            out,
        )
        assertWordsKept(raw, out!!)
    }

    @Test
    fun ecccMultilineTextJoinsWrapsWithTrimOnly() {
        val raw = "  Avertissement de vent en vigueur pour Halifax, Nouvelle-Ecosse.\n" +
            "Les vents forts persistent ce soir pres de Bedford Basin.  \n"
        val out = HazardText.cleanInstruction(raw, HazardSource.ECCC)
        assertEquals(
            "Avertissement de vent en vigueur pour Halifax, Nouvelle-Ecosse. " +
                "Les vents forts persistent ce soir pres de Bedford Basin.",
            out,
        )
        assertWordsKept(raw, out!!)
        val english = "Wind warning in effect for Sydney, Nova Scotia. Strong winds continue tonight."
        val outEn = HazardText.cleanProduct(" $english ", HazardSource.ECCC)
        assertEquals(english, outEn)
        assertWordsKept(english, outEn!!)
    }

    @Test
    fun blankInstructionsAreNull() {
        assertNull(HazardText.cleanInstruction(null))
        assertNull(HazardText.cleanInstruction("  "))
        assertNull(HazardText.cleanInstruction("..."))
        assertNull(HazardText.cleanProduct(null))
        assertNull(HazardText.cleanProduct("  "))
    }

    @Test
    fun titleIsTrimmedAndDemarked() {
        assertEquals("Flood Warning", HazardText.cleanTitle("...Flood Warning..."))
        assertEquals("Flood Warning", HazardText.cleanTitle("  Flood   Warning  "))
        assertNull(HazardText.cleanTitle(null))
        assertNull(HazardText.cleanTitle("  "))
    }
}
