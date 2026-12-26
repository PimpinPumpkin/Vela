package app.vela.core.inspect

import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo
import java.text.Normalizer
import java.util.Locale

/**
 * Decides whether a feed's premises is the place the user is looking at. A wrong restaurant's record is worse than
 * none, so a hit needs BOTH the same business ([sameBusiness]) and either a position within [MAX_DISTANCE_M] or the same street address.
 */
object InspectionMatcher {
    const val MAX_DISTANCE_M = 60.0
    const val TWIN_MAX_M = 150.0
    const val TWIN_SEARCH_M = 250.0
    private const val NAME_WITH_POSITION = 0.5

    private val STOP = setOf("the", "restaurant", "restaurants", "cafe", "and", "of", "inc", "ltd", "llc", "co", "corp", "limited", "amp", "company", "corporation", "incorporated", "dba", "pty", "plc")
    private val COMBINING = Regex("[\\u0300-\\u036f]+")
    private val NOT_LETTER = Regex("[^\\p{L}\\p{M}\\p{N}]+")

    /** Letters that do not decompose into a base letter and a mark: written out so a Nordic, German, Polish or Icelandic spelling meets its ASCII twin. */
    private val FOLDS = mapOf(
        'ø' to "o", 'æ' to "ae", 'œ' to "oe", 'ß' to "ss", 'ð' to "d", 'þ' to "th", 'ł' to "l", 'đ' to "d", 'ı' to "i", 'ħ' to "h",
    )

    /**
     * Lower case, accents and the letters above folded, "&" read as "and", apostrophes dropped. Only the Latin combining marks (U+0300 to U+036F)
     * are removed, so a Devanagari vowel sign or a Hangul syllable keeps its letters; the text is recomposed (NFC) after.
     */
    internal fun fold(s: String): String {
        val sb = StringBuilder(s.length + 4)
        for (ch in s.replace("&amp;", "&").lowercase(Locale.ROOT)) sb.append(FOLDS[ch] ?: ch.toString())
        val bare = Normalizer.normalize(Normalizer.normalize(sb, Normalizer.Form.NFD).replace(COMBINING, ""), Normalizer.Form.NFC)
        return bare.replace("&", " and ").replace("'", "").replace("\u2019", "").replace("\u02bc", "")
    }

    /** The letters-and-digits words of a name in any script, stop words out, spellings not yet merged or stemmed. */
    private fun rawTokens(s: String): List<String> = fold(s).split(NOT_LETTER).filter { it.isNotEmpty() && it !in STOP }

    /** "Truluck's" and "TRULUCKS'S" are one word: trailing s letters go from a Latin word of four or more letters. */
    private fun stem(t: String): String {
        if (t.length < 4 || !t.endsWith("s") || !t.all { it.code < 0x250 }) return t
        return t.trimEnd('s').takeIf { it.length >= 3 } ?: t
    }

    internal fun nameTokens(s: String): List<String> = rawTokens(s).map(::stem)

    /** The words of a name as typed (folded, not stemmed): what a full-text search box is given. */
    internal fun queryWords(s: String): List<String> = rawTokens(s)

    private fun isCjk(t: String): Boolean = t.any {
        when (Character.UnicodeScript.of(it.code)) {
            Character.UnicodeScript.HAN, Character.UnicodeScript.HANGUL, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA -> true
            else -> false
        }
    }

    /** Two adjacent words of [a] that make one word of [b] are that word ("Press Room" and "Pressroom"). */
    private fun mergeSplits(a: List<String>, b: List<String>): List<String> {
        val bs = b.toSet()
        val out = ArrayList<String>(a.size)
        var i = 0
        while (i < a.size) {
            if (i + 1 < a.size && a[i] !in bs && (a[i] + a[i + 1]) in bs) { out.add(a[i] + a[i + 1]); i += 2 } else { out.add(a[i]); i++ }
        }
        return out
    }

    private val ORDINAL = Regex("^(\\d+)(st|nd|rd|th)$")

    /** "1st" is "1" and "Street" is "St": a name is compared the way an address is. */
    private fun comparable(t: String): String = ORDINAL.matchEntire(t)?.groupValues?.get(1) ?: NAME_ABBREV[t] ?: ABBREV[t] ?: t

