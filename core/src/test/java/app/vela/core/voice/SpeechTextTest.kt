package app.vela.core.voice

import org.junit.Assert.assertEquals
import org.junit.Test

class SpeechTextTest {

    private fun split(t: String) = SpeechText.splitSentences(t)

    // --- Real sentence ends SHOULD split (so a pause is spliced) ---

    @Test fun `vela nav prefix splits after navigation`() {
        assertEquals(
            listOf("Starting navigation.", "Turn right onto Main Street"),
            split("Starting navigation. Turn right onto Main Street"),
        )
    }

    @Test fun `faster route prefix splits`() {
        assertEquals(
            listOf("Taking the faster route.", "In a quarter mile, turn left"),
            split("Taking the faster route. In a quarter mile, turn left"),
        )
    }

    @Test fun `test-voice phrase splits at the real period`() {
        assertEquals(
            listOf("Voice guidance is on.", "In a quarter mile, turn right."),
            split("Voice guidance is on. In a quarter mile, turn right."),
        )
    }

    @Test fun `digit-started next clause splits`() {
        assertEquals(
            listOf("Recalculating.", "3 miles to your destination"),
            split("Recalculating. 3 miles to your destination"),
        )
    }

    // --- A road-type word before the period is NOT split, on purpose ---
    // "Street."/"Avenue." etc. are ambiguous: they're a genuine sentence end in "…Main Street. Then…",
    // but forSpeech ALSO produces them from an abbreviation ("St. Mary" → "Street. Mary"). Since we
    // can't tell them apart, we conservatively don't split there — no spurious mid-name pause. Real
    // Vela multi-sentence prompts break after ordinary words ("navigation."/"route."/"on."), so this
    // costs nothing in practice.
    @Test fun `road-type word before period is left whole to avoid false name splits`() {
        assertEquals(
            listOf("Turn right onto Main Street. Then merge onto Interstate 80."),
            split("Turn right onto Main Street. Then merge onto Interstate 80."),
        )
    }

    @Test fun `three sentences yield three chunks`() {
        assertEquals(listOf("One.", "Two.", "Three."), split("One. Two. Three."))
    }

    // --- Abbreviations / names must NOT split (the review-caught bug) ---

    @Test fun `abbreviation Jr in a street name does not split`() {
        assertEquals(
            listOf("Turn right onto Martin Luther King Jr. Boulevard"),
            split("Turn right onto Martin Luther King Jr. Boulevard"),
        )
    }

    @Test fun `abbreviation Mt in a street name does not split`() {
        assertEquals(listOf("Turn left onto Mt. Vernon Avenue"), split("Turn left onto Mt. Vernon Avenue"))
    }

    @Test fun `forSpeech-expanded Street dot before a name does not split`() {
        // VoiceGuide.forSpeech turns "St. Mary" (Saint) into "Street. Mary"; must stay one chunk.
        assertEquals(listOf("Turn onto Street. Mary's Road"), split("Turn onto Street. Mary's Road"))
    }

    @Test fun `directional abbreviation N dot does not split`() {
        assertEquals(listOf("Continue on North. Baker Avenue"), split("Continue on North. Baker Avenue"))
    }

    @Test fun `single-letter initial does not split`() {
        assertEquals(listOf("Head to U.S. Route 50"), split("Head to U.S. Route 50"))
    }

    @Test fun `lowercase continuation is not a sentence break`() {
        assertEquals(listOf("Continue on Elm St. then turn right"), split("Continue on Elm St. then turn right"))
    }

    // --- Numbers / trailing punctuation must NOT split ---

    @Test fun `decimal does not split`() {
        assertEquals(listOf("In 0.5 miles turn right"), split("In 0.5 miles turn right"))
    }

    @Test fun `trailing period is a single sentence`() {
        assertEquals(listOf("You have arrived."), split("You have arrived."))
    }

    @Test fun `single instruction is returned unchanged`() {
        val s = "In a quarter mile, turn right onto Main Street"
        assertEquals(listOf(s), split(s))
    }

    @Test fun `blank and tiny inputs are safe`() {
        assertEquals(listOf(""), split(""))
        assertEquals(listOf("."), split("."))
    }

