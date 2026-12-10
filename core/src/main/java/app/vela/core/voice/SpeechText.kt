package app.vela.core.voice

/**
 * Pure text helpers for the spoken-guidance path (kept in :core so they're unit-tested and reusable
 * across synths). No Android dependencies.
 */
object SpeechText {

    /**
     * Split [text] into sentences at a terminal ". "/"! "/"? ", but ONLY at a *real* sentence break —
     * never inside a name — so a neural synth can splice a pause between them at genuine periods.
     *
     * A period counts as a break only when the word before it is not an abbreviation / road-type /
     * directional word (`Jr.`, `Mt.`, `St.`, `Blvd.`, `N.`, and — because [VoiceGuide.forSpeech]
     * expands `St.`→`Street.`, `N.`→`North.` — the spelled-out forms too) AND the next clause starts
     * with a capital or digit. So `"Martin Luther King Jr. Boulevard"` stays whole while
     * `"…onto Main Street. Then merge…"` splits. Decimals (`"0.5 mi"`) and a trailing period never
     * split. Returns a single-element list when nothing qualifies, so single-sentence prompts are
     * untouched (and callers pay no extra synthesis cost).
     */
    fun splitSentences(text: String): List<String> {
        if (text.length < 2) return listOf(text)
        val cuts = ArrayList<Int>()
        for (m in SENTENCE_BREAK.findAll(text)) {
            val punct = m.range.first
            var j = punct - 1
            while (j >= 0 && text[j].isLetterOrDigit()) j--
            val word = text.substring(j + 1, punct)
            val nextStart = m.range.last + 1
            val next = text.getOrNull(nextStart) ?: continue
            if (word.length > 1 && word.lowercase() !in NO_SPLIT_BEFORE && (next.isUpperCase() || next.isDigit())) {
                cuts.add(nextStart)
            }
        }
        if (cuts.isEmpty()) return listOf(text)
        val parts = ArrayList<String>(cuts.size + 1)
        var start = 0
        for (c in cuts) { parts.add(text.substring(start, c).trim()); start = c }
        parts.add(text.substring(start).trim())
        return parts.filter { it.isNotEmpty() }.ifEmpty { listOf(text) }
    }

    /**
     * Split [text] at CLAUSE boundaries — a comma or semicolon followed by whitespace — so a neural
     * synth can splice a short beat there (Piper reads straight through commas otherwise, running
     * "In a quarter mile, turn right" together). Requires the space, so a grouped number like "1,000"
     * (comma-digit, no space) is never split. A `;` is always a break; a `,` is too (nav commas are
     * clause boundaries), except before "toward" while [towardJoin] is on. Single-fragment inputs
     * return unchanged.
     */
    fun splitClauses(text: String): List<String> {
        if (text.length < 2) return listOf(text)
        val join = towardJoin()
        val cuts = CLAUSE_BREAK.findAll(text).map { it.range.last + 1 }
            .filterNot { join && opensWith(text, it, "toward") }.toList()
        if (cuts.isEmpty()) return listOf(text)
        val parts = ArrayList<String>(cuts.size + 1)
        var start = 0
        for (c in cuts) { parts.add(text.substring(start, c).trim()); start = c }
        parts.add(text.substring(start).trim())
        return parts.filter { it.isNotEmpty() }.ifEmpty { listOf(text) }
    }

    /** The comma `expandForSpeech` puts before "toward" stays inside the phrase, so the voice says
     *  the pause in the same pass. A phrase that opened with "toward" lost its first consonant
     *  (heard as "Ford", SPEC 9.1). Dial `towardJoin`, off by default: 0 makes "toward ..." a phrase of its own. */
    fun towardJoin(): Boolean = app.vela.core.config.CalibrationStore.latest.tune("towardJoin", 0.0) >= 0.5

    /** [word] starts at [at] in [text] as a whole word, in any case. */
    private fun opensWith(text: String, at: Int, word: String): Boolean =
        text.regionMatches(at, word, 0, word.length, ignoreCase = true) &&
            text.getOrNull(at + word.length)?.isLetter() != true

    /**
     * The speakable fragments of [text], each tagged with the SILENCE (seconds) to splice AFTER it:
     * a strong [sentenceGap] at sentence ends (`. ! ?`), a shorter [clauseGap] at commas/semicolons,
     * and 0 after the final fragment. Lets the neural voice phrase a prompt naturally ("In a quarter
     * mile, ‹beat› turn right onto Main Street. ‹beat› Then …") in one pass. Falls back to the whole
     * text with no gap when nothing splits (so single-clause prompts pay no cost).
     */
    fun speechFragments(text: String, sentenceGap: Float, clauseGap: Float): List<Pair<String, Float>> {
        val sentences = splitSentences(text)
        val out = ArrayList<Pair<String, Float>>()
        for ((si, sentence) in sentences.withIndex()) {
            val clauses = splitClauses(sentence)
            for ((ci, clause) in clauses.withIndex()) {
                if (clause.isBlank()) continue
                val gap = when {
                    ci != clauses.lastIndex -> clauseGap // between clauses of the same sentence
                    si != sentences.lastIndex -> sentenceGap // between sentences
                    else -> 0f // the very end
                }
                out.add(clause to gap)
            }
        }
        return out.ifEmpty { listOf(text to 0f) }
    }

