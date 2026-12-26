package app.vela.core.currency

import app.vela.core.hotel.PriceCurrency
import java.util.Currency

/** One price, two sizes ("12/14") or a range ("12-15") found in a line: [start, end) covers the figures and their currency mark. */
data class PriceMatch(val start: Int, val end: Int, val amounts: List<Double>, val currency: String, val joiner: String)

data class LinePrices(val line: Int, val matches: List<PriceMatch>)

/**
 * Finds prices in the ORIGINAL text of a photo's lines (menus, price boards). Pure; the rules and the failures they prevent:
 * a figure with a currency mark is a price unless it reads as a time, a weight or volume, a count, a percentage, a year, a phone number
 * or part of an address; a figure with no mark is a price only when at least [MIN_BARE_LOOKALIKES] lines end in a figure of the same
 * form (a lone number on a sign is a room, a street or a year, and converting it would be wrong far more often than right); the source
 * currency is the mark's, and an ambiguous mark or a bare figure takes the place's country's currency (no country, no conversion).
 */
object PriceDetector {
    const val MIN_BARE_LOOKALIKES = 3

    private class Piece(val start: Int, val end: Int, val text: String)
    private class Num(val value: Double, val form: String, val decimal: Char?)
    private class MarkHit(val mark: String, val start: Int, val end: Int)
    private class Cand(
        val line: Int, val start: Int, val end: Int, val values: List<Double>, val joiner: String,
        val currency: String?, val family: String, val bare: Boolean, val atEnd: Boolean,
    )

    private val RUN = Regex("""\d[\d.,'’    ]*\d|\d""")
    private val WS = Regex("""[^\s   ]+""")
    private val HEAD = Regex("""\d{1,3}""")
    private val GROUP = Regex("""\d{3}(?:[.,]\d{1,2})?""")
    private val SHORTHAND = Regex("""(?<![\d.,])(\d{1,3})[.,](\d)\s?(?:천원|원|won)(?!\p{L})""", RegexOption.IGNORE_CASE)
    private val STRONG =Regex("""^[.,]\s?[-\u2013\u2014](?!\d)""")
    private val UNIT = Regex(
        """^\s?(?:%|°|(?:kg|g|gr|mg|ml|cl|dl|l|lt|ltr|oz|lb|lbs|cm|mm|m|km|kcal|cal|kj|pcs|pc|pz|pieces|stk|stück|st|pers|ppl|persons|people|min|mins|h|hr|hrs|uhr|am|pm)(?!\p{L})|[x×](?!\p{L}))""",
        RegexOption.IGNORE_CASE,
    )
    private val PHONE = Regex(
        """(?i)(\btel\b|\bphone\b|\bfax\b|\btél\b|\btelefon\b|\bcall\b|☎|\+\d|\(\d{2,4}\)|\b\d{3}[-. ]\d{4}\b|\b\d{2,4}-\d{2,4}-\d{2,4}\b)""",
    )
    private val ADDRESS = Regex(
        """(?i)(\b\d+[a-z]?\s+(?:[\p{L}.']+\s+){0,2}(?:st|street|ave|avenue|rd|road|blvd|boulevard|ln|lane|dr|drive|way|ct|court|hwy|pkwy)\b""" +
            """|\b(?:via|calle|rue|avenida|av|platz|plaza|piazza|strasse|straße|str|weg|allee|corso|carrer|rua)\.?\s+[\p{L}.']+(?:\s+[\p{L}.']+)?\s+\d+""" +
            """|\b(?:suite|ste|unit|apt|floor|zip|cp|plz)\.?\s*#?\d|\b\d{5}(?:-\d{4})?\s+\p{Lu}\p{L}+)""",
    )
    private val BLACK = setOf(
        "room", "table", "no", "nr", "num", "number", "nº", "n°", "route", "rt", "hwy", "highway", "gate", "bus", "line", "floor",
        "level", "ch", "chapter", "page", "pg", "p", "pp", "vol", "seat", "row", "unit", "apt", "suite", "bay", "platform", "track", "lane",
        "stop", "exit", "tel", "phone", "fax", "zimmer", "mesa",
    )