    // --- Street-ordinal reading (128th → "one twenty eighth") ---
    // Space, not hyphen, between tens and ordinal: the hyphenated compound got a reduced "-ty"
    // from the neural voice ("152nd" → sounded like "one fifth second" on a real drive).

    private fun num(t: String) = SpeechText.spokenNumbers(t)

    @Test fun `three-digit street ordinal reads the street way`() {
        assertEquals("Turn right onto one twenty eighth Street", num("Turn right onto 128th Street"))
        assertEquals("one forty fifth Avenue", num("145th Avenue"))
        assertEquals("two thirty third", num("233rd"))
        assertEquals("one fifty second Street", num("152nd Street")) // the real-drive report
    }

    @Test fun `round hundred and low remainder`() {
        assertEquals("one hundredth Street", num("100th Street"))
        assertEquals("one oh fifth", num("105th"))
        assertEquals("one oh first", num("101st"))
        assertEquals("one tenth", num("110th"))
        assertEquals("two twentieth", num("220th"))
    }

    @Test fun `one and two digit ordinals are left for espeak`() {
        assertEquals("5th Street", num("5th Street"))
        assertEquals("42nd", num("42nd"))
        assertEquals("Head east on Main Street", num("Head east on Main Street"))
    }

    // --- Route numbers (I 280 → "I two eighty") ---

    private fun route(t: String) = SpeechText.spokenRouteNumbers(t)

    @Test fun `three-digit route numbers are read in pairs`() {
        assertEquals("I five oh five", route("I 505"))
        assertEquals("US one oh one", route("US 101"))
        assertEquals("I two eighty", route("I 280"))
        assertEquals("eye two eighty", route("eye 280")) // the spoken Interstate (expandForSpeech)
        assertEquals("I six eighty", route("I 680"))
        assertEquals("State Route one thirteen", route("State Route 113"))
        assertEquals("Interstate two eighty", route("Interstate 280"))
        assertEquals("Highway one oh one", route("Highway 101"))
        assertEquals("I five hundred", route("I 500")) // a made-up ref: a round hundred
    }

    @Test fun `four-digit route numbers are read in pairs too`() {
        // Made-up refs: no Interstate has four digits.
        assertEquals("I eleven fifty", route("I 1150"))
        assertEquals("I eleven hundred", route("I 1100"))
        assertEquals("I twenty oh five", route("I 2005"))
        assertEquals("I two thousand", route("I 2000"))
    }

    @Test fun `only a number after a route word is a route number`() {
        assertEquals("I 80", route("I 80"))
        assertEquals("I 5 North", route("I 5 North"))
        assertEquals("US 50", route("US 50"))
        assertEquals("take the 101 exit", route("take the 101 exit"))
        assertEquals("In 500 feet, turn right", route("In 500 feet, turn right"))
        assertEquals("1451 W Covell Blvd", route("1451 W Covell Blvd"))
        assertEquals("Continue for 280 miles", route("Continue for 280 miles"))
        assertEquals("128th Street", route("128th Street"))
        assertEquals("I 505B", route("I 505B"))
        assertEquals("Route 505.5", route("Route 505.5"))
        assertEquals("I 12345", route("I 12345"))
    }

    @Test fun `four-digit numbers are untouched`() {
        assertEquals("1280th", num("1280th"))
    }

    // --- Clause splitting (comma / semicolon beats) ---

    private fun clauses(t: String) = SpeechText.splitClauses(t)

    @Test fun `comma with a space is a clause break`() {
        assertEquals(listOf("In a quarter mile,", "turn right onto Main Street"), clauses("In a quarter mile, turn right onto Main Street"))
    }

    @Test fun `semicolon is a clause break`() {
        assertEquals(listOf("powered by Google;", "protected by privacy"), clauses("powered by Google; protected by privacy"))
    }

    @Test fun `a grouped number is not split`() {
        assertEquals(listOf("In 1,000 feet turn right"), clauses("In 1,000 feet turn right"))
    }

    @Test fun `no comma returns one clause`() {
        assertEquals(listOf("Turn right onto Main Street"), clauses("Turn right onto Main Street"))
    }