    /**
     * Read 3-digit street ordinals the way people (and Google's voice) say them — "128th" → "one
     * twenty-eighth", not "one hundred and twenty-eighth", which the neural G2P mangles into a stuttery
     * "one, hundred and 28th". Only touches 3-digit ordinals (100-999); espeak reads 1-2 digit ordinals
     * ("5th", "42nd") fine on its own, and 4-digit+ are left alone (rare in street names, and the
     * hundreds-word convention breaks down). Whole-number only (won't touch "1.28th").
     */
    fun spokenNumbers(text: String): String =
        STREET_ORDINAL.replace(text) { m ->
            val h = m.groupValues[1].toInt()
            val r = m.groupValues[2].toInt()
            when {
                r == 0 -> "${CARD[h]} hundredth"      // 100th → "one hundredth"
                r < 10 -> "${CARD[h]} oh ${ORD1[r]}"  // 105th → "one oh fifth"
                else -> "${CARD[h]} ${twoDigitOrdinal(r)}" // 128th → "one twenty eighth"
            }
        }

    /**
     * Read three and four digit route numbers the way US drivers and Google's voice say them, in
     * pairs: "I 280" as "I two eighty", "US 101" as "US one oh one", "State Route 113" as "State
     * Route one thirteen", a round hundred as "five hundred". Four digits read the same way:
     * 1150 is "eleven fifty", 1100 "eleven hundred", 2005 "twenty oh five", 2000 "two thousand".
     * Only a number right after a route word (I, eye, Interstate, US, SR, State Route, Route,
     * Highway, Hwy) is touched, so distances, house numbers, counts and times keep the phonemizer's own
     * reading; exit numbers are [spokenExitNumbers]. One and two digit numbers are left alone: the
     * phonemizer says them right.
     */
    fun spokenRouteNumbers(text: String): String =
        ROUTE_NUMBER.replace(text) { m -> m.groupValues[1] + " " + routeNumberWords(m.groupValues[2].toInt()) }

    /**
     * Read a three or four digit exit number in pairs, as US drivers and Google's voice say it:
     * exit 186 is "one eighty six", 100 "one hundred", 1105 "eleven oh five", in "Exit 186" and
     * in "the 186 exit", the form [app.vela.core.i18n.EnNavStrings.expandForSpeech] gives "take
     * exit 186". A letter after it is said as a letter: the last pair stays in digits joined to it
     * ("519B" is "five 19B", read "five nineteen B"), since a lone "A" after a word is read as the
     * article. A round hundred with a letter keeps its digits ("100A" reads "one hundred A").
     * One and two digit exits are left alone.
     */
    fun spokenExitNumbers(text: String): String {
        val words = { num: String, letter: String ->
            val n = num.toInt()
            val r = n % 100
            when {
                letter.isEmpty() -> routeNumberWords(n)
                r == 0 -> num + letter
                else -> twoDigitCardinal(n / 100) + (if (r < 10) " oh " else " ") + r + letter
            }
        }
        val before = EXIT_NUMBER_BEFORE.replace(text) { m -> m.groupValues[1] + words(m.groupValues[2], m.groupValues[3]) + m.groupValues[4] }
        return EXIT_NUMBER_AFTER.replace(before) { m -> m.groupValues[1] + words(m.groupValues[2], m.groupValues[3]) }
    }

    private fun routeNumberWords(n: Int): String {
        val head = n / 100 // 505 -> 5, 1150 -> 11
        val r = n % 100
        val lead = twoDigitCardinal(head)
        return when {
            r == 0 && n >= 1000 && head % 10 == 0 -> "${CARD[head / 10]} thousand" // 2000
            r == 0 -> "$lead hundred" // 500, 1100
            r < 10 -> "$lead oh ${CARD[r]}" // 505, 2005
            else -> "$lead ${twoDigitCardinal(r)}" // 280, 113, 1150
        }
    }

