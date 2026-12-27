package app.vela.core.safety

import app.vela.core.area.AreaNames
import app.vela.core.area.Continents

/**
 * The country a place reports for itself, from the end of its address ("Almaty 050000, Kazakhstan", "Toronto, ON L5P 1B2",
 * "Austin, TX 78701", "Dubai - United Arab Emirates"). Google separates the parts with a comma, a spaced dash (the Gulf and Brazil),
 * an Arabic or ideographic comma, or a new line; the last part that is not only a postal code or a plus code is the candidate.
 * This is the first answer for the Safety row: a place's own address beats any outline at its position,
 * which can only be right to the resolution of the data. A dropped pin or an address with no country returns null, and the
 * position lookup ([SafetyWorld.countryIsoAt]) answers instead.
 */
object SafetyPlaceCountry {
    private val ALIASES = mapOf(
        "hong kong" to "HK", "macau" to "MO", "macao" to "MO", "myanmar" to "MM", "burma" to "MM", "eswatini" to "SZ", "swaziland" to "SZ",
        "dr congo" to "CD", "drc" to "CD", "democratic republic of the congo" to "CD", "republic of the congo" to "CG",
        "congo kinshasa" to "CD", "congo brazzaville" to "CG", "palestine" to "PS", "kosovo" to "XK",
        // Territories Google writes under their own name. Northern Cyprus and the West Bank follow Google's own address for the place.
        "aland" to "AX", "aland islands" to "AX", "saint barthelemy" to "BL", "st barthelemy" to "BL", "saint barth" to "BL",
        "cocos islands" to "CC", "cocos keeling islands" to "CC", "federated states of micronesia" to "FM", "micronesia" to "FM",
        "saint martin" to "MF", "st martin" to "MF", "collectivity of saint martin" to "MF", "saint pierre and miquelon" to "PM",
        "pitcairn" to "PN", "pitcairn islands" to "PN", "saint helena" to "SH", "st helena" to "SH", "ascension island" to "SH",
        "tristan da cunha" to "SH", "saint helena ascension and tristan da cunha" to "SH", "svalbard" to "SJ", "jan mayen" to "SJ",
        "svalbard and jan mayen" to "SJ", "turks and caicos" to "TC", "turks and caicos islands" to "TC",
        "united states virgin islands" to "VI", "us virgin islands" to "VI", "u s virgin islands" to "VI", "virgin islands us" to "VI",
        "wallis and futuna" to "WF", "wallis and futuna islands" to "WF", "western sahara" to "EH",
        "northern cyprus" to "CY", "turkish republic of northern cyprus" to "CY", "west bank" to "PS", "gaza strip" to "PS", "gaza" to "PS",
        "state of palestine" to "PS", "palestinian territories" to "PS",
        // Abbreviations and local or alternate Latin-script names ("U.A.E." normalizes to "u a e").
        "uae" to "AE", "u a e" to "AE", "emirates" to "AE", "ksa" to "SA", "kingdom of saudi arabia" to "SA", "u s" to "US", "u s a" to "US",
        "u k" to "GB", "great britain" to "GB", "britain" to "GB", "republic of korea" to "KR", "korea" to "KR", "russian federation" to "RU",
        "viet nam" to "VN", "czech republic" to "CZ", "the netherlands" to "NL", "holland" to "NL", "the bahamas" to "BS", "the gambia" to "GM",
        "cabo verde" to "CV", "timor leste" to "TL", "east timor" to "TL", "brasil" to "BR", "deutschland" to "DE", "espana" to "ES",
        "italia" to "IT", "osterreich" to "AT", "schweiz" to "CH", "suisse" to "CH", "svizzera" to "CH", "belgique" to "BE", "belgie" to "BE",
        "nederland" to "NL", "polska" to "PL", "sverige" to "SE", "norge" to "NO", "suomi" to "FI", "danmark" to "DK", "hellas" to "GR",
        "rossiya" to "RU", "nippon" to "JP", "nihon" to "JP", "singapura" to "SG", "republica dominicana" to "DO", "ceska republika" to "CZ",
        "magyarorszag" to "HU", "misr" to "EG", "congo drc" to "CD", "congo dr" to "CD", "congo republic" to "CG", "myanmar burma" to "MM",
    )