    // Marks that name one currency; a mark that several currencies share is in AMBIG with the currencies it may mean.
    private val UNAMBIG: Map<String, String> = mapOf(
        "€" to "EUR", "CHF" to "CHF", "Fr" to "CHF", "SFr" to "CHF", "sFr" to "CHF", "zł" to "PLN", "Kč" to "CZK", "Ft" to "HUF",
        "lei" to "RON", "₺" to "TRY", "TL" to "TRY", "₽" to "RUB", "руб" to "RUB", "₴" to "UAH", "₪" to "ILS",
        "₩" to "KRW", "원" to "KRW", "฿" to "THB", "₫" to "VND", "₱" to "PHP", "₹" to "INR", "円" to "JPY",
        "元" to "CNY", "圆" to "CNY", "圓" to "CNY", "RMB" to "CNY", "R$" to "BRL", "US$" to "USD", "CA$" to "CAD", "C$" to "CAD", "A$" to "AUD", "AU$" to "AUD",
        "NZ$" to "NZD", "HK$" to "HKD", "S$" to "SGD", "MX$" to "MXN", "NT$" to "TWD", "NTD" to "TWD", "Rp" to "IDR", "RM" to "MYR", "dh" to "AED",
        "лв" to "BGN", "Kc" to "CZK",
    )
    private val YUAN_CHARS = setOf("元", "圆", "圓")
    // Unit characters written right after a figure, with anything (a full-width bracket, "(tax incl.)") glued behind them.
    private val CJK_UNITS = setOf('円', '元', '圆', '圓', '원')
    private val WORDS: Map<String, String> = mapOf("euro" to "EUR", "euros" to "EUR", "eur" to "EUR", "yen" to "JPY")
    private val DOLLAR = setOf("USD", "CAD", "AUD", "NZD", "MXN", "SGD", "HKD", "TWD", "ARS", "CLP", "COP", "UYU")
    private val AMBIG: Map<String, Set<String>> = mapOf(
        "$" to DOLLAR, "¥" to setOf("JPY", "CNY"), "￥" to setOf("JPY", "CNY"),
        "£" to setOf("GBP", "EGP", "LBP", "SYP", "GIP"), "kr" to setOf("SEK", "NOK", "DKK", "ISK"), "Kr" to setOf("SEK", "NOK", "DKK", "ISK"),
        "Rs" to setOf("INR", "PKR", "LKR", "NPR", "MUR"), "₨" to setOf("INR", "PKR", "LKR", "NPR", "MUR"),
    )
    // Three-letter capitals that are ISO codes and also ordinary words on a sign.
    private val NOT_A_CODE = setOf("ALL", "TOP", "PEN", "TRY", "SOS", "MOP", "CUP", "LAK", "BAM")

    private fun isoCode(m: String): Boolean = m.length == 3 && m.all { it in 'A'..'Z' } && m !in NOT_A_CODE &&
        runCatching { Currency.getInstance(m) }.isSuccess

    private fun known(m: String): Boolean = m in UNAMBIG || m in AMBIG || isoCode(m) || m.lowercase() in WORDS

    /** The currency a mark means in a place of [country]; null for an ambiguous mark the place's currency does not explain. */
    private fun resolve(mark: String?, country: String?): String? = when {
        mark == null -> CountryCurrency.of(country)
        // The yuan character is also the Taiwan, Hong Kong and Macau dollar's: the place's country decides, else the yuan.
        mark in YUAN_CHARS -> when (country?.trim()?.uppercase()) { "TW" -> "TWD"; "HK" -> "HKD"; "MO" -> "MOP"; else -> "CNY" }
        mark in UNAMBIG -> UNAMBIG[mark]
        mark.lowercase() in WORDS -> WORDS[mark.lowercase()]
        mark in AMBIG -> CountryCurrency.of(country)?.takeIf { it in AMBIG.getValue(mark) }
        isoCode(mark) -> mark
        else -> null
    }

    /** Full-width digits and separators read as their ASCII forms; one char for one char, so every offset still fits the caller's text. */
    private fun halfWidth(s: String): String =
        if (s.none { it.code >= 0x600 && (it.isDigit() || it in "，．＄٫٬") }) s
        else String(CharArray(s.length) { i ->
            when (val c = s[i]) {
                in '０'..'９' -> '0' + (c - '０')
                '，', '٬' -> ','
                '．', '٫' -> '.'
                '＄' -> '$'
                // Arabic, Persian, Hindi, Thai digits too: a figure left in them has no number value and threw.
                else -> if (c.code >= 0x600 && c.isDigit()) '0' + Character.digit(c, 10) else c
            }
        })

