package app.vela.core.inspect

import java.io.IOException
import java.io.InputStream
import java.text.Normalizer
import java.util.Locale
import java.util.zip.GZIPInputStream
import kotlin.math.cos

/*
 * Bangladesh and Nepal (and Pakistan's north, in Latin letters) grade restaurants by name, and publish the names in Bengali and Nepali letters with a town, while a map knows the same places as "Basmati Hotel & Restaurant" or
 * "Tavisha Inn". Both spellings are read into one spoken form ([IndicWords]): the consonants as they sound, the vowels as three, "*" for a vowel the script does not write. The tables hold
 * each name in that form with the outline of the smallest area its address names; tools/inspect/build_indic.py builds them and leaves out what could be mistaken: everyday names,
 * chains, two of the name in one area, one-word names known only by district.
 */
internal class IndicDef(
    val id: String,
    val iso: String,
    val authority: String,
    val resource: String,
    val box: List<Double>,
    val page: String,
    /** True when a row's date is the day of its rating; false when it is only the day of the list. */
    val dated: Boolean = false,
    val result: (String) -> Triple<InspectionStatus?, String, String?>?,
)

internal class IndicSource(
    private val def: IndicDef,
    private val open: () -> InputStream? = { IndicSource::class.java.getResourceAsStream(def.resource) },
) : FoodInspectionSource {
    override val id = def.id
    override val listsHotels get() = true
    override val inApp get() = true
    /** The coarse outline leaves out strips of shore (Cox's Bazar): inside the box, no other country is enough. */
    override fun covers(lat: Double, lng: Double, country: String?) =
        bbox(lat, lng, def.box[0], def.box[1], def.box[2], def.box[3]) && app.vela.core.safety.SafetyCountryOutlines.isoAt(lat, lng).let { it == null || it == def.iso }

    private class Row(val name: String, val own: List<String>, val places: List<String>, val kinds: Set<Char>, val box: List<Double>, val code: String, val date: String) {
        val latin = name.all { it.code < 128 }

        /** More than about 10 km across: several of a one-word name are likelier there, so its kind of house must agree too. */
        val wide = maxOf(box[2] - box[0], box[3] - box[1]) * 111 > 10
    }

    private class Table(val rows: List<Row>, val places: List<String>, val plain: List<String>, val kinds: Map<Char, List<String>>)

    private val table: Table by lazy {
        val rows = ArrayList<Row>()
        val lists = HashMap<String, List<String>>()
        try {
            open()?.use { raw ->
                GZIPInputStream(raw).bufferedReader(Charsets.UTF_8).forEachLine { line ->
                    val f = line.split('\t')
                    if (line.startsWith("#")) lists[f[0]] = words(f[1])
                    else if (f.size == 7) rows.add(Row(f[0], words(f[1]), words(f[2]), f[3].toSet(), f[4].split(' ').map(String::toDouble), f[5], f[6]))
                }
            }
        } catch (e: IOException) {
            rows.clear()
        }
        Table(rows, lists["#place"].orEmpty(), lists["#plain"].orEmpty(), lists.filterKeys { it.length == 2 }.mapKeys { it.key[1] })
    }

    private fun words(s: String) = s.split(' ').filter { it.isNotEmpty() }

    internal fun size() = table.rows.size

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val round = table.rows.filter { it.box.away(lat, lng) <= FAR_KM }
        val near = round.filter { it.box.away(lat, lng) <= EDGE_KM }
        InspectionMatcher.lastCandidates = near.size
        if (round.isEmpty()) return null
        val said = IndicWords.of(name)
        val kinds = table.kinds.filterValues { k -> said.any { IndicWords.among(it, k) } }.keys
        val own = ArrayList<String>()
        val places = ArrayList<String>()
        for (w in said) {
            if (w[0].isDigit() || IndicWords.among(w, table.plain) || table.kinds.values.any { IndicWords.among(w, it) } || (own + places).any { IndicWords.sameWord(w, it) }) continue
            (if (IndicWords.isPlace(w, table.places)) places else own).add(w)
        }
        val latin = name.all { it.code < 128 }
        val best = near.map { it to agree(own, places, kinds, it, latin) }.filter { it.second > 0 }.maxWithOrNull(compareBy({ it.second }, { it.first.date }))?.first
            ?: outside(round - near.toSet(), own, places, kinds, latin) ?: return null
        InspectionMatcher.noteMatch(name, best.name, address, "name and area")
        val (status, text, mark) = def.result(best.code) ?: return null
        // a list that carries only its own date says so: it is not the day of an inspection
        val shown = if (def.dated) text else "$text (list of ${month(best.date)})"
        val day = if (def.dated) best.date else ""
        return InspectionRecord(def.authority, status, shown, shown, mark, day, listOf(InspectionEntry(day, shown, status, null)), def.page)
    }

    /**
     * A row stands with the outline of its town, a restaurant of that town often a few kilometers outside: there the whole name decides, two words of its own at least, and one name only.
     * Counted on 21,932 places of OpenStreetMap in the three countries: one more found ("Ruchi Bilas" of Barura, 3 km out), none wrong.
     */
    private fun outside(rows: List<Row>, own: List<String>, places: List<String>, kinds: Set<Char>, latin: Boolean): Row? {
        if (own.size < 2 || IndicWords.weight(own) < 5) return null
        val same = rows.filter { r ->
            r.own.size == own.size && agree(own, places, kinds, r, latin) > 0 && (places.isEmpty() || r.places.isEmpty() || places.any { p -> r.places.any { IndicWords.sameWord(p, it) } })
        }
        return same.maxByOrNull { it.date }?.takeIf { same.distinctBy { r -> r.own }.size == 1 }
    }

    /** Kilometers from a point to the box, 0 inside it. */
    private fun List<Double>.away(lat: Double, lng: Double): Double =
        kotlin.math.hypot(maxOf(this[0] - lat, lat - this[2], 0.0), maxOf(this[1] - lng, lng - this[3], 0.0) * cos(Math.toRadians(lat))) * 111

    /** How well the names agree, 0 = they do not: every own word of the shorter name stands in the longer one; a town's name in only one of them does not count. */
    private fun agree(own: List<String>, places: List<String>, kinds: Set<Char>, r: Row, latin: Boolean): Int {
        val both = places.count { p -> r.places.any { IndicWords.sameWord(p, it) } }
        if (own.isEmpty() && r.own.isEmpty()) return if (places.isNotEmpty() && both == places.size && both == r.places.size && kinds == r.kinds) IndicWords.weight(places) else 0
        if (own.isEmpty() || r.own.isEmpty()) return 0
        val (few, many) = if (own.size <= r.own.size) own to r.own else r.own to own
        if (few.any { x -> many.none { IndicWords.sameWord(x, it) } }) return 0
        // both in Latin letters: nothing was transliterated, so "Kudos" is not "Kudus"
        if (few.size == 1 && latin && r.latin && few[0] !in many) return 0
        val n = IndicWords.weight(few)
        val more = many.size - few.size
        if (n < 2 || more > 1 || (more == 1 && (few.size < 2 || n < 6))) return 0
        if ((few.size == 1 || more == 1) && !kindsAgree(kinds, r.kinds)) return 0
        if (n < 3 && (more == 1 || both != maxOf(places.size, r.places.size))) return 0
        if (r.wide && few.size == 1 && ((kinds - r.kinds) + (r.kinds - kinds)).any { it != 'H' && it != 'E' }) return 0
        return n - more + both + if (kinds == r.kinds) 1 else 0
    }

    /** "Hotel" (H) is a place to eat as often as one to sleep; else a sweet shop is no restaurant and a guest house no cafe. */
    private fun kindsAgree(a: Set<Char>, b: Set<Char>) =
        a.isEmpty() || b.isEmpty() || a.any { it in b } || ('H' in a && b.any { it in "SRE" }) || ('H' in b && a.any { it in "SRE" })

    private fun month(date: String) = "${MONTHS[date.substring(5, 7).toInt() - 1]} ${date.take(4)}"

    private companion object {
        /** About 1.5 km around the outline: a map's pin and a town's border are both rough. */
        const val EDGE_KM = 1.5
        const val FAR_KM = 5.0
        val MONTHS = "January February March April May June July August September October November December".split(' ')
    }
}