    /**
     * Read a clock time as words: "6:00 PM" -> "six PM", "5:49 PM" -> "five forty nine PM",
     * "12:05" -> "twelve oh five".
     *
     * The neural voice's phonemizer reads "5:49" as a measurement and says "five foot nine" (user
     * 2026-09-18, from a drive: a shop closing at 6 was announced with the arrival time as a
     * height). Times reach the voice from the closing-soon warning and the spoken ETA, and a colon
     * between two numbers is the one shape that goes wrong, so it is spelled out before the model
     * ever sees it. Same approach as the street ordinals above: fix the TEXT, do not fight the G2P.
     *
     * English only, and only where the whole token is a time: a bare "12:05" in other prose is rare
     * and reading it as a clock is right anyway. With AM or PM a minute of 00 is dropped, the way
     * people say it ("six PM"). On the 24-hour clock, which has no AM or PM, the hour alone read as
     * a count, so 00 minutes are "hundred" ("21:00" is "twenty one hundred", "09:00" "oh nine
     * hundred"), midnight is "midnight", and hour 0 is "zero" ("00:30" is "zero thirty").
     */
    fun spokenClock(text: String): String =
        CLOCK.replace(text) { m ->
            val h = m.groupValues[1].toInt()
            val min = m.groupValues[2].toInt()
            val suffix = m.groupValues[3]
            if (suffix.isBlank() && min == 0) {
                if (h == 0) return@replace "midnight"
                val oh = if (m.groupValues[1].length == 2 && h < 10) "oh " else ""
                return@replace "$oh${twoDigitCardinal(h)} hundred"
            }
            val hour = if (h == 0) (if (suffix.isBlank()) "zero" else "twelve") else twoDigitCardinal(h)
            val minuteWords = when {
                min == 0 -> ""
                min < 10 -> " oh ${CARD[min]}"
                else -> " ${twoDigitCardinal(min)}"
            }
            (hour + minuteWords + if (suffix.isBlank()) "" else " $suffix").trim()
        }

    /** 0-99 as words: the hour and minutes of a clock time, the pairs of a route number. */
    private fun twoDigitCardinal(n: Int): String = when {
        n < 10 -> CARD[n]
        n < 20 -> TEEN_CARD[n - 10]
        n % 10 == 0 -> TENS_CARD[n / 10]
        else -> "${TENS_CARD[n / 10]} ${CARD[n % 10]}"
    }

    /**
     * Clean a raw speech-to-text transcript into a search QUERY. Whisper (the on-device voice-search
     * ASR) is a general audio model: on non-speech audio (silence, a tap, background music) it emits
     * bracketed sound tags - "[music]", "[thud]", "[BLANK_AUDIO]" - instead of words. Those are never a
     * real search, so strip every "[...]" group, then drop the trailing sentence punctuation/quotes that
     * prose adds ("Coffee near me.") and collapse whitespace. A transcript that was ONLY sound tags
     * collapses to "", so the caller's `.ifBlank { null }` reads it as "heard nothing" (no search runs)
     * rather than searching for the literal "[music]". A real query with a stray tag ("coffee [noise]
     * shop") keeps just the words. Brackets never appear in a real place search, so this is safe; an
     * INNER period ("St. Paul") is preserved - only a trailing one is trimmed.
     *
     * A long non-speech run gets TRUNCATED at the utterance/15 s boundary, so the LAST tag can arrive
     * unterminated ("[music] [music] [musi") - device-seen. We strip both complete "[...]" groups AND a
     * dangling "[..." at the end, so that whole junk collapses to "" too (not the fragment "[musi").
     */
    fun cleanSearchTranscript(raw: String): String =
        raw.replace(BRACKET_TAG, " ")
            .replace(BRACKET_TAIL, " ")   // an unterminated trailing tag from a truncated capture
            .replace(WHITESPACE, " ")
            .trim()
            .trim('"', '“', '”')
            .trimEnd('.', '!', '?', ',', ';', ':', '…')
            .trim()

    /**
     * English unit ABBREVIATIONS → spoken words, for text that carries Google's own duration/
     * distance strings ("Walk 10 min", "0.4 mi") straight into TTS — the voice read the literal
     * "min" (user 2026-08-08, transit guidance). ENGLISH ONLY by design: the abbreviations come
     * from the `hl=` scrape language, so other locales carry their own forms and pass through
     * (callers gate on the guidance language). Every pattern is anchored to a PRECEDING DIGIT so
     * a stop or street NAME can never be rewritten ("M St" stays "M St"; "7:33 PM" is safe — the
     * char after the digit-space is 'P', not a bare unit token).
     */
    fun spokenEnUnits(text: String): String = text
        .replace(Regex("(?<=\\b1 )min\\b"), "minute")
        .replace(Regex("(?<=\\d )min\\b"), "minutes")
        .replace(Regex("(?<=\\b1 )(hr|h)\\b"), "hour")
        .replace(Regex("(?<=\\d )(hr|h)\\b"), "hours")
        .replace(Regex("(?<=\\b1 )mi\\b"), "mile")
        .replace(Regex("(?<=\\d )mi\\b"), "miles")
        .replace(Regex("(?<=\\d )ft\\b"), "feet")
        .replace(Regex("(?<=\\d )km\\b"), "kilometers")
        .replace(Regex("(?<=\\b1 )m\\b"), "meter")
        .replace(Regex("(?<=\\d )m\\b"), "meters")

