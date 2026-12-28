package app.vela.core.safety

import app.vela.core.area.AreaNames

/**
 * How a district row is NAMED on screen. The bundled borough rows carry the bare stem the source gave ("Jung" for Seoul's
 * Jung-gu, "Chuo" for Tokyo's Chuo-ku); a reader cannot tell that from a person or a street. This adds the administrative
 * word the way Google's English names the unit ("Jung District", "Shinjuku City", "1st arrondissement"). A name that
 * already carries an administrative word is left as it is, and a country with no rule keeps the name (Mexico City's
 * alcaldias and Sydney's councils are real place names: "Coyoacan", "Randwick").
 */
object AdminNames {
    /** Per country: the word Google's English adds, and the romanized suffix some sources leave on the stem ("-gu", "-ku"). */
    private class Rule(val word: String, val stem: Regex?)

    private val RULES: Map<String, Rule> = mapOf(
        "KR" to Rule("District", Regex("(?i)[-\\s]gu$")),
        "JP" to Rule("City", Regex("(?i)[-\\s]ku$")),
        "CN" to Rule("District", Regex("(?i)[-\\s]qu$")),
        "TW" to Rule("District", Regex("(?i)[-\\s]qu$")),
    )

    private val HAS_WORD = Regex(
        "(?i)\\b(district|city|ward|borough|arrondissement|municipality|council|county|region|prefecture|village|town)\\b",
    )
    private val ORDINAL_NAME = Regex("(?i)^(?:paris\\s+)?0*(\\d{1,2})\\s*(?:st|nd|rd|th|er|e|eme|\\u00e8me)?(?:\\s+arrondissement)?$")

    /** "1" -> "1st", "2" -> "2nd", "11" -> "11th", "22" -> "22nd". */
    fun ordinal(n: Int): String {
        val tens = n % 100
        val suffix = if (tens in 11..13) "th" else when (n % 10) { 1 -> "st"; 2 -> "nd"; 3 -> "rd"; else -> "th" }
        return "$n$suffix"
    }

    /** The on-screen name of the district [name] of country [iso2]. Blank in, blank out. */
    fun label(name: String, iso2: String): String {
        val n = name.trim()
        if (n.isEmpty()) return n
        val iso = iso2.uppercase()
        if (iso == "FR") ORDINAL_NAME.matchEntire(n)?.let { m ->
            val k = m.groupValues[1].toInt()
            if (k in 1..20) return "${ordinal(k)} arrondissement"
        }
        val rule = RULES[iso] ?: return n
        val stem = if (rule.stem != null) n.replace(rule.stem, "") else n
        if (HAS_WORD.containsMatchIn(stem)) return stem
        return "$stem ${rule.word}"
    }

    /** A sub-city unit named with its city ("Chelsea, New York") so a name shared with a famous city elsewhere is not read as that city; a unit that already holds the city name, or the reverse, is left as it is. */
    fun withCity(unit: String, city: String?): String {
        val u = unit.trim()
        val c = city?.trim().orEmpty()
        if (u.isEmpty() || c.isEmpty()) return u
        if (u.contains(c, ignoreCase = true) || c.contains(u, ignoreCase = true)) return u
        return "$u, $c"
    }

    /** True when two place names are one place: equal, or one is the other plus whole trailing words ("New York" / "New York City"). */
    fun sameName(a: String, b: String): Boolean {
        val x = AreaNames.norm(a)
        val y = AreaNames.norm(b)
        if (x.isEmpty() || y.isEmpty()) return false
        return x == y || x.startsWith("$y ") || y.startsWith("$x ")
    }