    /** Business-name abbreviations read as the full word ("Primanti Bros." is "Primanti Brothers"); "rest" becomes a stop word after the read. */
    internal val NAME_ABBREV = mapOf(
        "bros" to "brothers", "bro" to "brother", "rest" to "restaurant", "mkt" to "market", "intl" to "international", "assn" to "association",
        "svc" to "service", "svcs" to "services", "dept" to "department", "univ" to "university", "natl" to "national", "mfg" to "manufacturing",
        "hse" to "house", "kitch" to "kitchen", "ristorante" to "restaurant",
    )

    /** Both names as comparable word lists: split spellings merged against each other, then stemmed. */
    private fun pair(a: String, b: String): Pair<List<String>, List<String>> {
        val x = rawTokens(a).map(::comparable).filter { it !in STOP }
        val y = rawTokens(b).map(::comparable).filter { it !in STOP }
        return mergeSplits(x, y).map(::stem) to mergeSplits(y, x).map(::stem)
    }

    /** One word of a name is this word of another: the same, one letter off in a long word, or a native-script word inside a longer one. */
    private fun sameWord(t: String, u: String): Boolean =
        t == u || (t.length >= 5 && u.length >= 5 && oneEdit(t, u)) ||
            (isCjk(t) && isCjk(u) && ((t.length >= 3 && u.contains(t)) || (u.length >= 3 && t.contains(u))))

    /** Dice similarity over name words; a one-letter slip in a word of five or more letters still counts as that word. */
    fun nameSimilarity(a: String, b: String): Double {
        val (x, all) = pair(a, b)
        val y = all.toMutableList()
        if (x.isEmpty() || y.isEmpty()) return 0.0
        var common = 0
        for (t in x) {
            val i = y.indexOfFirst { sameWord(t, it) }
            if (i >= 0) { common++; y.removeAt(i) }
        }
        val dice = 2.0 * common / (x.size + all.size)
        // "Pizza Pizza" against "Stand 117 - Pizza Pizza / Hot Stove": every word of the shorter name is in the longer one.
        val contained = common == minOf(x.size, all.size) && minOf(x.size, all.size) >= 2
        return if (contained) maxOf(dice, NAME_WITH_POSITION) else dice
    }

    private fun oneEdit(a: String, b: String): Boolean {
        if (kotlin.math.abs(a.length - b.length) > 1) return false
        var i = 0
        while (i < a.length && i < b.length && a[i] == b[i]) i++
        return when {
            a.length == b.length -> a.substring(i + 1) == b.substring(i + 1)
            a.length > b.length -> a.substring(i + 1) == b.substring(i)
            else -> a.substring(i) == b.substring(i + 1)
        }
    }

    private val ABBREV = mapOf(
        "street" to "st", "avenue" to "ave", "road" to "rd", "boulevard" to "blvd", "drive" to "dr", "place" to "pl",
        "west" to "w", "east" to "e", "north" to "n", "south" to "s", "lane" to "ln", "court" to "ct", "square" to "sq",
        "northeast" to "ne", "northwest" to "nw", "southeast" to "se", "southwest" to "sw", "highway" to "hwy", "parkway" to "pkwy",
        "terrace" to "ter", "circle" to "cir", "trail" to "trl", "freeway" to "fwy", "expressway" to "expy", "plaza" to "plz",
        "alley" to "aly", "saint" to "st", "mount" to "mt", "center" to "ctr", "centre" to "ctr",
    )
    private val DIRECTIONS = setOf("n", "s", "e", "w", "ne", "nw", "se", "sw")

    /** House number plus the first street word, abbreviations folded ("1005 N 1st Street" and "1005 North 1st St"). */
    internal fun addressKey(addr: String?): Pair<String, String>? {
        if (addr.isNullOrBlank()) return null
        val a = stripUnit(addr)
        // The first part of the address is the street ("Brugata 3, 0186 Oslo"); a venue before it ("Armory, 305 Harrison St") has no number, so the whole text is read.
        return keyOf(a.substringBefore(',')) ?: keyOf(a)
    }

    private const val UNIT_WORDS = "unit|suite|ste|apt|apartment|shop|level|lot|room|rm"
    private val UNIT_WORD_LEAD = Regex("""^\s*(?:$UNIT_WORDS)\b\.?\s*#?[A-Za-z0-9]{1,5}\s*(?:[-,/])?\s*(?=\d)""", RegexOption.IGNORE_CASE)
    private val HASH_LEAD = Regex("""^\s*#\s*[A-Za-z0-9-]{1,6}\s*[,-]?\s*(?=\d)""")
    private val SPACED_HYPHEN_LEAD = Regex("""^\s*[A-Za-z0-9]{1,6}\s+[-\u2013]\s+(?=\d)""")
    private val SLASH_LEAD = Regex("""^\s*[A-Za-z]?\d{1,4}[A-Za-z]?\s*/\s*(?=\d)""")
    private val FLOOR_LEAD = Regex("""^\s*(?:\d+(?:st|nd|rd|th)|ground|upper|lower)\s+floor\s*,?\s*""", RegexOption.IGNORE_CASE)

