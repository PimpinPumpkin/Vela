package app.vela.core.voice

import android.icu.text.Transliterator

/**
 * Romanize foreign-script names in a SPOKEN nav string so a Latin-script voice can actually say
 * them, the way Google reads "Turn onto Rehov Herzl" for an English driver in Israel (issue #184).
 *
 * The problem: nav guidance is generated in the app language (say English), but the road NAME comes
 * from the map in its local script (Hebrew "רחוב הרצל"). A single-language Piper/English voice has no
 * phonemes for those glyphs, so it drops the name entirely, exactly the words the driver needs.
 *
 * This transliterates only the runs a given voice CAN'T pronounce to Latin (ICU
 * "Any-Latin; Latin-ASCII"), leaving existing Latin text, its accents, digits and punctuation
 * untouched, so a French "Rue de Rivoli" or an English "5th Ave" is never mangled. It runs on the
 * spoken string ONLY; the on-screen banner keeps the real local-script name (that is what matches
 * the street sign).
 *
 * Scope: Latin is the universal fallback the way Google romanizes foreign signs for EVERY user, not
 * just Latin-script ones (user 2026-07-19: a Chinese driver in Israel would rather hear the streets
 * in Latin letters than have the Hebrew dropped). So a run is romanized whenever it is in a script
 * the SPEAKING voice can't read: a Hebrew run is romanized for an English, Russian or Chinese voice
 * alike; a Russian voice keeps Cyrillic (its own script) but still romanizes Hebrew. Only the voice's
 * OWN script is left in place. CJK ideographs and kana are the one exception, NEVER romanized by ICU
 * for any voice: ICU reads Han as Chinese pinyin ("明治通り" becomes "ming zhitongri", not "Meiji-dori"),
 * a confidently-wrong reading. A real Latin name from the dictionary (OpenStreetMap's name:en) still
 * replaces a CJK name for a reader of another script; an unmapped one is left in place.
 */
object SpokenScript {

    /** A voice language's own script (the one it pronounces natively, so we never romanize it). Any
     *  language not listed reads Latin, which is also the fallback ICU romanizes everything else into.
     *  Legacy "iw" kept alongside "he" for Hebrew, same as the status tables. */
    private val VOICE_SCRIPT: Map<String, Character.UnicodeScript> = mapOf(
        "he" to Character.UnicodeScript.HEBREW, "iw" to Character.UnicodeScript.HEBREW,
        "ar" to Character.UnicodeScript.ARABIC, "fa" to Character.UnicodeScript.ARABIC,
        "ur" to Character.UnicodeScript.ARABIC,
        "ru" to Character.UnicodeScript.CYRILLIC, "uk" to Character.UnicodeScript.CYRILLIC,
        "bg" to Character.UnicodeScript.CYRILLIC, "sr" to Character.UnicodeScript.CYRILLIC,
        "mk" to Character.UnicodeScript.CYRILLIC,
        "el" to Character.UnicodeScript.GREEK,
        "ka" to Character.UnicodeScript.GEORGIAN,
        "th" to Character.UnicodeScript.THAI,
        "hi" to Character.UnicodeScript.DEVANAGARI,
        "ko" to Character.UnicodeScript.HANGUL,
        // zh/ja read Han (kana is always left alone below), so their own script is HAN.
        "zh" to Character.UnicodeScript.HAN, "ja" to Character.UnicodeScript.HAN,
    )

    // Transliterator instances are not thread-safe; nav prompts fire ~once per maneuver on the main
    // thread, so a lazily-built, synchronized single instance is plenty (and avoids per-call setup).
    private val latinizer: Transliterator? by lazy {
        runCatching { Transliterator.getInstance("Any-Latin; Latin-ASCII") }.getOrNull()
    }

    /** Romanize the runs of [text] that the [voiceLang] voice can't pronounce. No-op (returns [text]
     *  unchanged) when every run is in the voice's own script or Latin, or if ICU is unavailable. */
    fun forVoice(text: String, voiceLang: String?): String {
        val scriptDone = romanizeGeorgian(romanizeGreek(text, voiceLang), voiceLang)
        val tl = latinizer ?: return scriptDone
        return forVoice(scriptDone, voiceLang) { run ->
            synchronized(tl) { runCatching { tl.transliterate(run) }.getOrDefault(run) }
        }
    }