    fun detect(rawLines: List<String>, country: String?, language: String? = null): List<LinePrices> {
        val lines = rawLines.map { halfWidth(it) }
        val where = country?.takeIf { it.isNotBlank() } ?: CountryCurrency.countryOfLanguage(language)
        val countryDigits = CountryCurrency.of(where)?.let { runCatching { Currency.getInstance(it).defaultFractionDigits }.getOrNull() }
        val pieces = lines.map { split(it) }
        // The decimal mark the photo writes its cents with: the other numbers decide what "1,200" or "1.200" means.
        val votes = HashMap<Char, Int>()
        for (ps in pieces) for (p in ps) parseNum(p.text, null, false)?.decimal?.let { votes[it] = (votes[it] ?: 0) + 1 }
        val dominant = votes.entries.sortedByDescending { it.value }.let { s -> if (s.isEmpty() || (s.size > 1 && s[0].value == s[1].value)) null else s[0].key }
        val cands = ArrayList<Cand>()
        for ((li, text) in lines.withIndex()) {
            val plain = PHONE.containsMatchIn(text) || ADDRESS.containsMatchIn(text)
            val ps = pieces[li]
            var i = 0
            while (i < ps.size) {
                var j = i
                while (j + 1 < ps.size && joinOf(text, ps[j], ps[j + 1]) != null) j++
                val n = j - i + 1
                fun add(sub: List<Piece>) { candidate(li, text, sub, plain, where, countryDigits, dominant)?.let { cands += it } }
                if (n == 1) add(ps.subList(i, i + 1))
                else if (n == 2) {
                    val before = cands.size
                    add(ps.subList(i, i + 2))
                    // A dash that does not make a range ("Menu 1 - 12.50") leaves two single figures; a slash never does (dates), except
                    // a price per quantity ("NT$360/20 pcs", "€5/100 g"), where the figure before the slash is the price.
                    val joint = if (cands.size == before) joinOf(text, ps[i], ps[i + 1]) else null
                    if (joint == "-") { add(ps.subList(i, i + 1)); add(ps.subList(i + 1, i + 2)) }
                    else if (joint == "/" && UNIT.containsMatchIn(text.substring(ps[i + 1].end))) add(ps.subList(i, i + 1))
                }
                i = j + 1
            }
        }
        // Bare figures count only in a form at least MIN_BARE_LOOKALIKES lines share, and a run of 1, 2, 3 is numbering, not prices.
        // When a photo already carries >= MIN_BARE_LOOKALIKES explicitly marked prices (e.g. ¥1,950 or 6,00 €), skip bare integers
        // so combo numbers ("Select 5"), bill denominations ("5000") and registration IDs ("RCS 45 4747") are not converted.
        val markedLines = cands.filter { !it.bare && it.currency != null }.map { it.line }.distinct().size
        val accepted = HashSet<String>()
        for ((fam, group) in cands.filter { it.bare && it.atEnd }.groupBy { it.family }) {
            if (fam == "I" && markedLines >= MIN_BARE_LOOKALIKES) continue
            val lineCount = group.map { it.line }.distinct().size
            if (lineCount < MIN_BARE_LOOKALIKES) continue
            if (fam == "I") {
                val vals = group.map { it.values[0] }.distinct().sorted()
                if (vals.size < 2 || (vals.size >= 3 && vals.zipWithNext().all { it.second - it.first == 1.0 })) continue
            }
            accepted += fam
        }
        val out = LinkedHashMap<Int, MutableList<PriceMatch>>()
        for (c in cands) {
            val cur = c.currency ?: continue
            if (c.bare && !(c.atEnd && c.family in accepted)) continue
            out.getOrPut(c.line) { ArrayList() } += PriceMatch(c.start, c.end, c.values, cur, c.joiner)
        }
        addThousandsShorthand(lines, out)
        return out.entries.sortedBy { it.key }.map { (line, ms) ->
            // "12,50 € 14,00 €": a mark belongs to one figure, so a span never starts inside the one before it.
            var prevEnd = 0
            LinePrices(line, ms.sortedBy { it.start }.mapNotNull { m ->
                val st = maxOf(m.start, prevEnd)
                prevEnd = m.end
                if (st < m.end) m.copy(start = st) else null
            })
        }
    }