    /** World Bank style country names, as the bundled world table spells them, to the name a traveler uses. */
    private val COUNTRY_DISPLAY = mapOf(
        "egypt, arab rep." to "Egypt", "iran, islamic rep." to "Iran", "korea, rep." to "South Korea",
        "korea, dem. people's rep." to "North Korea", "russian federation" to "Russia", "venezuela, rb" to "Venezuela",
        "yemen, rep." to "Yemen", "congo, dem. rep." to "Democratic Republic of the Congo", "congo, rep." to "Republic of the Congo",
        "gambia, the" to "The Gambia", "bahamas, the" to "The Bahamas", "hong kong sar, china" to "Hong Kong",
        "macao sar, china" to "Macau", "syrian arab republic" to "Syria", "slovak republic" to "Slovakia",
        "kyrgyz republic" to "Kyrgyzstan", "lao pdr" to "Laos", "turkiye" to "Turkey", "micronesia, fed. sts." to "Micronesia",
        "brunei darussalam" to "Brunei", "cabo verde" to "Cape Verde", "czechia" to "Czechia", "viet nam" to "Vietnam",
        "st. kitts and nevis" to "Saint Kitts and Nevis", "st. lucia" to "Saint Lucia",
        "st. vincent and the grenadines" to "Saint Vincent and the Grenadines", "west bank and gaza" to "Palestine",
    )
    private val COMMA_SUFFIX = Regex("^(.+?),\\s*(?:Arab Rep\\.|Islamic Rep\\.|Rep\\.|RB|The|Dem\\. Rep\\.|Fed\\. Sts\\.|SAR, China)$")
    private val BEAT = Regex("(?i)^(?:police\\s+)?(beat|sector|post)\\s+([0-9]+[A-Za-z]?)$")

    /**
     * The on-screen name of an area from a source's raw string: a World Bank style country ("Egypt, Arab Rep." -> "Egypt") and a
     * police beat code ("Beat 6B" -> "<city> police beat 6B", or "Police beat 6B" when no city is known). Anything else is returned trimmed.
     */
    fun display(raw: String, cityName: String? = null): String = latinOr(displayRaw(raw, cityName), cityName)

    /** True when [s] holds a letter of a script other than Latin (Hangul, kana, Han, Cyrillic, Greek, Arabic, Thai, Devanagari ...). Accented Latin letters are Latin. */
    fun hasNonLatinLetter(s: String): Boolean = s.any {
        it.isLetter() && Character.UnicodeScript.of(it.code).let { sc ->
            sc != Character.UnicodeScript.LATIN && sc != Character.UnicodeScript.COMMON && sc != Character.UnicodeScript.INHERITED
        }
    }

    /** [name] when it is all Latin script, else [fallback] when that is, else blank: no safety area name reaches the screen in another script. */
    fun latinOr(name: String, fallback: String?): String =
        if (!hasNonLatinLetter(name)) name else fallback?.trim()?.takeIf { it.isNotEmpty() && !hasNonLatinLetter(it) }.orEmpty()

    private val MACRON = mapOf('ā' to 'a', 'ī' to 'i', 'ū' to 'u', 'ē' to 'e', 'ō' to 'o',
        'Ā' to 'A', 'Ī' to 'I', 'Ū' to 'U', 'Ē' to 'E', 'Ō' to 'O')

    /** A Japanese name from a geocoder in plain Hepburn: the macron of a long vowel dropped ("Taito" for "Taitō"). Only for a Japanese place: a macron is part of a Maori name. */
    fun plainHepburn(name: String): String = name.map { MACRON[it] ?: it }.joinToString("")

    private fun displayRaw(raw: String, cityName: String?): String {
        val n = raw.trim()
        if (n.isEmpty()) return n
        COUNTRY_DISPLAY[n.lowercase()]?.let { return it }
        if (n.equals("the surrounding area", ignoreCase = true)) return "Nearby"
        COMMA_SUFFIX.matchEntire(n)?.let { return it.groupValues[1] }
        BEAT.matchEntire(n)?.let { m ->
            val city = cityName?.trim().orEmpty()
            return (if (city.isEmpty()) "Police " else "$city police ") + m.groupValues[1].lowercase() + " " + m.groupValues[2]
        }
        // A layer id ("POLICE_BEATS") never reaches the screen as a name.
        return if ('_' in n) n.replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() } else n
    }
}