    /** Romanize for speech using REAL romanized names from [dict] (local name -> Latin, e.g. the
     *  basemap's name:latin) where we have them, then ICU for any foreign run still left. The dict
     *  wins because it carries proper vowels ("Rehov Herzl") where rule-based ICU only has the
     *  consonant skeleton ("rhwb hrzl"). */
    fun forVoice(text: String, voiceLang: String?, dict: Map<String, String>): String =
        forVoice(applyDict(text, voiceLang, dict), voiceLang)

    /** Testable core of the dict path: the ICU fallback is injected as [romanize] (android.icu is
     *  JVM-stubbed in unit tests), so the dict-then-ICU precedence can be asserted. */
    internal fun forVoice(text: String, voiceLang: String?, dict: Map<String, String>, romanize: (String) -> String): String =
        forVoice(applyDict(text, voiceLang, dict), voiceLang, romanize)

    /** DISPLAY romanization for the banner/steps: swap known local names for their real Latin form
     *  from [dict], and transliterate remaining Greek (ELOT 743) and Georgian (National system) runs
     *  for readers who do not read those scripts, matching Google Maps. Bulgarian, Ukrainian and
     *  other scripts keep their local form when unmapped (no ICU fallback, so vowel-less skeletons
     *  never appear on a sign). */
    fun forDisplay(text: String, uiLang: String?, dict: Map<String, String>): String {
        val swapped = applyDict(text, uiLang, dict)
        return romanizeGeorgian(romanizeGreek(swapped, uiLang), uiLang)
    }

    /** [m] as a reader of [uiLang] sees it ([forDisplay] on its words): the instruction, the road,
     *  the instruction without the road and each name change's road. For a surface that builds its
     *  text from the step itself (the car's card, the picture-in-picture cards). The same
     *  instance when nothing changes. */
    fun forDisplay(m: app.vela.core.model.Maneuver, uiLang: String?, dict: Map<String, String>): app.vela.core.model.Maneuver {
        val instruction = forDisplay(m.instruction, uiLang, dict)
        val road = m.road?.let { forDisplay(it, uiLang, dict) }
        val noRoad = m.instructionNoRoad?.let { forDisplay(it, uiLang, dict) }
        var renamed = false
        val renames = m.renames.map { x ->
            val r = x.road?.let { forDisplay(it, uiLang, dict) }
            if (r == x.road) x else { renamed = true; x.copy(road = r) }
        }
        if (instruction == m.instruction && road == m.road && noRoad == m.instructionNoRoad && !renamed) return m
        return m.copy(instruction = instruction, road = road, instructionNoRoad = noRoad, renames = if (renamed) renames else m.renames)
    }

    /** [base] with [extra]'s entries on top, for a surface that holds the drive's route itself (the
     *  voice, the car): the map's dictionary and the route's own names ([app.vela.core.model.Route.roadNamesLatin]).
     *  [base] itself when [extra] adds nothing to it, so the phone's screen and these share one
     *  digest ([preparedFor]); else one map per pair of instances, kept until either changes. */
    class Merged {
        @Volatile private var last: Triple<Map<String, String>, Map<String, String>, Map<String, String>>? = null

        fun of(base: Map<String, String>, extra: Map<String, String>): Map<String, String> {
            if (extra.isEmpty()) return base
            if (base.isEmpty()) return extra
            last?.let { (b, e, out) -> if (b === base && e === extra) return out }
            val out = if (extra.all { (k, v) -> base[k] == v }) base else base + extra
            last = Triple(base, extra, out)
            return out
        }
    }

    /** Replace each local name in [text] with its [dict] Latin form, but only names in a script that
     *  [lang] can't read (so a Hebrew UI/voice keeps Hebrew). Longest names first so an overlapping
     *  shorter name can't pre-empt a longer one. */
    private fun applyDict(text: String, lang: String?, dict: Map<String, String>): String {
        if (dict.isEmpty()) return text
        val code = lang?.lowercase()?.substringBefore('-')?.substringBefore('_')
        val voiceScript = VOICE_SCRIPT[code] ?: Character.UnicodeScript.LATIN
        // Nothing can match unless the text itself carries a script this reader can't read: every
        // entry that survives [preparedFor] contains such a character. So a plain-English
        // instruction leaves here in O(length). It used to sort the WHOLE road-name table and scan
        // every entry on every call, and the nav banner calls this twice per GPS fix on the main
        // thread: with a downloaded region's names loaded that was ~60 ms once a second, four
        // dropped frames and a visible lurch of the puck (the "jitter" of issue #251, 2026-09-03).
        if (text.none { unreadable(it, voiceScript) }) return text
        var s = text
        for ((local, latin) in preparedFor(dict, voiceScript)) {
            if (s.contains(local)) s = s.replace(local, latin)
        }
        return s
    }