    @Test fun `with towardJoin on the comma before toward stays inside the phrase`() {
        app.vela.core.config.TuneOverride.reader = { key -> if (key == "towardJoin") 1.0 else null }
        try {
            val spoken = app.vela.core.i18n.EnNavStrings.expandForSpeech("Take exit 72B toward Richards Blvd")
            assertEquals("take the 72B exit, toward Richards Boulevard", spoken)
            assertEquals(listOf(spoken), clauses(spoken))
            assertEquals(
                listOf("In 1 mile,", "take the 72B exit, toward Richards Boulevard"),
                clauses("In 1 mile, take the 72B exit, toward Richards Boulevard"),
            )
            assertEquals(listOf("Head west,", "towards the river"), clauses("Head west, towards the river"))
        } finally {
            app.vela.core.config.TuneOverride.reader = null
        }
    }

    @Test fun `with towardJoin off toward starts a phrase of its own`() {
        app.vela.core.config.TuneOverride.reader = { key -> if (key == "towardJoin") 0.0 else null }
        try {
            assertEquals(listOf("take the 72B exit,", "toward Richards Boulevard"), clauses("take the 72B exit, toward Richards Boulevard"))
        } finally {
            app.vela.core.config.TuneOverride.reader = null
        }
    }

    @Test fun `by default the comma before toward stays inside the phrase`() {
        assertEquals(listOf("take the 72B exit, toward Richards Boulevard"), clauses("take the 72B exit, toward Richards Boulevard"))
    }

    @Test fun `speechFragments tags a firm pause at periods and a short one at commas`() {
        val frags = SpeechText.speechFragments("In a quarter mile, turn right. Then merge.", 0.32f, 0.16f)
        assertEquals(3, frags.size)
        assertEquals("In a quarter mile," to 0.16f, frags[0]) // comma → short beat
        assertEquals("turn right." to 0.32f, frags[1]) // sentence end → firm beat
        assertEquals("Then merge." to 0f, frags[2]) // last → no trailing silence
    }

    @Test fun `speechFragments leaves a single clause whole with no gap`() {
        assertEquals(listOf("Turn right onto Main Street" to 0f), SpeechText.speechFragments("Turn right onto Main Street", 0.32f, 0.16f))
    }

    // --- cleanSearchTranscript: turn a raw Whisper transcript into a search query ---

    private fun clean(t: String) = SpeechText.cleanSearchTranscript(t)

    @Test fun `whisper non-speech tags collapse to blank`() {
        // No real speech (silence / a tap / room noise) -> Whisper emits only bracketed sound tags.
        // These must collapse to "" so the caller's ifBlank{null} runs NO search.
        assertEquals("", clean("[music] [music] [music]"))
        assertEquals("", clean("[thud] [thud] [thud] [thud]"))
        assertEquals("", clean("[BLANK_AUDIO]"))
        assertEquals("", clean("  [ Music ]  "))
    }

    @Test fun `a truncated trailing tag from a capped capture also collapses`() {
        // Device-seen: a long non-speech run truncated at the 15 s cap ends with an UNCLOSED tag.
        // Both the complete groups and the dangling "[musi" must go, not leave the fragment behind.
        assertEquals("", clean("[music] [music] [musi"))
        assertEquals("", clean("[thud] [thud] [thud] [th"))
        // ...but a real word before a dangling tag survives.
        assertEquals("coffee", clean("coffee [noi"))
    }

    @Test fun `real query keeps its words and drops a stray tag`() {
        assertEquals("coffee shop", clean("coffee [noise] shop"))
        assertEquals("gas stations near me", clean("gas stations near me"))
    }

    @Test fun `trailing sentence punctuation and quotes are trimmed`() {
        assertEquals("Coffee near me", clean("Coffee near me."))
        assertEquals("pharmacy", clean("“pharmacy”"))
        assertEquals("hardware store", clean("hardware store!"))
    }

    @Test fun `an inner period is preserved`() {
        assertEquals("St. Paul", clean("St. Paul"))
        assertEquals("J.C. Penney", clean("J.C. Penney."))
    }

    // Google's abbreviated duration/distance strings spoken through TTS read the literal "min"
    // (transit guidance, user 2026-08-08) — units expand to words, digit-anchored so names survive.
    @Test fun `english unit abbreviations expand for speech`() {
        assertEquals("Walk 10 minutes", SpeechText.spokenEnUnits("Walk 10 min"))
        assertEquals("Walk 1 minute", SpeechText.spokenEnUnits("Walk 1 min"))
        assertEquals("11 minutes", SpeechText.spokenEnUnits("11 min"))
        assertEquals("0.4 miles", SpeechText.spokenEnUnits("0.4 mi"))
        assertEquals("1 mile", SpeechText.spokenEnUnits("1 mi"))
        assertEquals("2 hours 5 minutes", SpeechText.spokenEnUnits("2 h 5 min"))
        assertEquals("400 meters", SpeechText.spokenEnUnits("400 m"))
        assertEquals("2 kilometers", SpeechText.spokenEnUnits("2 km"))
    }