    /**
     * An address without its leading unit: "116 - 751 3 Street SW", "Unit 4, 22 High St", "#210 1234 Main St", "Suite 5 - 80 King St W",
     * "3/45 George St" and "2nd Floor, 123 Main St" all key on the street number (751, 22, 1234, 80, 45, 123). A trailing unit ("751 3 St SW #116") is left alone.
     */
    internal fun stripUnit(addr: String): String {
        var a = addr
        for (r in listOf(FLOOR_LEAD, UNIT_WORD_LEAD, HASH_LEAD, SPACED_HYPHEN_LEAD, SLASH_LEAD)) a = a.replaceFirst(r, "")
        return a
    }

    private fun keyOf(text: String): Pair<String, String>? {
        val parts = fold(text).split(NOT_LETTER).filter { it.isNotEmpty() }.map { ABBREV[it] ?: it }
        val at = parts.indexOfFirst { it.first().isDigit() }
        if (at < 0) return null
        // "Sejong-daero 110" and "110 Sejong-daero": the street is the word after the number, else the first word of the address.
        val street = parts.drop(at + 1).firstOrNull { it !in DIRECTIONS && it.length > 1 }
            ?: parts.take(at).firstOrNull { it !in DIRECTIONS && it.length > 1 } ?: return null
        return parts[at].trimStart('0') to street
    }

    fun sameAddress(a: String?, b: String?): Boolean {
        val x = addressKey(a) ?: return false
        val y = addressKey(b) ?: return false
        return x == y || sharesRange(a, b)
    }

    /** The house numbers [lo] to [hi] of a street, [lo] == [hi] for a single one. */
    private class Houses(val lo: Int, val hi: Int, val street: String) {
        /** "38-40" holds 38 and 40, not 39 across the street; "24-25" holds both. */
        fun holds(o: Houses) = lo <= o.lo && o.hi <= hi && ((hi - lo) % 2 != 0 || (o.lo - lo) % 2 == 0)
    }

    private val MAY_RANGE = Regex("""\d\w?\s*(?:[-\u2013\u2014/&]|and\b|to\b)\s*\d""", RegexOption.IGNORE_CASE)
    private val RANGE = Regex("""(?<![\w/-])(\d{1,5})[a-z]?\s*(?:[-\u2013\u2014/]|\band\b|\bto\b)\s*(\d{1,5})[a-z]?(?![\w/-])""")
    private val SINGLE = Regex("""\d{1,5}(?=[a-z]?(?![\w-]))""")

    /** Where "37-12 82nd St" is one house number: Queens, Hawaii and Fair Lawn in New Jersey, told by the ZIP code. */
    private val HYPHENATED = Regex("""(?<!\d)(?:11[01346]\d\d|96[78]\d\d|07410)(?!\d)""")
    private const val RANGE_SPAN = 20

    /** What stands before a number that is no house number: "#01-12", "Shop 1-3", "Unit 4". */
    private val UNIT_BEFORE = Regex("""(?:#|\b(?:units?|suites?|ste|apts?|apartments?|shops?|levels?|lots?|rooms?|rm|flats?|stalls?|kiosks?|blocks?|blk)\b\.?)\s*#?\s*$""")

    /**
     * "38-40 High Street" is the premises at 38 and at 40: one side stands inside the other's range, on the same street. Counted on the whole lists of seven London boroughs, Manchester
     * and Edinburgh (2026-12-25): 268 restaurants more by address alone, none lost, none wrong among 100 read.
     */
    private fun sharesRange(a: String?, b: String?): Boolean {
        if (a == null || b == null || !(MAY_RANGE.containsMatchIn(a) || MAY_RANGE.containsMatchIn(b))) return false
        val x = houses(a) ?: return false
        val y = houses(b) ?: return false
        return x.street == y.street && (x.holds(y) || y.holds(x))
    }