    /**
     * Korean shorthand "13.9 won" / "6.9원" / "13.9천원": a figure under 1,000 with exactly one decimal and a won word, meaning thousands
     * (13,900 won). Read only when the photo already holds at least one other won price and every one of them is 1,000 or more, so a
     * board that really prices things under 1,000 won, or a photo with no won price, is left alone (English "won" is a verb).
     */
    private fun addThousandsShorthand(lines: List<String>, out: MutableMap<Int, MutableList<PriceMatch>>) {
        val found = lines.withIndex().flatMap { (li, text) -> SHORTHAND.findAll(text).map { li to it }.toList() }
        if (found.isEmpty()) return
        fun overlaps(li: Int, hit: MatchResult, m: PriceMatch) = li >= 0 && m.start < hit.range.last + 1 && hit.range.first < m.end
        // "6.9원" also reads as a literal 6.9 won price; those literal reads are not evidence about the photo's price level.
        val others = out.entries.flatMap { (li, ms) -> ms.filter { m -> m.currency == "KRW" && found.none { (l, hit) -> l == li && overlaps(l, hit, m) } } }
        if (others.isEmpty() || others.any { m -> m.amounts.any { it < 1000.0 } }) return
        for ((li, hit) in found) {
            val clash = out[li].orEmpty().filter { overlaps(li, hit, it) }
            if (clash.any { it.currency != "KRW" }) continue
            val list = out.getOrPut(li) { ArrayList() }
            list.removeAll(clash.toSet())
            val whole = hit.groupValues[1].toInt()
            val tenth = hit.groupValues[2].toInt()
            list += PriceMatch(hit.range.first, hit.range.last + 1, listOf(whole * 1000.0 + tenth * 100.0), "KRW", "")
        }
    }

    /** The figures of a line: runs of digits with their separators, a thousands group written with spaces kept whole. */
    private fun split(text: String): List<Piece> {
        val out = ArrayList<Piece>()
        for (m in RUN.findAll(text)) {
            val run = m.value
            if (run.none { it.isWhitespace() || it == ' ' || it == ' ' || it == ' ' }) { out += Piece(m.range.first, m.range.last + 1, run); continue }
            val parts = WS.findAll(run).toList()
            var i = 0
            while (i < parts.size) {
                var j = i
                if (HEAD.matches(parts[i].value)) {
                    while (j + 1 < parts.size && GROUP.matches(parts[j + 1].value) && !parts[j].value.any { it == '.' || it == ',' }) j++
                }
                val a = parts[i].range.first
                var b = parts[j].range.last + 1
                while (b > a + 1 && run[b - 1] in ".,'’") b--
                out += Piece(m.range.first + a, m.range.first + b, run.substring(a, b))
                i = j + 1
            }
        }
        return out
    }

    private fun joinOf(text: String, a: Piece, b: Piece): String? {
        val gap = text.substring(a.end, b.start)
        val t = gap.trim()
        return if (gap.length <= 3 && (t == "/" || t == "-" || t == "–" || t == "~")) (if (t == "/") "/" else "-") else null
    }

    private fun groupsOk(s: String, sep: Char): Boolean {
        val parts = s.split(sep)
        return parts.size >= 2 && parts[0].length in 1..3 && parts.drop(1).all { it.length == 3 }
    }

    private fun parseNum(raw: String, dominant: Char?, threeDecimals: Boolean, noMinor: Boolean = false): Num? {
        val s = raw.filter { !it.isWhitespace() && it != ' ' && it != ' ' && it != ' ' && it != '\'' && it != '’' }
        if (s.isEmpty() || s.count { it.isDigit() } > 8) return null
        val dots = s.count { it == '.' }
        val commas = s.count { it == ',' }
        if (dots == 0 && commas == 0) return s.toDoubleOrNull()?.let { Num(it, "I", null) }
        if (dots > 0 && commas > 0) {
            val dec = if (s.lastIndexOf('.') > s.lastIndexOf(',')) '.' else ','
            val thou = if (dec == '.') ',' else '.'
            val head = s.substringBeforeLast(dec)
            val tail = s.substringAfterLast(dec)
            if (tail.length !in 1..3 || (tail.length == 3 && !threeDecimals) || head.contains(dec) || !groupsOk(head, thou)) return null
            return Num((head.replace(thou.toString(), "") + "." + tail).toDouble(), "D$dec", dec)
        }
        val sep = if (dots > 0) '.' else ','
        if (maxOf(dots, commas) >= 2) return if (groupsOk(s, sep)) Num(s.replace(sep.toString(), "").toDouble(), "T$sep", null) else null
        val head = s.substringBefore(sep)
        val tail = s.substringAfter(sep)
        return when (tail.length) {
            1, 2 -> Num("$head.$tail".toDouble(), "D$sep", sep)
            3 -> when {
                // A currency with no minor unit (won, yen, dong, rupiah, forint) never writes three decimals: "23.900" is 23,900
                // even when the photo's other figures ("13.9") use the same mark for decimals.
                noMinor && head != "0" && head.length in 1..3 -> Num((head + tail).toDouble(), "T$sep", null)
                sep == dominant || head == "0" -> if (threeDecimals) Num("$head.$tail".toDouble(), "D$sep", sep) else null
                head.length in 1..3 -> Num((head + tail).toDouble(), "T$sep", null)
                else -> null
            }
            else -> null
        }
    }