/** One spoken form for a word in Latin, Bengali or Devanagari letters. The builder does the same in Python; InspectIndicTest holds both to the same words. */
internal object IndicWords {
    private const val LETTERS = "কখগঘঙচছজঝঞটঠডঢণতথদধনপফবভমযরলশষসহ\u09dc\u09dd\u09dfৎ"
    private val SOUNDS = "k kh g gh ng ch ch j jh n t th d dh n t th d dh n p f b v m j r l sh sh s h r r y t".split(' ')
    private const val VOWELS = "অআইঈউঊঋএঐওঔ"
    private val VOWEL_SOUNDS = "o a i i u u ri e oi o ou".split(' ')
    private const val SIGNS = "ািীুূৃেৈোৌ"
    private val SIGN_SOUNDS = "a i i u u ri e oi o ou".split(' ')
    private const val JOIN = '\u09cd'
    private val APART = Regex("[^\\p{L}\\p{N}_\\u0900-\\u0963\\u0966-\\u097f\\u0980-\\u09ff\\u200c\\u200d'\\u2019]+")
    private val LIMITED = Regex("(प्रा|প্রা)\\s*\\.?\\s*(लि|লি)\\s*\\.?|\\b(pvt|private)\\b\\.?|\\bltd\\b\\.?|\\blimited\\b|लिमिटेड|লিমিটেড|লিঃ", RegexOption.IGNORE_CASE)