    /** Whether a line for the [voiceLang] voice is worth holding for [dict] to fill: it has a
     *  letter that voice cannot read (neither its own script nor Latin) and no name in [dict]
     *  covers it yet. The drive's opener waits on this ([VoiceGuide.speakOpener]). */
    fun waitsForLatin(text: String, voiceLang: String?, dict: Map<String, String>): Boolean {
        val code = voiceLang?.lowercase()?.substringBefore('-')?.substringBefore('_')
        val voiceScript = VOICE_SCRIPT[code] ?: Character.UnicodeScript.LATIN
        if (text.none { unreadable(it, voiceScript) }) return false
        return dict.keys.none { it.isNotEmpty() && text.contains(it) }
    }

    /** [dict] digested for [applyDict]: only the entries that can ever match for a reader of
     *  [script] (a local name in a script it can't read, with a real, different Latin form),
     *  longest first. Keyed by the dict INSTANCE: the road-name map is replaced wholesale when it
     *  changes and never mutated in place, so identity is both cheap and exact. Four slots: the
     *  phone's banner (UI language), the voice (voice language), the car and the route preview can
     *  each hold their own instance or script. */
    private class Prepared(val dict: Map<String, String>, val script: Character.UnicodeScript, val entries: List<Pair<String, String>>)
    private val prepared = arrayOfNulls<Prepared>(4)

    private fun preparedFor(dict: Map<String, String>, script: Character.UnicodeScript): List<Pair<String, String>> {
        synchronized(prepared) {
            prepared.firstOrNull { it != null && it.dict === dict && it.script == script }?.let { return it.entries }
        }
        val entries = dict.entries.asSequence()
            .filter { (local, latin) ->
                local.isNotBlank() && latin.isNotBlank() && local != latin && local.any { unreadable(it, script) }
            }
            .sortedByDescending { it.key.length }
            .map { it.key to it.value }
            .toList()
        synchronized(prepared) {
            for (i in prepared.lastIndex downTo 1) prepared[i] = prepared[i - 1]
            prepared[0] = Prepared(dict, script, entries)
        }
        return entries
    }

    /** Testable core: the ICU call is injected as [romanize] so the run-splitting, voice gating and
     *  CJK/Latin preservation can be unit-tested on the JVM (android.icu is unavailable there). */
    internal fun forVoice(text: String, voiceLang: String?, romanize: (String) -> String): String {
        val lang = voiceLang?.lowercase()?.substringBefore('-')?.substringBefore('_')
        val voiceScript = VOICE_SCRIPT[lang] ?: Character.UnicodeScript.LATIN
        if (text.none { needsRomanizing(it, voiceScript) }) return text

        val out = StringBuilder(text.length)
        var i = 0
        val n = text.length
        while (i < n) {
            if (needsRomanizing(text[i], voiceScript)) {
                val start = i
                // A run takes in the marks inside its words: a Devanagari vowel sign, a Thai tone
                // mark or a Hebrew point is not a letter, and a run cut at one handed ICU each
                // consonant alone and left the mark in the spoken text.
                while (i < n && (needsRomanizing(text[i], voiceScript) || joinsRun(text[i]))) i++
                out.append(romanize(text.substring(start, i)))
            } else {
                out.append(text[i])
                i++
            }
        }
        return out.toString()
    }

    /** A combining mark, or a zero-width joiner or non-joiner, which belongs to the word around it. */
    private fun joinsRun(c: Char): Boolean = when (Character.getType(c)) {
        Character.NON_SPACING_MARK.toInt(), Character.COMBINING_SPACING_MARK.toInt(), Character.ENCLOSING_MARK.toInt() -> true
        else -> c == '\u200C' || c == '\u200D'
    }

    /** A letter a reader of [script] can't read, for the dictionary swap: neither the reader's own
     *  script nor Latin. Unlike [needsRomanizing], CJK counts, since a real Latin name from the
     *  dictionary is right for it where an ICU guess is not. A Han reader (zh, ja) reads kana too. */
    private fun unreadable(c: Char, script: Character.UnicodeScript): Boolean {
        if (!Character.isLetter(c)) return false
        val s = Character.UnicodeScript.of(c.code)
        if (s == script) return false
        return when (s) {
            Character.UnicodeScript.LATIN,
            Character.UnicodeScript.COMMON,
            Character.UnicodeScript.INHERITED,
            -> false
            Character.UnicodeScript.HIRAGANA,
            Character.UnicodeScript.KATAKANA,
            -> script != Character.UnicodeScript.HAN
            else -> true
        }
    }

