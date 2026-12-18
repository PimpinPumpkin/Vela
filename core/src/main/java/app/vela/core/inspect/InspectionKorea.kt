package app.vela.core.inspect

import java.util.Locale

/**
 * South Korea across scripts (sp-foodkorea-1202). The map gives a restaurant's address in English ("116 Namdaemun-ro, Jung District, Seoul") or
 * in Hangul and its name in either; the hygiene list is Hangul only. No extra request: the English road and district are romanized from the list's
 * Hangul by the Revised Romanization (with the liaison the official road names use) and compared, the building number must be equal, and the
 * Hangul name is compared after the spaces, corporate markers and branch word ("점") are set aside.
 */
internal object KoreaMatch {
    private val INITIAL = arrayOf("g", "kk", "n", "d", "tt", "r", "m", "b", "pp", "s", "ss", "", "j", "jj", "ch", "k", "t", "p", "h")
    private val VOWEL = arrayOf("a", "ae", "ya", "yae", "eo", "e", "yeo", "ye", "o", "wa", "wae", "oe", "yo", "u", "wo", "we", "wi", "yu", "eu", "ui", "i")
    private val CODA = arrayOf("", "k", "k", "k", "n", "n", "n", "t", "l", "k", "m", "p", "l", "l", "p", "l", "m", "p", "p", "t", "t", "ng", "t", "t", "k", "t", "p", "t")

    /** A final consonant before a syllable that starts with the silent ieung is read as that syllable's first sound ("필운대로" is Pirundae-ro). */
    private val LIAISON = mapOf(1 to "g", 2 to "kk", 4 to "n", 7 to "d", 8 to "r", 16 to "m", 17 to "b", 19 to "s", 20 to "ss", 22 to "j", 23 to "ch", 24 to "k", 25 to "t", 26 to "p", 27 to "")

    fun romanize(s: String): String {
        val sb = StringBuilder()
        var carry = ""
        for ((i, ch) in s.withIndex()) {
            val c = ch.code - 0xAC00
            if (c !in 0..11171) { sb.append(ch); continue }
            val init = if (carry.isNotEmpty()) carry else INITIAL[c / 588]
            val f = c % 28
            val next = s.getOrNull(i + 1)?.let { it.code - 0xAC00 }
            val liaise = f != 0 && next != null && next in 0..11171 && next / 588 == 11 && f in LIAISON
            carry = if (liaise) LIAISON.getValue(f) else ""
            sb.append(init).append(VOWEL[(c % 588) / 28]).append(if (liaise) "" else CODA[f])
        }
        return sb.toString()
    }