    fun of(name: String): List<String> = name.replace(LIMITED, " ").split(APART).filter { it.isNotEmpty() }.map(::sound).filter { it.isNotEmpty() }.distinct()

    /** Devanagari to Bengali: the two blocks stand 0x80 apart, letter for letter; only "ya", "va" and the loan vowels need a word of their own. */
    private fun bengali(s: String): String {
        var t = Normalizer.normalize(s, Normalizer.Form.NFC).replace('\u0911', '\u0913').replace('\u0949', '\u094b').replace('\u0945', '\u0947').replace("\u0950", "\u0913\u092e").replace('\u0931', '\u0930')
            .replace("\u091e\u094d\u091c", "\u0928\u094d\u091c")
        for (c in "\u0915\u091c\u092b") t = t.replace("$c\u093c", "$c")
        val o = StringBuilder()
        t.forEachIndexed { i, c ->
            when {
                c == '\u092f' && !(i > 0 && t[i - 1] == '\u094d') -> o.append('\u09df')
                c == '\u0935' -> o.append('\u09ac')
                c == '\u0902' -> o.append('\u09a8').append(JOIN)
                c in '\u0900'..'\u0963' || c in '\u0966'..'\u096f' -> o.append((c.code + 0x80).toChar())
                else -> o.append(c)
            }
        }
        return o.toString()
    }

    private fun latin(word: String): String {
        var s = Normalizer.normalize(word, Normalizer.Form.NFC).replace("ড\u09bc", "\u09dc").replace("ঢ\u09bc", "\u09dd").replace("য\u09bc", "\u09df").replace("\u200c", "").replace("\u200d", "")
            .replace("ে\u09be", "ো").replace("ক্ষ", "খ")
        for (end in listOf("গাঁও", "গাও", "গীও", "গীাও")) s = s.replace(end, "গান")
        s = s.replace("ও\u09dfা", "\ue000").replace("ও\u09dfে", "\ue001")
        val o = StringBuilder()
        for (k in s.indices) {
            val c = s[k]
            val n = s.getOrElse(k + 1) { ' ' }
            val p = s.getOrElse(k - 1) { ' ' }
            val at = LETTERS.indexOf(c)
            when {
                c == '\ue000' -> o.append("wa")
                c == '\ue001' -> o.append("we")
                c == 'য' && p == JOIN -> if (n !in SIGNS) o.append('a')
                c == 'ব' && p == JOIN && k > 1 && s[k - 2] !in "মর" -> Unit
                at >= 0 -> {
                    o.append(SOUNDS[at])
                    if (n !in SIGNS && n != JOIN && (n in LETTERS || n in "ংঃ")) o.append('*')
                }
                c in VOWELS -> o.append(VOWEL_SOUNDS[VOWELS.indexOf(c)])
                c in SIGNS -> o.append(SIGN_SOUNDS[SIGNS.indexOf(c)])
                c == 'ং' -> o.append("ng")
                c in '০'..'৯' -> o.append('0' + (c - '০'))
                c in "ঃঁ\u09cd\u09bc" -> Unit
                else -> o.append(c)
            }
        }
        return o.toString()
    }