    private fun markAround(text: String, start: Int, end: Int, figures: String): MarkHit? {
        var j = start
        if (j > 0 && text[j - 1].isWhitespace()) j--
        val tokB = text.substring(0, j).takeLastWhile { !it.isWhitespace() }.trimStart('(', '[', '-', ':', '*', '•', '·', '"')
        // A mark right after another figure ("12,50 € 14,00 €") is that figure's own, not this one's prefix. A mark glued to this
        // figure ("Combo 1 $12.50", "$8.50 $12.00") is its prefix whatever precedes it.
        val afterFigure = j < start && text.substring(0, j - tokB.length).trimEnd().lastOrNull()?.isDigit() == true
        if (tokB.isNotEmpty() && tokB.length <= 5 && !afterFigure) {
            val m = if (tokB.lowercase() in WORDS) tokB else if (tokB.length <= 4) PriceCurrency.of(tokB + (if (j < start) " " else "") + figures) else null
            val mark = m?.takeIf { known(it) }
            if (mark != null) return MarkHit(mark, j - tokB.length, start)
        }
        var k = end
        if (k < text.length && text[k].isWhitespace()) k++
        // "1,680円(税込)" and "680円（税込）": the unit character is the mark whatever is glued behind it, unless a letter follows
        // (元気, 円満 are words).
        text.getOrNull(k)?.takeIf { it in CJK_UNITS && text.getOrNull(k + 1)?.isLetter() != true }?.let { return MarkHit(it.toString(), end, k + 1) }
        val tokA = text.substring(k).takeWhile { !it.isWhitespace() }.trimEnd('.', ',', ';', ':', ')', ']', '*')
        if (tokA.isNotEmpty() && tokA.length <= 5) {
            val m = if (tokA.lowercase() in WORDS) tokA else if (tokA.length <= 4) PriceCurrency.of(figures + " " + tokA) else null
            val mark = m?.takeIf { known(it) }
            if (mark != null) return MarkHit(mark, end, k + tokA.length)
        }
        return null
    }

    private fun candidate(
        line: Int, text: String, ps: List<Piece>, plain: Boolean, country: String?, countryDigits: Int?, dominant: Char?,
    ): Cand? {
        val first = ps.first()
        val last = ps.last()
        val joiner = if (ps.size == 2) joinOf(text, first, last).orEmpty() else ""
        var s = first.start
        var e = last.end
        val strongTail = if (ps.size == 1) STRONG.find(text.substring(e))?.value else null
        if (strongTail != null) e += strongTail.length
        val hit = markAround(text, first.start, last.end, text.substring(first.start, last.end))
        val marked = hit != null
        val before = text.getOrNull(first.start - 1)
        val after = text.getOrNull(last.end)
        // Never prices: times, numbers and hashes in front, counts and units behind, a letter glued to the figure without a mark.
        if (before == ':' || after == ':' || before == '+' || before == '#' || before == 'x' || before == 'X' || before == '×') return null
        if (!marked && (before?.isLetter() == true || after?.isLetter() == true)) return null
        if (UNIT.containsMatchIn(text.substring(last.end))) return null
        if (plain && !marked) return null
        val bare = !marked && strongTail == null
        val currency = resolve(hit?.mark, country) ?: if (marked) return null else resolve(null, country)
        if (currency == null) return null
        if (hit != null) { s = minOf(s, hit.start); e = maxOf(e, hit.end) }
        val digits = runCatching { Currency.getInstance(currency).defaultFractionDigits }.getOrNull()
        val noMinor = CountryCurrency.fractionDigits(currency) == 0
        val nums = ps.map { parseNum(it.text, dominant, !noMinor && (if (bare) countryDigits else digits) == 3, noMinor) ?: return null }
        val values = nums.map { it.value }
        if (values.any { it <= 0.0 || it > 10_000_000.0 }) return null
        if (bare) {
            if (ps.any { p -> p.text.count { it.isDigit() } > 6 }) return null
            if (nums.all { it.form == "I" && it.value in 1900.0..2100.0 }) return null // a year
            val word = text.substring(0, first.start).trimEnd().takeLastWhile { !it.isWhitespace() }.trimEnd('.', ':').lowercase()
            if (word in BLACK) return null
        }
        if (ps.size == 2) {
            val (a, b) = values
            if (b <= a) return null
            if (joiner == "/") { if (!marked && a <= 31 && b <= 12) return null } // a date, not two sizes
            else if (b > 6 * a) return null
        }
        val rem = text.substring(e).trim().trimStart('.', ',', ':', ';', '*', ')', ']').trim()
        return Cand(line, s, e, values, joiner, currency, nums[0].form, bare, rem.none { it.isLetterOrDigit() })
    }
}