    private fun houses(address: String): Houses? {
        val one = HYPHENATED.containsMatchIn(address) || isCjk(address) // an Asian lot "12-15" is one place too
        return housesOf(fold(address.substringBefore(',')), one) ?: housesOf(fold(address), one)
    }

    private fun housesOf(text: String, hyphenated: Boolean): Houses? {
        val first = text.indexOfFirst { it.isDigit() }
        if (first < 0 || UNIT_BEFORE.containsMatchIn(text.substring(0, first))) return null
        val r = RANGE.find(text)?.takeIf { it.range.first == first && !(hyphenated && '-' in it.value) }?.let { m ->
            val from = m.groupValues[1]
            val to = m.groupValues[2]
            // "1020-22" is written short for 1020-1022; "60/5" is flat 5 of number 60
            val hi = if ('/' !in m.value && to.length < from.length && to.toInt() < from.toInt()) (from.dropLast(to.length) + to).toInt() else to.toInt()
            Triple(from.toInt(), hi, m.range).takeIf { it.first < hi && hi - it.first <= RANGE_SPAN }
        } ?: SINGLE.matchAt(text, first)?.takeIf { first == 0 || !text[first - 1].isLetterOrDigit() }?.let { Triple(it.value.toInt(), it.value.toInt(), it.range) } ?: return null
        fun street(part: String) = part.split(NOT_LETTER).filter { it.isNotEmpty() }.map { ABBREV[it] ?: it }.firstOrNull { it !in DIRECTIONS && it.length > 1 }
        val after = text.substring(r.third.last + 1).let { if (it.firstOrNull()?.isLetter() == true) it.drop(1) else it } // the letter of "38a"
        return Houses(r.first, r.second, street(after) ?: street(text.substring(0, first)) ?: return null)
    }

    private val LODGING = setOf("hotel", "motel", "hostel", "resort", "lodge", "inn", "suites", "market", "hospital", "school", "university", "college", "casino", "stadium", "mall", "airport")

    /** A word that can carry a name alone: four letters, two in a native script, or three with a digit in it ("O12"). */
    private fun distinct(t: String): Boolean = t.length >= (if (isCjk(t)) 2 else 4) || (t.length >= 3 && t.any { it.isDigit() } && t.any { it.isLetter() })

    /** Words too common to identify a business on their own ("Pizza" is not "Pizza Express"). */
    private val GENERIC = setOf(
        "pizza", "grill", "kitchen", "bar", "pub", "coffee", "bakery", "deli", "food", "house", "express", "takeaway", "fish", "chips", "chinese",
        "indian", "thai", "burger", "burgers", "sushi", "noodle", "noodles", "bistro", "tavern", "inn", "shop", "store", "market", "hotel", "club",
        "lounge", "diner", "steakhouse", "pasta", "tea", "garden", "gardens", "square", "street", "park", "london", "new", "york", "chicago", "toronto", "soho",
        "restaurants", "company", "group", "catering", "limited", "bakeries",
    )

    /**
     * Whether two names are one business. The words of the shorter name must all be in the longer ("Dishoom" in "Dishoom Covent Garden",
     * with a one-letter slip allowed in long words), and a shorter name of one word needs a distinctive word; otherwise the names must
     * be near-identical (Dice 0.7). Two names that share only a place suffix ("Brother Marcus Covent Garden", "Dishoom Covent Garden")
     * are different businesses however close they stand. [a] is the place asked for, [b] the listed name: a tenant of [a] is another business.
     */
    fun sameBusiness(a: String, b: String): Boolean {
        if (isTenantOf(b, a)) return false
        val (x, y) = pair(a, b)
        if (x.isEmpty() || y.isEmpty()) return false
        if (x.joinToString("") == y.joinToString("")) return true // "PizzaExpress" and "Pizza Express"
        val (short, long) = if (x.size <= y.size) x to y else y to x
        val rest = long.toMutableList()
        var covered = 0
        for (t in short) {
            val i = rest.indexOfFirst { sameWord(t, it) }
            if (i >= 0) { covered++; rest.removeAt(i) }
        }
        // "Apotek Restaurant" and "Apotek Hotel": a name that differs only by a lodging or market word is the hotel's or the market's own record, not the restaurant's.
        if (covered == short.size && rest.isNotEmpty() && rest.all { it in LODGING }) return false
        if (covered == short.size) return short.size >= 2 || (distinct(short[0]) && short[0] !in GENERIC)
        return nameSimilarity(a, b) >= 0.7
    }