    private val PAIRS = listOf(
        "igh" to "ai", "tion" to "shan", "sion" to "shan", "sch" to "sk", "chr" to "kr", "cch" to "C", "tch" to "C", "ch" to "C", "ck" to "k", "qu" to "k", "x" to "ks", "ph" to "f", "gh" to "g", "kh" to "k",
        "jh" to "j", "th" to "t", "dh" to "d", "bh" to "b", "sh" to "s", "ee" to "i", "oo" to "u", "ou" to "u",
    )
    private val MARKS = Regex("[\\u0300-\\u036f'\\u2019]")
    private val SOFT_GE = Regex("(?<=[a-z]{2})ge$")
    private val MUTE_E = Regex("(?<=[aiou])e$|(?<=[a-z][^aeiou])e$")
    private val SOFT_C = Regex("c(?=[eiy])")
    private val NOT_WORD = Regex("[^\\p{L}\\p{N}_]")

    fun sound(word: String): String {
        var w = Normalizer.normalize(latin(bengali(word)).lowercase(Locale.ROOT), Normalizer.Form.NFD).replace(MARKS, "")
        if (w.any { it.isDigit() }) return w.replace(NOT_WORD, "")
        w = w.replace(SOFT_GE, "j")
        if (w.startsWith("x")) w = "j" + w.drop(1)
        w = w.replace(MUTE_E, "")
        for ((a, b) in PAIRS) w = w.replace(a, b)
        w = w.replace(SOFT_C, "s").replace('c', 'k').replace('z', 'j').replace('q', 'k').replace('v', 'b').replace("ng", "n")
        val o = StringBuilder()
        w.forEachIndexed { i, c ->
            val said = when {
                c == 'w' -> if (i > 0) null else 'u'
                c == 'h' && i > 0 -> null
                c == 'a' || c == 'o' -> 'a'
                c == 'e' || c == 'i' || c == 'y' -> 'i'
                c == '*' || c.isLetter() -> c
                else -> null
            }
            if (said != null && o.lastOrNull() != said) o.append(said)
        }
        return o.toString()
    }

    private val FREE = Regex("[aiu*]")
    private val TWICE = Regex("(.)\\1+")
    private fun bones(w: String) = w.replace(FREE, "").replace(TWICE, "$1")
    fun weight(words: List<String>) = words.sumOf { bones(it).length }

    /** The same consonants, and vowels that differ little; a "*" stands for any vowel or none. */
    private fun alike(a: String, b: String): Boolean {
        if (a == b) return true
        if (a.isEmpty() || b.isEmpty() || a[0].isDigit() || b[0].isDigit() || bones(a) != bones(b) || (a[0] in "aiu") != (b[0] in "aiu")) return false
        var row = IntArray(b.length + 1)
        for (j in 1..b.length) row[j] = row[j - 1] + if (b[j - 1] == '*') 0 else 1
        for (x in a) {
            val next = IntArray(b.length + 1)
            next[0] = row[0] + if (x == '*') 0 else 1
            for (j in 1..b.length) {
                val y = b[j - 1]
                val swap = if (x == y || (x == '*' && y in "aiu") || (y == '*' && x in "aiu")) 0 else 1
                next[j] = minOf(row[j - 1] + swap, row[j] + (if (x == '*') 0 else 1), next[j - 1] + (if (y == '*') 0 else 1))
            }
            row = next
        }
        return row[b.length] <= maxOf(a.count { it != '*' }, b.count { it != '*' }) * 0.26
    }