    /** Letters and digits with the sounds romanizers disagree on folded together (l/r, k/g, t/d, p/b, doubled letters, "ngn"/"ngr"). */
    fun loose(s: String): String {
        val t = StringBuilder()
        for (c in s.lowercase(Locale.ROOT)) if (c in 'a'..'z' || c in '0'..'9') t.append(when (c) { 'l' -> 'r'; 'k' -> 'g'; 't' -> 'd'; 'p' -> 'b'; else -> c })
        return t.toString().replace("ngn", "ngr").replace(Regex("([a-z])\\1"), "\$1")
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

    /** The district names ("Jung", "Gangnam") are short, so they must be equal once folded. */
    fun sameDistrict(a: String, b: String) = loose(a) == loose(b)

    /** Two road names: every number in them equal ("77-gil" is not "74-gil"), the letters equal or one letter apart in a long name. */
    fun sameRoad(a: String, b: String): Boolean {
        val x = loose(a)
        val y = loose(b)
        val dx = Regex("\\d+").findAll(x).map { it.value }.toList()
        if (dx != Regex("\\d+").findAll(y).map { it.value }.toList()) return false
        val lx = x.filter { !it.isDigit() }
        val ly = y.filter { !it.isDigit() }
        return lx == ly || (lx.length >= 6 && ly.length >= 6 && oneEdit(lx, ly))
    }

    /** The English road, building number, district and city of a map address; null without a Korean road name and a building number. */
    class English(val road: String, val number: String, val district: String?, val city: String?)

    private val EN_ROAD = Regex("""([A-Za-z]+(?:\s\d+(?:ga)?)?)-(ro|daero|gil)\b(?:\s+(\d+(?:ga|beon)?)-gil\b)?""")
    private val NUM_ONLY = Regex("""\s*(\d+(?:-\d+)?)\s*(?:[Bb]?\d+\s*)?""")
    private val NUM_AFTER = Regex("""^\s*,?\s*(\d+(?:-\d+)?)(?![\d-])""")
    private val EN_DISTRICT = Regex("""([A-Za-z]+)(?:-gu|-gun|\s+District)""")
    private val CITIES = mapOf("seoul" to "서울", "busan" to "부산", "incheon" to "인천", "daegu" to "대구", "gwangju" to "광주", "daejeon" to "대전", "ulsan" to "울산", "sejong" to "세종", "jeju" to "제주")

    fun parseEnglish(address: String): English? {
        val m = EN_ROAD.find(address) ?: return null
        val before = address.substring(0, m.range.first).substringAfterLast(',')
        val number = NUM_ONLY.matchEntire(before)?.groupValues?.get(1)
            ?: NUM_AFTER.find(address.substring(m.range.last + 1))?.groupValues?.get(1) ?: return null
        val road = m.groupValues[1].replace(" ", "") + m.groupValues[2] + (if (m.groupValues[3].isNotEmpty()) m.groupValues[3] + "gil" else "")
        val lower = address.lowercase(Locale.ROOT)
        return English(road, number, EN_DISTRICT.find(address)?.groupValues?.get(1), CITIES.keys.firstOrNull { it in lower })
    }

    /** True when a list address (Hangul) is in this English city. */
    fun inCity(listAddress: String, city: String) = listAddress.startsWith(CITIES.getValue(city))

    /** The gu (else gun, else si) of a Hangul address: the last such word among its first five after the first Hangul letter. */
    fun districtOf(address: String): String? {
        val from = address.indexOfFirst { it in '가'..'힣' }
        if (from < 0) return null
        val t = address.substring(from).split(' ').filter { it.isNotEmpty() }.take(5).filter { it.length >= 2 }
        return t.lastOrNull { it.endsWith("구") || it.endsWith("군") } ?: t.lastOrNull { it.endsWith("시") }
    }

    /** The romanized road of a list road key ("테헤란로4길 13" is "teheranro4gil"). */
    fun roadOf(key: String) = romanize(key.substringBeforeLast(' '))

    /** Roads the map spells as an English word, not as the romanization ("Olympic-ro" for 올림픽로). */
    private val ROAD_WORDS = mapOf("올림픽로" to "olympicro", "월드컵로" to "worldcupro", "디지털로" to "digitalro")

    /** The English-word spelling of a list road key, or null when the road has none. */
    fun roadWordOf(key: String): String? {
        val road = key.substringBeforeLast(' ')
        return ROAD_WORDS.entries.firstOrNull { road.startsWith(it.key) }?.let { it.value + romanize(road.removePrefix(it.key)) }
    }

    // ---- names

    private val CORP = Regex("주식회사|\\(주\\)|㈜|농업회사법인|유한회사|합자회사")
    private val SPLIT = Regex("[ㅣ|/,()\\[\\]~·]+|\\s-\\s")
    private val GENERIC = "식당 한식 분식 카페 커피 치킨 고기 족발 곱창 막창 국밥 냉면 횟집 술집 호프 주점 포차 순대 칼국수 김밥 삼겹살 갈비 해장국 중국집 짜장면 베이커리 빵집 레스토랑 푸드 이자카야 맥주 와인바".split(' ').toSet()

    private fun segs(s: String) = SPLIT.split(CORP.replace(s, " ")).map { it.trim() }.filter { it.isNotEmpty() }
    private fun core(s: String) = s.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }

    /** The comparable cores of a name: each part (the text outside and inside brackets, split at "ㅣ" and "/"), and each part without its trailing branch word. */
    private fun cores(s: String): List<String> = buildList {
        for (sg in segs(s)) {
            core(sg).takeIf { it.length >= 2 }?.let { add(it) }
            val w = sg.split(' ').filter { it.isNotEmpty() }
            if (w.size > 1 && w.last().endsWith("점")) core(w.dropLast(1).joinToString(" ")).takeIf { it.length >= 2 }?.let { add(it) }
        }
    }

    private fun sameCore(a: String, b: String): Boolean {
        if (a == b) return true
        if (minOf(a.length, b.length) < 3) return false
        val (s, l) = if (a.length <= b.length) a to b else b to a
        if (!l.startsWith(s)) return false
        val rest = l.substring(s.length)
        return rest.endsWith("점") && rest.length in 2..6
    }