    /** Country names in their own script, which [AreaNames.norm] cannot hold (it keeps only Latin letters and digits). */
    private val LOCAL_NAMES: Map<String, String> = mapOf(
        "\u0627\u0644\u0625\u0645\u0627\u0631\u0627\u062a \u0627\u0644\u0639\u0631\u0628\u064a\u0629 \u0627\u0644\u0645\u062a\u062d\u062f\u0629" to "AE",
        "\u0627\u0644\u0625\u0645\u0627\u0631\u0627\u062a" to "AE", "\u0627\u0644\u0627\u0645\u0627\u0631\u0627\u062a" to "AE",
        "\u0627\u0644\u0645\u0645\u0644\u0643\u0629 \u0627\u0644\u0639\u0631\u0628\u064a\u0629 \u0627\u0644\u0633\u0639\u0648\u062f\u064a\u0629" to "SA",
        "\u0627\u0644\u0633\u0639\u0648\u062f\u064a\u0629" to "SA", "\u0642\u0637\u0631" to "QA",
        "\u0627\u0644\u0643\u0648\u064a\u062a" to "KW", "\u0627\u0644\u0628\u062d\u0631\u064a\u0646" to "BH",
        "\u0633\u0644\u0637\u0646\u0629 \u0639\u0645\u0627\u0646" to "OM", "\u0645\u0635\u0631" to "EG",
        "\u0627\u0644\u0623\u0631\u062f\u0646" to "JO", "\u65e5\u672c" to "JP", "\u4e2d\u56fd" to "CN", "\u4e2d\u570b" to "CN",
        "\u9999\u6e2f" to "HK", "\u6fb3\u9580" to "MO", "\u6fb3\u95e8" to "MO", "\u53f0\u7063" to "TW", "\u53f0\u6e7e" to "TW",
        "\ub300\ud55c\ubbfc\uad6d" to "KR", "\ud55c\uad6d" to "KR", "\u65b0\u52a0\u5761" to "SG",
        "\u0420\u043e\u0441\u0441\u0438\u044f" to "RU", "\u0423\u043a\u0440\u0430\u0457\u043d\u0430" to "UA",
        "\u0e1b\u0e23\u0e30\u0e40\u0e17\u0e28\u0e44\u0e17\u0e22" to "TH", "\u092d\u093e\u0930\u0924" to "IN",
        "\u05d9\u05e9\u05e8\u05d0\u05dc" to "IL", "\u0395\u03bb\u03bb\u03ac\u03b4\u03b1" to "GR",
    )

    private val US_STATES = ("AL AK AZ AR CA CO CT DE DC FL GA HI ID IL IN IA KS KY LA ME MD MA MI MN MS MO MT NE NV NH NJ NM NY NC ND OH OK OR PA RI " +
        "SC SD TN TX UT VT VA WA WV WI WY").split(' ').toSet()
    private val CA_PROVINCES = "AB BC MB NB NL NS NT NU ON PE QC SK YT".split(' ').toSet()

    private val usTail = Regex("^([A-Z]{2})\\s+\\d{5}(-\\d{4})?$")
    private val caPostal = Regex("^(?:([A-Z]{2})\\s+)?[A-Z]\\d[A-Z]\\s?\\d[A-Z]\\d$")
    private val trailingPostal = Regex("[\\s\\d\\-]+$")
    private val partSeparators = Regex("[,\u060C\u3001\uFF0C\n\r]")
    private val dashSeparators = Regex("\\s[-\u2013\u2014]\\s")
    private val postalOnly = Regex("^[\\d\\s\\-]+$")
    private val plusCode = Regex("^[23456789CFGHJMPQRVWX]{2,8}\\+[23456789CFGHJMPQRVWX]{0,3}$", RegexOption.IGNORE_CASE)
    private val bracketed = Regex("\\(([^)]*)\\)")

    /** A part that carries no place name: a postal code of digits only, or an Open Location Code ("7HQQ56VJ+HJ"). */
    private fun codeOnly(part: String) = postalOnly.matches(part) || plusCode.matches(part)

    /**
     * The ISO 3166 code of the country the address ends in, or null when it names none. Parts are split on Google's separators and read
     * from the end; a part that is only a postal or plus code is skipped. The last real part is matched whole first ("Congo - Kinshasa"),
     * then by the text after its last spaced dash ("Dubai - United Arab Emirates", "Fortaleza - Ceara" gives none).
     */
    fun isoOf(address: String?): String? {
        val parts = address?.split(partSeparators)?.map { it.trim() }?.filter { it.isNotEmpty() } ?: return null
        val last = parts.lastOrNull { !codeOnly(it) } ?: return null
        isoOfPart(last)?.let { return it }
        val tail = last.split(dashSeparators).map { it.trim() }.filter { it.isNotEmpty() }
        if (tail.size < 2 || codeOnly(tail.last())) return null
        return isoOfPart(tail.last())
    }

    private fun isoOfPart(part: String): String? {
        LOCAL_NAMES[part.replace(trailingPostal, "").trim()]?.let { return it }
        usTail.matchEntire(part)?.let { if (it.groupValues[1] in US_STATES) return "US" }
        caPostal.matchEntire(part)?.let { m -> if (m.groupValues[1].isEmpty() || m.groupValues[1] in CA_PROVINCES) return "CA" }
        val name = part.replace(trailingPostal, "").trim().takeIf { it.isNotEmpty() } ?: return null
        // "Myanmar (Burma)", "Congo (DRC)": the whole text, then the text outside the brackets, then the text inside them.
        val inner = bracketed.find(name)?.groupValues?.get(1)?.trim()
        val outer = name.replace(bracketed, " ").trim()
        for (candidate in listOfNotNull(name, outer.takeIf { it.isNotEmpty() && it != name }, inner?.takeIf { it.isNotEmpty() })) {
            val n = AreaNames.norm(candidate)
            // "Georgia" ends as many American addresses as Georgian ones, and an address names a state by its code: no answer.
            if (n == "georgia") return null
            (ALIASES[n] ?: Continents.isoOf(candidate))?.let { return it }
        }
        return null
    }
}