    @Test fun `unit expansion never rewrites names or clock times`() {
        assertEquals("M St", SpeechText.spokenEnUnits("M St"))
        assertEquals("Walk to Mi Casa", SpeechText.spokenEnUnits("Walk to Mi Casa"))
        assertEquals("depart 7:33 PM", SpeechText.spokenEnUnits("depart 7:33 PM"))
        assertEquals("Route 9 to H St", SpeechText.spokenEnUnits("Route 9 to H St"))
    }

    @Test fun `a clock time is read as a time, not a measurement`() {
        // The phonemizer read "5:49" as feet and inches on a real drive.
        assertEquals("five forty nine PM", SpeechText.spokenClock("5:49 PM"))
        assertEquals("six PM", SpeechText.spokenClock("6:00 PM"))
        assertEquals("twelve oh five", SpeechText.spokenClock("12:05"))
        assertEquals("seventeen oh nine", SpeechText.spokenClock("17:09"))
        assertEquals("ten thirty AM", SpeechText.spokenClock("10:30 AM"))
    }

    @Test fun `an exit number of three or four digits is read in pairs`() {
        assertEquals("take the one eighty six exit", SpeechText.spokenExitNumbers("take the 186 exit"))
        assertEquals("Exit five 19B toward Sacramento", SpeechText.spokenExitNumbers("Exit 519B toward Sacramento"))
        assertEquals("take the one hundred exit", SpeechText.spokenExitNumbers("take the 100 exit"))
        assertEquals("take the eleven oh five exit", SpeechText.spokenExitNumbers("take the 1105 exit"))
        assertEquals("take the five oh 5A exit", SpeechText.spokenExitNumbers("take the 505A exit"))
        // A round hundred with a letter keeps its digits: "one hundred A".
        assertEquals("take the 100A exit", SpeechText.spokenExitNumbers("take the 100A exit"))
        // One and two digits, a distance, and other numbers keep the phonemizer's reading.
        assertEquals("take the 72B exit", SpeechText.spokenExitNumbers("take the 72B exit"))
        assertEquals("Exit 4A", SpeechText.spokenExitNumbers("Exit 4A"))
        assertEquals("the exit 300 feet ahead", SpeechText.spokenExitNumbers("the exit 300 feet ahead"))
        assertEquals("You've reached 1451 West Covell Boulevard", SpeechText.spokenExitNumbers("You've reached 1451 West Covell Boulevard"))
    }

    @Test fun `a 24-hour time on the hour and at midnight keeps its hour`() {
        // With no AM or PM, the hour alone read as a count, and hour 0 read as nothing.
        assertEquals("twenty one hundred", SpeechText.spokenClock("21:00"))
        assertEquals("oh nine hundred", SpeechText.spokenClock("09:00"))
        assertEquals("midnight", SpeechText.spokenClock("00:00"))
        assertEquals("zero thirty", SpeechText.spokenClock("00:30"))
        assertEquals("zero oh five", SpeechText.spokenClock("00:05"))
        assertEquals("twelve thirty AM", SpeechText.spokenClock("0:30 AM"))
        assertEquals("Davis Food Co-op closes at midnight and you arrive around twenty three forty",
            SpeechText.spokenClock("Davis Food Co-op closes at 00:00 and you arrive around 23:40"))
    }

    @Test fun `it only rewrites what is actually a clock`() {
        assertEquals("a 1:5 slope", SpeechText.spokenClock("a 1:5 slope"))
        assertEquals("ratio 30:70", SpeechText.spokenClock("ratio 30:70"))
    }

    @Test fun `the whole sentence survives the rewrite`() {
        assertEquals(
            "Shop closes at six PM and you arrive around five forty nine PM",
            SpeechText.spokenClock("Shop closes at 6:00 PM and you arrive around 5:49 PM"),
        )
    }
}