    fun among(w: String, list: List<String>) = list.any { alike(w, it) }

    private fun open(w: String) = w.replace('*', 'a')

    /** Short words must be the same letter for letter: "bil" (bell) is not "bila" (villa). */
    fun sameWord(a: String, b: String): Boolean {
        if (bones(a).length > 2 || bones(b).length > 2) return alike(a, b)
        return open(a) == open(b) || (a.length == b.length && alike(a, b) && a.indices.all { a[it] == b[it] || a[it] == '*' || b[it] == '*' })
    }

    fun isPlace(w: String, places: List<String>) = places.any { sameWord(w, it) && (bones(w).length >= 4 || open(w) == open(it)) }
}

internal fun indicSources(): List<FoodInspectionSource> = listOf(IndicSource(BANGLADESH), IndicSource(NEPAL), IndicSource(KHYBER))

/** Bangladesh Food Safety Authority: grades with the score of 100 they come from (A+ from 90, A from 80, then B and C); three PDF lists, 2024 to 2026. */
private val BANGLADESH = IndicDef(
    "bd-bfsa", "BD", "Bangladesh Food Safety Authority", "/app/vela/core/inspect/indic_bd.tsv.gz", listOf(20.5, 88.0, 26.7, 92.7), "https://bfsa.gov.bd/",
    result = { code ->
        val grade = code.substringBefore('/')
        val score = code.substringAfter('/', "")
        val status = when (grade) { "A+", "A" -> InspectionStatus.PASS; "B", "C" -> InspectionStatus.CONDITIONAL; else -> null }
        if (status == null) null else Triple(status, "Grade $grade" + if (score.isEmpty()) "" else ", score $score of 100", grade)
    },
)

/** Nepal, Department of Food Technology and Quality Control: the hygiene logo of hotels and restaurants. The list's own words: A excellent, B good, C satisfactory (green stickers), D average (yellow). */
private val NEPAL = IndicDef(
    "np-dftqc", "NP", "Department of Food Technology and Quality Control, Nepal", "/app/vela/core/inspect/indic_np.tsv.gz", listOf(26.3, 80.0, 30.5, 88.25), "https://dftqc.gov.np/",
    result = { code ->
        val said = mapOf("A" to "excellent", "B" to "good", "C" to "satisfactory", "D" to "average")[code]
        if (said == null) null else Triple(if (code == "D") InspectionStatus.CONDITIONAL else InspectionStatus.PASS, "Hygiene grade $code: $said", code)
    },
)

/**
 * Pakistan, Khyber Pakhtunkhwa (Peshawar, Swat, Mansehra, Abbottabad ..): the Food Safety Authority's 0 to 5 stars, the page's own words for them, the score they come from and the day.
 * The names are Latin already; the addresses are free text ("main bazar naran"), so the town's outline and the name decide here too. The site bans a visitor after a few quick requests,
 * so its list ships with the app and is never asked from a phone.
 */
private val KHYBER = IndicDef(
    "pk-kpfsa-star", "PK", "Khyber Pakhtunkhwa Food Safety and Halal Food Authority", "/app/vela/core/inspect/indic_kp.tsv.gz", listOf(31.0, 69.2, 36.95, 74.2), "https://lic.kpfsa.gov.pk/business-search", dated = true,
    result = { code ->
        val stars = code.substringBefore('/')
        val score = code.substringAfter('/', "")
        val said = mapOf("5" to "excellent", "4" to "good", "3" to "satisfactory", "2" to "improvement needed", "1" to "major improvement needed", "0" to "major improvement needed")[stars]
        val status = when (stars) { "5", "4", "3" -> InspectionStatus.PASS; "2" -> InspectionStatus.CONDITIONAL; else -> InspectionStatus.FAIL }
        if (said == null) null else Triple(status, "Rating: $stars of 5 stars, $said (score $score of 100)", stars)
    },
)