    /** A letter the [voiceScript] voice can't pronounce and ICU can romanize well: its script is
     *  neither the voice's own, nor Latin, nor a CJK ideograph/kana (those ICU mis-reads as pinyin,
     *  so they are left to a native CJK voice regardless of who is speaking; see the class note). */
    private fun needsRomanizing(c: Char, voiceScript: Character.UnicodeScript): Boolean {
        if (!Character.isLetter(c)) return false
        val script = Character.UnicodeScript.of(c.code)
        if (script == voiceScript) return false // the voice reads its own script natively
        return when (script) {
            Character.UnicodeScript.LATIN,
            Character.UnicodeScript.COMMON,
            Character.UnicodeScript.INHERITED,
            Character.UnicodeScript.HAN,
            Character.UnicodeScript.HIRAGANA,
            Character.UnicodeScript.KATAKANA,
            -> false
            else -> true
        }
    }

    private fun scriptOf(lang: String?): Character.UnicodeScript {
        val code = lang?.lowercase()?.substringBefore('-')?.substringBefore('_')
        return VOICE_SCRIPT[code] ?: Character.UnicodeScript.LATIN
    }

    /** ELOT 743 Greek-to-Latin transliteration for readers whose UI language does not use Greek. */
    private fun romanizeGreek(text: String, lang: String?): String {
        if (scriptOf(lang) == Character.UnicodeScript.GREEK) return text
        if (text.none { isGreekLetter(it) }) return text
        val out = StringBuilder(text.length + 8)
        var i = 0
        val n = text.length
        while (i < n) {
            if (!isGreekLetter(text[i])) {
                out.append(text[i++])
                continue
            }
            val start = i
            while (i < n && isGreekLetter(text[i])) i++
            out.append(greekWordToLatin(text.substring(start, i)))
        }
        return out.toString()
    }

    private fun isGreekLetter(c: Char): Boolean =
        Character.isLetter(c) && Character.UnicodeScript.of(c.code) == Character.UnicodeScript.GREEK

    /** Base lowercase monotonic Greek letter for any monotonic or polytonic Greek char, and whether it carries dialytika. */
    private fun normGreek(c: Char): Pair<Char, Boolean> {
        val nfd = java.text.Normalizer.normalize(c.toString(), java.text.Normalizer.Form.NFD)
        var base = c.lowercaseChar()
        var dial = false
        for (ch in nfd) {
            if (ch == '\u0308') dial = true
            else if (Character.isLetter(ch)) base = ch.lowercaseChar()
        }
        if (base == 'ς') base = 'σ'
        return base to dial
    }

    private val GREEK_UNVOICED = setOf('θ', 'κ', 'ξ', 'π', 'σ', 'τ', 'φ', 'χ', 'ψ')