    /** At one street address, every word of the shorter name is in the longer one ("Pai" in "PAI Northern Thai Kitchen"): a short name may stand there when it is no generic word and the rest is no hotel or market. */
    private fun sharesLeadWord(a: String, b: String): Boolean {
        val (x, y) = pair(a, b)
        val (short, long) = if (x.size <= y.size) x to y else y to x
        if (short.isEmpty() || short.any { it.length < 3 || it in GENERIC }) return false
        val rest = long.toMutableList()
        for (t in short) { val i = rest.indexOfFirst { sameWord(t, it) }; if (i < 0) return false; rest.removeAt(i) }
        return rest.none { it in LODGING }
    }

    private val STREET_WORDS = ABBREV.keys + ABBREV.values + setOf("floor", "suite", "ste", "unit", "apt")

    /** The city, region and country words of an address after its first part, without any segment that is a street ("305 Harrison St"). */
    internal fun cityWords(address: String?): Set<String> {
        if (address.isNullOrBlank()) return emptySet()
        val out = HashSet<String>()
        for (seg in address.split(',').drop(1)) {
            val words = rawTokens(seg)
            if (words.any { it in STREET_WORDS }) continue
            words.filterTo(out) { w -> w.none { it.isDigit() } }
        }
        return out
    }

    /** A name without the words of its own city ("Izgara Oslo" in Oslo is "Izgara"); unchanged when that would leave nothing. */
    internal fun withoutWords(name: String, drop: Set<String>): String {
        if (drop.isEmpty()) return name
        val all = rawTokens(name)
        val kept = all.filter { it !in drop }
        return if (kept.isEmpty() || kept.size == all.size) name else kept.joinToString(" ")
    }

    private val AT_HOST = Regex("""\s*\(\s*(?:at|in|inside)\s+|\s+(?:at|in|inside)\s+|\s*@\s*""", RegexOption.IGNORE_CASE)

    /** Words before "at" that name no business of their own: "Coffee at Breads Bakery" is Breads Bakery, "Eat at Joe's" is Joe's. */
    private val PLAIN_LEAD = GENERIC + setOf("eat", "eats", "dine", "dining", "breakfast", "brunch", "lunch", "dinner", "drinks", "beer", "wine", "lobby", "rooftop", "terrace", "patio", "cafeteria", "canteen", "snack", "snacks", "concession", "main")

    /**
     * [listed] is "X at Y", "X @ Y", "X@Y" or "X (inside Y)", X has a word of its own and the business [asked] for has none of X's: the record is the tenant's, not that of [asked], however
     * the host is written there ("AFC SUSHI@JEWEL-OSCO #3376" is no record of "Jewel-Osco" nor of "Jewel Food Store").
     */
    internal fun isTenantOf(listed: String, asked: String): Boolean {
        val lead = listed.split(AT_HOST, 2).takeIf { it.size == 2 }?.get(0) ?: return false
        if (rawTokens(lead).all { it in PLAIN_LEAD }) return false
        val (x, y) = pair(lead, asked)
        return x.none { t -> t !in PLAIN_LEAD && y.any { sameWord(t, it) } } && x.joinToString("") !in y.joinToString("")
    }

    /**
     * The best matching premises of [candidates], or null. A tenant of the place asked for is no candidate. A tenant that is asked for takes its own record before its host's; it keeps
     * the host's only where it has none ("The Izakaya at Momotaro" is a room under Momotaro's license).
     */
    fun match(name: String, address: String?, at: LatLng, candidates: List<Premises>): Premises? {
        val own = candidates.filterNot { isTenantOf(it.name, name) }
        val first = own.filterNot { isTenantOf(name, it.name) }
        return (best(name, address, at, first) ?: (if (first.size < own.size) best(name, address, at, own) else null) ?: hostBesideItsTenant(name, address, candidates, first)).also {
            lastCandidates = candidates.size
            trace?.invoke(name, address, at, candidates, it)
        }
    }

    /** What a list writes after the name of a store: "JEWEL FOOD STORE". A cuisine is not among them: "Jewel Thai Kitchen" is another business. */
    private val SHOP_WORDS = setOf("food", "foods", "store", "stores", "shop", "supermarket", "supermarkets", "grocery", "groceries")