    private val BRACKET_TAG = Regex("\\[[^\\]]*]")
    private val BRACKET_TAIL = Regex("\\[[^\\]]*$")
    private val WHITESPACE = Regex("\\s+")

    private fun twoDigitOrdinal(r: Int): String = when {
        r in 10..19 -> TEEN_ORD[r - 10]
        r % 10 == 0 -> TENS_ORD[r / 10]
        // SPACE, not hyphen: as two words each gets its own full stress, so the tens word keeps its
        // final consonant. The hyphenated compound ("thirty-second") was read with a reduced/flapped
        // "-ty" by the neural voice — "152nd" came out sounding like "one fifth second" on a real
        // drive (user 2026-07-06).
        else -> "${TENS_CARD[r / 10]} ${ORD1[r % 10]}"
    }

    private val STREET_ORDINAL = Regex("\\b([1-9])(\\d\\d)(?:st|nd|rd|th)\\b")
    // A route word, one space, then a whole three or four digit number ("State Route 113" matches
    // at "Route"). Not "I 505B" or "Route 505.5".
    private val ROUTE_NUMBER = Regex("""\b(I|eye|Interstate|US|SR|Route|Highway|Hwy) ([1-9]\d{2,3})\b(?!\.\d)""")
    // An exit number of three or four digits and an optional letter, in "the 186 exit" and after
    // "exit" ("Exit 519B toward"), never a distance ("exit 300 feet").
    private val EXIT_NUMBER_BEFORE = Regex("""\b(the )([1-9]\d{2,3})([A-Z]?)( exit)\b""")
    private val EXIT_NUMBER_AFTER = Regex("""\b([Ee]xit )([1-9]\d{2,3})([A-Z]?)\b(?!\.\d| (?:feet|meters|miles|kilometers|yards)\b)""")
    private val CARD = arrayOf("", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine")
    private val ORD1 = arrayOf("", "first", "second", "third", "fourth", "fifth", "sixth", "seventh", "eighth", "ninth")
    private val TEEN_ORD = arrayOf(
        "tenth", "eleventh", "twelfth", "thirteenth", "fourteenth",
        "fifteenth", "sixteenth", "seventeenth", "eighteenth", "nineteenth",
    )
    private val TENS_ORD = arrayOf(
        "", "", "twentieth", "thirtieth", "fortieth",
        "fiftieth", "sixtieth", "seventieth", "eightieth", "ninetieth",
    )
    // "6:49 PM" -> "six forty nine PM": the clock expansion needs teens as cardinals too.
    private val TEEN_CARD = arrayOf(
        "ten", "eleven", "twelve", "thirteen", "fourteen",
        "fifteen", "sixteen", "seventeen", "eighteen", "nineteen",
    )
    // A clock time, with an optional AM/PM the app formats in the device's own locale. Anchored on
    // a word boundary either side so "1:5" or a ratio in prose is left alone.
    private val CLOCK = Regex("\\b([01]?\\d|2[0-3]):([0-5]\\d)(?:\\s?([AaPp]\\.?[Mm]\\.?))?\\b")
    private val TENS_CARD = arrayOf(
        "", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety",
    )

    // Terminal punctuation followed by whitespace (so "0.5 mi" and a trailing "." don't match).
    private val SENTENCE_BREAK = Regex("[.!?]+\\s+")

    // Comma/semicolon followed by whitespace — a clause beat. The required space means a grouped
    // number ("1,000") is never split (comma-digit has no space).
    private val CLAUSE_BREAK = Regex("[,;]\\s+")

    // A period after one of these is an abbreviation/name dot, not a sentence end — don't split on it.
    // Road-type + directional + title abbreviations AND the words forSpeech expands them into.
    private val NO_SPLIT_BEFORE = setOf(
        "st", "ave", "av", "blvd", "rd", "dr", "ln", "ct", "pl", "ter", "cir", "sq", "trl",
        "hwy", "pkwy", "fwy", "expy", "pt", "ft", "mt", "jr", "sr", "mr", "mrs", "ms", "no", "vs",
        "n", "s", "e", "w", "ne", "nw", "se", "sw",
        "street", "avenue", "boulevard", "road", "drive", "lane", "court", "place", "terrace",
        "circle", "square", "trail", "highway", "parkway", "freeway", "expressway", "way", "alley",
        "plaza", "path", "walk", "row", "loop", "crossing", "point", "bend", "pass",
        "north", "south", "east", "west", "northeast", "northwest", "southeast", "southwest",
        "saint", "mount", "junior", "senior",
    )
}