    private fun greekWordToLatin(word: String): String {
        val allUpper = word.length > 1 && word.all { it.isUpperCase() }
        val normed = Array(word.length) { normGreek(word[it]) }
        val out = StringBuilder(word.length + 4)
        var i = 0
        val n = word.length
        fun emit(s: String, upper: Boolean) {
            if (allUpper) out.append(s.uppercase())
            else if (upper && s.isNotEmpty()) out.append(s[0].uppercaseChar()).append(s.substring(1))
            else out.append(s)
        }
        while (i < n) {
            val c0 = word[i]
            val upper = c0.isUpperCase()
            val a = normed[i].first
            val b = if (i + 1 < n) normed[i + 1].first else '\u0000'
            val bDial = i + 1 < n && normed[i + 1].second
            val next = if (i + 2 < n) normed[i + 2].first else '\u0000'
            val unvoicedAfter = i + 2 >= n || next in GREEK_UNVOICED
            val pair: String? = if (b == '\u0000' || bDial) null else when {
                a == 'α' && b == 'ι' -> "ai"
                a == 'ε' && b == 'ι' -> "ei"
                a == 'ο' && b == 'ι' -> "oi"
                a == 'ο' && b == 'υ' -> "ou"
                a == 'υ' && b == 'ι' -> "yi"
                a == 'α' && b == 'υ' -> if (unvoicedAfter) "af" else "av"
                a == 'ε' && b == 'υ' -> if (unvoicedAfter) "ef" else "ev"
                a == 'η' && b == 'υ' -> if (unvoicedAfter) "if" else "iv"
                a == 'μ' && b == 'π' -> if (i == 0 || i + 2 == n) "b" else "mp"
                a == 'ν' && b == 'τ' -> "nt"
                a == 'γ' && b == 'κ' -> "gk"
                a == 'γ' && b == 'γ' -> "ng"
                a == 'γ' && b == 'ξ' -> "nx"
                a == 'γ' && b == 'χ' -> "nch"
                else -> null
            }
            if (pair != null) {
                emit(pair, upper)
                i += 2
                continue
            }
            val single = when (a) {
                'α' -> "a"; 'β' -> "v"; 'γ' -> "g"; 'δ' -> "d"; 'ε' -> "e"
                'ζ' -> "z"; 'η' -> "i"; 'θ' -> "th"; 'ι' -> "i"; 'κ' -> "k"
                'λ' -> "l"; 'μ' -> "m"; 'ν' -> "n"; 'ξ' -> "x"; 'ο' -> "o"
                'π' -> "p"; 'ρ' -> "r"; 'σ' -> "s"; 'τ' -> "t"; 'υ' -> "y"
                'φ' -> "f"; 'χ' -> "ch"; 'ψ' -> "ps"; 'ω' -> "o"
                else -> c0.toString()
            }
            emit(single, upper)
            i++
        }
        return out.toString()
    }

    /** Georgian (National romanization system) to Latin for readers whose language does not use Georgian.
     *  Matches Google Maps, which writes Tbilisi street names in Latin while keeping Bulgarian and Ukrainian
     *  in native Cyrillic. Mkhedruli is unicameral, so each word is title-cased (Mtavruli words stay ALL CAPS). */
    private fun romanizeGeorgian(text: String, lang: String?): String {
        if (scriptOf(lang) == Character.UnicodeScript.GEORGIAN) return text
        if (text.none { isGeorgianLetter(it) }) return text
        val out = StringBuilder(text.length + 8)
        var i = 0
        val n = text.length
        while (i < n) {
            if (!isGeorgianLetter(text[i])) {
                out.append(text[i++])
                continue
            }
            val start = i
            while (i < n && isGeorgianLetter(text[i])) i++
            out.append(georgianWordToLatin(text.substring(start, i)))
        }
        return out.toString()
    }

    private fun isGeorgianLetter(c: Char): Boolean =
        Character.isLetter(c) && Character.UnicodeScript.of(c.code) == Character.UnicodeScript.GEORGIAN

    private fun georgianWordToLatin(word: String): String {
        val allCaps = word.length > 1 && word.all { it.code in 0x1C90..0x1CBF }
        val out = StringBuilder(word.length + 4)
        for (i in word.indices) {
            val raw = word[i]
            val c = if (raw.code in 0x1C90..0x1CBF) (raw.code - 0x1C90 + 0x10D0).toChar() else raw
            val mapped = when (c) {
                'ა' -> "a"; 'ბ' -> "b"; 'გ' -> "g"; 'დ' -> "d"; 'ე' -> "e"
                'ვ' -> "v"; 'ზ' -> "z"; 'თ' -> "t"; 'ი' -> "i"; 'კ' -> "k"
                'ლ' -> "l"; 'მ' -> "m"; 'ნ' -> "n"; 'ო' -> "o"; 'პ' -> "p"
                'ჟ' -> "zh"; 'რ' -> "r"; 'ს' -> "s"; 'ტ' -> "t"; 'უ' -> "u"
                'ფ' -> "p"; 'ქ' -> "k"; 'ღ' -> "gh"; 'ყ' -> "q"; 'შ' -> "sh"
                'ჩ' -> "ch"; 'ც' -> "ts"; 'ძ' -> "dz"; 'წ' -> "ts"; 'ჭ' -> "ch"
                'ხ' -> "kh"; 'ჯ' -> "j"; 'ჰ' -> "h"
                else -> raw.toString()
            }
            if (allCaps) out.append(mapped.uppercase())
            else if (i == 0 && mapped.isNotEmpty()) out.append(mapped[0].uppercaseChar()).append(mapped.substring(1))
            else out.append(mapped)
        }
        return out.toString()
    }
}