    /**
     * The host's own record under a plainer name. "AFC SUSHI@JEWEL-OSCO #3368" says that a Jewel-Osco stands at this street address, so "JEWEL FOOD STORE #3368" there is it: its
     * words without the plain ones and the number begin like the name asked for and are all in it. Only with such a tenant on the list, and only when one name is left.
     */
    private fun hostBesideItsTenant(name: String, address: String?, candidates: List<Premises>, others: List<Premises>): Premises? {
        fun core(s: String) = pair(s, s).first.filter { t -> t !in SHOP_WORDS && t.none { it.isDigit() } }
        val mine = core(name)
        val lead = mine.firstOrNull()?.takeIf { it.length >= 4 } ?: return null
        if (candidates.none { c -> isTenantOf(c.name, name) && sameAddress(address, c.address) && core(c.name.split(AT_HOST, 2)[1]).containsAll(mine) }) return null
        val left = others.filter { c ->
            sameAddress(address, c.address) && core(c.name).let { it.firstOrNull() == lead && mine.containsAll(it) } && pair(c.name, c.name).first.none { it in LODGING && it !in mine }
        }
        val found = left.firstOrNull()?.takeIf { left.distinctBy { core(it.name) }.size == 1 } ?: return null
        lastMatch = Match(found.name, nameSimilarity(name, found.name), found.address, "host")
        return found
    }

    private fun best(name: String, address: String?, at: LatLng, candidates: List<Premises>): Premises? {
        var best: Premises? = null
        var bestScore = -1.0
        var bestRule = "twin"
        val city = cityWords(address)
        val mine = withoutWords(name, city)
        for (c in candidates) {
            val theirs = withoutWords(c.name, city)
            val sim = nameSimilarity(mine, theirs)
            val near = !c.lat.isNaN() && !c.lng.isNaN() && at.distanceTo(LatLng(c.lat, c.lng)) <= MAX_DISTANCE_M
            val atAddress = sameAddress(address, c.address)
            // A sibling unit at the same address (a hotel for the restaurant inside it, a market for a stall) is another business: only the same name matches.
            val ok = (sameBusiness(mine, theirs) && (near || atAddress)) || (atAddress && sharesLeadWord(mine, theirs))
            if (ok && sim > bestScore) { best = c; bestScore = sim; bestRule = if (atAddress) "address" else "position" }
        }
        val found = best ?: farTwin(mine, at, candidates.map { Premises(withoutWords(it.name, city), it.address, it.lat, it.lng, it.key) })?.let { t -> candidates.first { it.key == t.key && it.lat == t.lat && it.lng == t.lng } }
        lastMatch = found?.let { Match(it.name, nameSimilarity(name, it.name), it.address, if (it === best) bestRule else "twin") }
        return found
    }

    /** The business name and name similarity of the latest match: read by the catalog right after a source answers, for the VelaInspect log line. */
    @Volatile
    internal var lastMatch: Match? = null

    /** How many candidates the latest [match] call saw (the VelaInspect log line; -1 when the source never calls it). */
    @Volatile
    internal var lastCandidates = -1

    /** [rule] is what accepted the premises: the same street address, the position within [MAX_DISTANCE_M], or the lone far twin. */
    internal class Match(val name: String, val score: Double, val address: String?, val rule: String = "address")

    /** A source that picks its premises without [match] reports the pick here. */
    internal fun noteMatch(asked: String, listed: String, address: String?, rule: String = "address") { lastMatch = Match(listed, nameSimilarity(asked, listed), address, rule) }

    /** Test hook: every decision with the candidates it saw. Null in the app. */
    @Volatile
    internal var trace: ((String, String?, LatLng, List<Premises>, Premises?) -> Unit)? = null

    /**
     * A feed that geocodes a hotel restaurant at the hotel's door and a map that pins it at the street entrance can be 80 to 150 m apart.
     * An (almost) identical name that is the ONLY same-business premises within [TWIN_SEARCH_M] is accepted out to [TWIN_MAX_M]: with a
     * second candidate in range the closer one must win on the normal rules, so a chain's other branch is never taken for this one.
     */
    private fun farTwin(name: String, at: LatLng, candidates: List<Premises>): Premises? {
        val twins = candidates.filter { c ->
            !c.lat.isNaN() && !c.lng.isNaN() && sameBusiness(name, c.name) && at.distanceTo(LatLng(c.lat, c.lng)) <= TWIN_SEARCH_M
        }
        val one = twins.singleOrNull() ?: return null
        val d = at.distanceTo(LatLng(one.lat, one.lng))
        return if (d <= TWIN_MAX_M && nameSimilarity(name, one.name) >= 0.9) one else null
    }
}
