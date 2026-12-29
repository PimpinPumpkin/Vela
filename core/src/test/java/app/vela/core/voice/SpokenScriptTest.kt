package app.vela.core.voice

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The run-splitting, voice gating and CJK/Latin preservation of [SpokenScript] (issue #184). The
 * real ICU romanization is Android-only, so it is injected here as a tag so we can assert exactly
 * which substrings would be sent to it, and that everything else is passed through untouched. Runs
 * break at spaces/punctuation, so a multi-word foreign name tags per word - the real ICU output is
 * identical either way ("רחוב"+" "+"הרצל" romanizes to the same string as the whole phrase).
 */
class SpokenScriptTest {

    // Wrap each romanized run in <> so the test can see precisely what was handed to ICU.
    private fun tag(text: String, voiceLang: String?) =
        SpokenScript.forVoice(text, voiceLang) { "<$it>" }

    @Test fun `latin voice romanizes a hebrew name and keeps the english around it`() {
        assertEquals("Turn right onto <רחוב> <הרצל>", tag("Turn right onto רחוב הרצל", "en"))
    }

    @Test fun `a voice keeps its OWN script but romanizes scripts it cannot read`() {
        // Own-script text is left alone: a Hebrew voice reads Hebrew, a Russian voice reads Cyrillic.
        val heb = "פנה ימינה לרחוב הרצל"
        assertEquals(heb, tag(heb, "he"))
        assertEquals(heb, tag(heb, "iw"))
        assertEquals("Поверните на Тверскую", tag("Поверните на Тверскую", "ru"))
        // But a foreign script IS romanized even for a non-Latin voice - Latin is the universal
        // fallback (a Chinese/Russian driver in Israel gets Latin, not dropped Hebrew). issue #184.
        assertEquals("onto <רחוב> <הרצל>", tag("onto רחוב הרצל", "zh"))
        assertEquals("на <רחוב>", tag("на רחוב", "ru")) // Cyrillic kept, Hebrew romanized
    }

    @Test fun `a chinese voice keeps Han but romanizes hebrew in the same string`() {
        // Han is never romanized (would become pinyin), so a zh voice reads it; the Hebrew is Latinized.
        assertEquals("往 明治通り <רחוב>", tag("往 明治通り רחוב", "zh"))
    }

    @Test fun `pure english is returned unchanged - ICU never invoked`() {
        assertEquals("Turn right onto 5th Ave", tag("Turn right onto 5th Ave", "en"))
    }

    @Test fun `french accents survive - only the foreign run is touched`() {
        assertEquals("onto Champs-Élysées", tag("onto Champs-Élysées", "fr"))
        assertEquals("onto Champs then <דיזנגוף>", tag("onto Champs then דיזנגוף", "en"))
    }

    @Test fun `a run keeps the marks inside its words`() {
        // Devanagari vowel signs and the virama, Thai vowel and tone marks and a Persian
        // zero-width non-joiner are not letters: a run cut at each one handed ICU single
        // consonants and left the marks in the spoken text.
        assertEquals("onto <नया> <मार्ग>", tag("onto नया मार्ग", "en"))
        assertEquals("onto <ถนนสุขุม>", tag("onto ถนนสุขุม", "en"))
        assertEquals("onto <کوچه\u200cباغ>", tag("onto کوچه\u200cباغ", "en"))
        // A mark after a Latin letter stays with it and is never romanized.
        assertEquals("onto Cafe\u0301", tag("onto Cafe\u0301", "en"))
    }

    @Test fun `CJK is left for native voices, not mis-romanized`() {
        assertEquals("Turn onto 明治通り", tag("Turn onto 明治通り", "en"))
    }

    @Test fun `greek and cyrillic runs romanize under a latin voice`() {
        assertEquals("onto <Λεωφόρος> <Κηφισίας>", tag("onto Λεωφόρος Κηφισίας", "en"))
        assertEquals("onto <Тверская> <улица>", tag("onto Тверская улица", "de"))
    }

    @Test fun `region-tagged voice code is handled`() {
        assertEquals("onto <רחוב>", tag("onto רחוב", "en-US"))
        assertEquals("onto רחוב", tag("onto רחוב", "he-IL"))
    }

    @Test fun `separators between foreign words pass through`() {
        assertEquals("<שדרות>, <בן> <גוריון>", tag("שדרות, בן גוריון", "en"))
    }

    // --- Real romanized names from the basemap (dict) ---
    private val dict = mapOf("רחוב הרצל" to "Rehov Herzl")

    @Test fun `voice uses the real name from the dict, ICU only for the rest`() {
        // The dict name speaks properly; an unmapped foreign name still falls back to ICU (tagged).
        assertEquals(
            "Turn onto Rehov Herzl then <דיזנגוף>",
            SpokenScript.forVoice("Turn onto רחוב הרצל then דיזנגוף", "en", dict) { "<$it>" },
        )
    }

    @Test fun `display uses the real name but keeps local script when the dict has none`() {
        // No ICU on display: an unmapped Hebrew or Cyrillic name keeps its local script.
        assertEquals("Turn onto Rehov Herzl", SpokenScript.forDisplay("Turn onto רחוב הרצל", "en", dict))
        assertEquals("Turn onto דיזנגוף", SpokenScript.forDisplay("Turn onto דיזנגוף", "en", dict))
        assertEquals("Turn onto ул. Хан Крум", SpokenScript.forDisplay("Turn onto ул. Хан Крум", "en", emptyMap()))
    }

    @Test fun `display transliterates greek street names to latin for non-greek readers`() {
        assertEquals("Turn right onto Chatzichristou", SpokenScript.forDisplay("Turn right onto Χατζηχρήστου", "en", emptyMap()))
        assertEquals("Vasilissis Amalias", SpokenScript.forDisplay("Βασιλίσσης Αμαλίας", "en", emptyMap()))
        assertEquals("Othonos", SpokenScript.forDisplay("Όθωνος", "en", emptyMap()))
        assertEquals("Leoforos Kifisias", SpokenScript.forDisplay("Λεωφόρος Κηφισίας", "en", emptyMap()))
        assertEquals("Evangelismos", SpokenScript.forDisplay("Ευαγγελισμός", "en", emptyMap()))
        assertEquals("Boumpoulinas", SpokenScript.forDisplay("Μπουμπουλίνας", "en", emptyMap()))
        // ELOT 743 writes initial ντ/γκ as nt/gk, and handles polytonic Greek letters cleanly.
        assertEquals("Ntounant", SpokenScript.forDisplay("Ντουνάντ", "en", emptyMap()))
        assertEquals("Gkyzi", SpokenScript.forDisplay("Γκύζη", "en", emptyMap()))
        assertEquals("Agiou Nikolaou", SpokenScript.forDisplay("Ἁγίου Νικολάου", "en", emptyMap()))
        // A dictionary entry still wins over ELOT 743.
        assertEquals("Leof. Vasilisis Amalias", SpokenScript.forDisplay("Βασιλίσσης Αμαλίας", "en", mapOf("Βασιλίσσης Αμαλίας" to "Leof. Vasilisis Amalias")))
        // A Greek UI keeps Greek.
        assertEquals("Στρίψτε δεξιά στην Χατζηχρήστου", SpokenScript.forDisplay("Στρίψτε δεξιά στην Χατζηχρήστου", "el", emptyMap()))
    }

    @Test fun `a hebrew UI keeps hebrew even when the dict has a latin name`() {
        assertEquals("פנה אל רחוב הרצל", SpokenScript.forDisplay("פנה אל רחוב הרצל", "he", dict))
    }

    // Japanese road names: Google's English directions keep them in kanji, and OpenStreetMap's
    // name:en is the real English name. ICU still never touches kanji or kana.
    private val tokyo = mapOf("丸の内室町線" to "Marunouchi-Muromachi Line", "日比谷通り" to "Hibiya Street")

    @Test fun `an english reader gets the english name of a japanese road from the dict`() {
        assertEquals(
            "Turn left onto Marunouchi-Muromachi Line",
            SpokenScript.forDisplay("Turn left onto 丸の内室町線", "en", tokyo),
        )
        assertEquals("Hibiya Street", SpokenScript.forDisplay("日比谷通り", "en", tokyo))
    }

    @Test fun `an unmapped japanese name keeps its kanji on display and in speech`() {
        assertEquals("Turn right onto 鍛冶橋通り", SpokenScript.forDisplay("Turn right onto 鍛冶橋通り", "en", tokyo))
        assertEquals(
            "Turn onto Hibiya Street then 鍛冶橋通り",
            SpokenScript.forVoice("Turn onto 日比谷通り then 鍛冶橋通り", "en", tokyo) { "<$it>" },
        )
    }

    @Test fun `a japanese or chinese reader keeps the kanji`() {
        assertEquals("丸の内室町線を左折", SpokenScript.forDisplay("丸の内室町線を左折", "ja", tokyo))
        assertEquals("往 日比谷通り", SpokenScript.forDisplay("往 日比谷通り", "zh", tokyo))
    }

    // The dict path (issue #251 stall, 2026-09-03): the road-name table can hold a whole region's
    // names, and the banner applies it twice per GPS fix on the main thread.
    @Test fun `display dict swaps a local name for its latin form, longest name first`() {
        val dict = mapOf("רחוב" to "Rehov", "רחוב הרצל" to "Rehov Herzl")
        assertEquals("Turn right onto Rehov Herzl", SpokenScript.forDisplay("Turn right onto רחוב הרצל", "en", dict))
    }

    @Test fun `plain-script text returns as-is without touching a big dict`() {
        // Every matchable entry carries a foreign-script character, so text without one can never
        // match: it must come back identical (and, by construction, without a sort of the table).
        val big = HashMap<String, String>()
        for (i in 0 until 200_000) big["רחוב $i"] = "Rehov $i"
        val text = "Turn right onto Elm Street"
        assertEquals(text, SpokenScript.forDisplay(text, "en", big))
        val t0 = System.nanoTime()
        repeat(200) { SpokenScript.forDisplay(text, "en", big) }
        val perCallMs = (System.nanoTime() - t0) / 200 / 1e6
        org.junit.Assert.assertTrue("plain text took ${perCallMs} ms per call", perCallMs < 1.0)
    }

    @Test fun `a replaced dict instance is honored, not the cached digest of the old one`() {
        val a = mapOf("רחוב" to "Rehov")
        val b = mapOf("רחוב" to "Street")
        assertEquals("onto Rehov", SpokenScript.forDisplay("onto רחוב", "en", a))
        assertEquals("onto Street", SpokenScript.forDisplay("onto רחוב", "en", b))
        assertEquals("onto Rehov", SpokenScript.forDisplay("onto רחוב", "en", a))
        // A reader of the name's own script keeps it, whatever the dict says.
        assertEquals("onto רחוב", SpokenScript.forDisplay("onto רחוב", "he", b))
    }

    @Test fun `the drive's opener waits for a romanized name only when the voice cannot read the name`() {
        // A Russian voice reads a Cyrillic street as it is: nothing to wait for.
        assertEquals(false, SpokenScript.waitsForLatin("Двигайтесь на север по улице Тверская", "ru", emptyMap()))
        // An English voice and a Hebrew street: worth the wait until the name is known.
        assertEquals(true, SpokenScript.waitsForLatin("Head north on רחוב הרצל", "en", emptyMap()))
        assertEquals(false, SpokenScript.waitsForLatin("Head north on רחוב הרצל", "en", mapOf("רחוב הרצל" to "Rehov Herzl")))
        // A Russian voice and a Hebrew street still waits; an all-Latin line never does.
        assertEquals(true, SpokenScript.waitsForLatin("Двигайтесь на север по רחוב הרצל", "ru", emptyMap()))
        assertEquals(false, SpokenScript.waitsForLatin("Head north on Covell Boulevard", "en", emptyMap()))
        // A Japanese voice reads its own kanji and kana.
        assertEquals(false, SpokenScript.waitsForLatin("明治通りを北へ進みます", "ja", emptyMap()))
    }

    @Test fun `a step's words and names swap together for a reader who cannot read them`() {
        val road = "طريق الملك فهد الفرعي"
        val dict = mapOf(road to "King Fahd Branch Rd", "طريق العروبة" to "Al Urubah Rd")
        val m = app.vela.core.model.Maneuver(
            app.vela.core.model.ManeuverType.TURN_RIGHT, "Turn right onto $road", app.vela.core.model.LatLng(24.7126, 46.6730), 500.0, 50.0,
            road = road, instructionNoRoad = "Turn right",
            renames = listOf(app.vela.core.model.RoadRename(300.0, "طريق العروبة", null), app.vela.core.model.RoadRename(400.0, null, "40")),
        )
        val shown = SpokenScript.forDisplay(m, "en", dict)
        assertEquals("Turn right onto King Fahd Branch Rd", shown.instruction)
        assertEquals("King Fahd Branch Rd", shown.road)
        assertEquals("Turn right", shown.instructionNoRoad)
        assertEquals(listOf("Al Urubah Rd", null), shown.renames.map { it.road })
        assertEquals(m.renames[1], shown.renames[1])
        // An Arabic reader, an empty dictionary and a step with nothing to swap: the step itself.
        org.junit.Assert.assertSame(m, SpokenScript.forDisplay(m, "ar", dict))
        org.junit.Assert.assertSame(m, SpokenScript.forDisplay(m, "en", emptyMap()))
        val plain = m.copy(instruction = "Turn right onto Elm St", road = "Elm St", renames = emptyList())
        org.junit.Assert.assertSame(plain, SpokenScript.forDisplay(plain, "en", dict))
    }

    @Test fun `the route's names go over the map's in one map per pair, or the map's itself`() {
        val merge = SpokenScript.Merged()
        val phone = mapOf("طريق الملك فهد الفرعي" to "Tariq al Malik Fahd al Fari", "طريق العروبة" to "Al Urubah Road")
        val route = mapOf("طريق الملك فهد الفرعي" to "King Fahd Branch Rd")
        val both = merge.of(phone, route)
        assertEquals("King Fahd Branch Rd", both["طريق الملك فهد الفرعي"])
        assertEquals("Al Urubah Road", both["طريق العروبة"])
        org.junit.Assert.assertSame(both, merge.of(phone, route))
        // The phone's map already has the route's names (it merges them itself): that map, not a copy.
        val covered = phone + route
        org.junit.Assert.assertSame(covered, merge.of(covered, route))
        org.junit.Assert.assertSame(phone, merge.of(phone, emptyMap()))
        org.junit.Assert.assertSame(route, merge.of(emptyMap(), route))
    }

    @Test fun `display transliterates georgian and greek to latin while keeping bulgarian and ukrainian native`() {
        assertEquals("Turn right onto Merab Kostavas", SpokenScript.forDisplay("Turn right onto მერაბ კოსტავას", "en", emptyMap()))
        assertEquals("Turn onto SHOTA RUSTAVELI", SpokenScript.forDisplay("Turn onto ᲨᲝᲗᲐ ᲠᲣᲡᲗᲐᲕᲔᲚᲘ", "en", emptyMap()))
        assertEquals("Turn onto მერაბ კოსტავას", SpokenScript.forDisplay("Turn onto მერაბ კოსტავას", "ka", emptyMap()))
        assertEquals("Turn onto Leoforos Kifisias", SpokenScript.forDisplay("Turn onto Λεωφόρος Κηφισίας", "en", emptyMap()))
        assertEquals("Head east on пл. „Независимост“", SpokenScript.forDisplay("Head east on пл. „Независимост“", "en", emptyMap()))
        assertEquals("Head southwest on вул. Хрещатик", SpokenScript.forDisplay("Head southwest on вул. Хрещатик", "en", emptyMap()))
    }
}