    /** The parts of a name that do not end in the branch word ("부산시청점", "롯데 잠실점" are where, not who). */
    private fun full(s: String) = segs(s).filter { !it.endsWith("점") }.map(::core).filter { it.length >= 2 }
    private fun whole(s: String) = core(CORP.replace(s, " "))
    private fun words(s: String) = segs(s).flatMap { sg -> sg.split(' ').map(::core) }.filter { it.length >= 3 }

    /** The whole name, or one of its parts, equal to the listed one (branch word included): enough with the district and the building number. */
    fun sameName(place: String, listed: String): Boolean {
        val w = whole(place)
        if (w.length >= 3 && w == whole(listed)) return true
        val lf = full(listed)
        return full(place).any { x -> x.length >= 3 && x in lf }
    }

    private const val INITIALS = "ㄱㄲㄴㄷㄸㄹㅁㅂㅃㅅㅆㅇㅈㅉㅊㅋㅌㅍㅎ"
    private const val VOWELS = "ㅏㅐㅑㅒㅓㅔㅕㅖㅗㅘㅙㅚㅛㅜㅝㅞㅟㅠㅡㅢㅣ"
    private const val FINALS = " ㄱㄲㄳㄴㄵㄶㄷㄹㄺㄻㄼㄽㄾㄿㅀㅁㅂㅄㅅㅆㅇㅈㅊㅋㅌㅍㅎ"

    /** Lax, aspirated and tense consonants of one place of speech, and vowels that are heard alike: a one-jamo slip inside these is a spelling variant. */
    private val SAME_SOUND = listOf("ㄱㅋㄲ", "ㄷㅌㄸ", "ㅂㅍㅃ", "ㅈㅊㅉ", "ㅅㅆ", "ㅐㅔ", "ㅒㅖ", "ㅗㅜ", "ㅓㅡ", "ㅏㅓ")

    private fun jamoOf(ch: Char): String? {
        val c = ch.code - 0xAC00
        if (c !in 0..11171) return null
        return "" + INITIALS[c / 588] + VOWELS[(c % 588) / 28] + FINALS[c % 28]
    }

    /** Two cores of the same length that differ in exactly one jamo of one syllable, both jamo present and of one sound family (갓덴스시 and 갓텐스시). A whole other syllable is another word. */
    internal fun oneJamoApart(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var diffs = 0
        for (i in a.indices) {
            if (a[i] == b[i]) continue
            val x = jamoOf(a[i]) ?: return false
            val y = jamoOf(b[i]) ?: return false
            val at = x.indices.filter { x[it] != y[it] }
            if (++diffs > 1 || at.size != 1) return false
            val p = x[at[0]]
            val q = y[at[0]]
            if (p == ' ' || q == ' ' || SAME_SOUND.none { p in it && q in it }) return false
        }
        return diffs == 1
    }

    private fun variants(s: String): Set<String> = buildSet {
        for (c in cores(s) + whole(s)) { add(c); if (c.endsWith("점") && c.length > 3) add(c.dropLast(1)) }
    }

    private fun digitsOf(s: String) = s.filter { it.isDigit() }

    /**
     * The spelling-variant name: one jamo apart, every digit equal. Only ever used where the building number, the road and the district agree. Another syllable
     * is NOT allowed: in the list 77 of 78 same-address pairs one syllable apart are different businesses (하루빈 and 하루쿡, 이마트김밥 and 이마트초밥, 양식당 and 한식당).
     */
    fun sameNameSpelled(place: String, listed: String): Boolean {
        if (digitsOf(place) != digitsOf(listed)) return false
        val ls = variants(listed)
        return variants(place).any { x -> x.length >= 3 && ls.any { y -> x != y && oneJamoApart(x, y) } }
    }

    /** The brand alone (branch word set aside, or the listed name one whole word of the place's): needs the road to agree as well. */
    fun sameBrand(place: String, listed: String): Boolean {
        val lc = cores(listed)
        if (cores(place).any { x -> lc.any { y -> sameCore(x, y) } }) return true
        val lw = full(listed).filter { it.length >= 3 && it !in GENERIC }
        val pw = full(place).filter { it.length >= 3 && it !in GENERIC }
        return lw.any { it in words(place) } || pw.any { it in words(listed) }
    }
}
