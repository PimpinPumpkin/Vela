package app.vela.core.inspect

import java.io.InputStream
import java.util.Locale
import java.util.zip.GZIPInputStream

/**
 * Taipei, Taiwan: the Department of Health's list of restaurants that passed the food hygiene grading (Excellent or Good), a CERTIFIED list shipped as a
 * bundled index (bulk_tw.tsv.gz, built from the city's open-data CSV; the list publishes no date). The list is in Chinese; the map gives a place's address in
 * English ("Songshou Rd, 12號, Xinyi District") or Chinese and its name in either, so no request is made. A row matches only when the district, the house
 * number, the road (its Hanyu Pinyin readings are bundled with the row, and the section and lane numbers) and the Chinese name all agree: a name alone never matches.
 */
internal object TaiwanMatch {
    /** The twelve districts of Taipei, by their English spelling folded to letters. */
    private val DISTRICTS = mapOf(
        "songshan" to "松山區", "xinyi" to "信義區", "daan" to "大安區", "zhongshan" to "中山區", "zhongzheng" to "中正區", "datong" to "大同區",
        "wanhua" to "萬華區", "wenshan" to "文山區", "nangang" to "南港區", "neihu" to "內湖區", "shilin" to "士林區", "beitou" to "北投區",
    )
    private val HAN_DISTRICT = Regex("(" + DISTRICTS.values.joinToString("|") + ")")
    private val EN_DISTRICT = Regex("([A-Za-z’'`]+)\\s+District")
    private val NUMBER = Regex("(\\d+(?:[-之]\\d+)?)\\s*號")
    private val SECTION = Regex("(?i)\\b(?:Section|Sec\\.?)\\s*(\\d+)")
    private val LANE = Regex("(?i)\\bLane\\s*(\\d+)")
    private val EN_ROAD = Regex("(?i)^(.+?)\\s+(?:Rd|Road|St|Street|Ave|Avenue|Blvd|Boulevard)\\.?$")
    private val ORDINAL = Regex("(?i)^(\\d+)(?:st|nd|rd|th)$")
    private val HAN_ROAD = Regex("([^\\d段巷弄區里鄰市縣,，\\s]+?(?:路|街|大道))(?:(\\d+)段)?(?:(\\d+)巷)?(?:\\d+弄)?\\s*\\d+(?:[-之]\\d+)?\\s*號")

    /** Taipei roads the map names in English words instead of Pinyin, folded to letters, to the list's Chinese road name. */
    private val ROAD_NAMES = mapOf(
        "cityhall" to "市府路", "civic" to "市民大道", "roosevelt" to "羅斯福路", "ketagalan" to "凱達格蘭大道",
    )

    /** A place's address reduced to what the list can confirm. [roadKeys] are Pinyin readings (English address) or [road] the Chinese name. */
    class Addr(val district: String, val number: String, val road: String?, val roadKey: String?, val section: String, val lane: String)

    fun fold(s: String) = s.lowercase(Locale.ROOT).replace('臺', '台').replace('巿', '市').replace('（', '(').replace('）', ')')

    private fun directed(words: List<String>): String {
        val sb = StringBuilder()
        for ((i, w) in words.withIndex()) {
            val l = w.lowercase(Locale.ROOT)
            val dir = if (i == words.lastIndex && i > 0) when (l) { "e", "east" -> "dong"; "w", "west" -> "xi"; "s", "south" -> "nan"; "n", "north" -> "bei"; else -> null } else null
            sb.append(dir ?: ORDINAL.find(l)?.groupValues?.get(1) ?: l.filter { it in 'a'..'z' || it.isDigit() })
        }
        return sb.toString()
    }

    fun parse(address: String): Addr? {
        val a = fold(address)
        val number = NUMBER.find(a)?.groupValues?.get(1)?.replace('之', '-') ?: return null
        val en = EN_DISTRICT.find(address)?.groupValues?.get(1)?.filter { it in 'A'..'Z' || it in 'a'..'z' }?.lowercase(Locale.ROOT)
        val district = HAN_DISTRICT.find(a)?.value ?: DISTRICTS[en] ?: return null
        val han = HAN_ROAD.find(a)
        if (han != null) return Addr(district, number, han.groupValues[1], null, han.groupValues[2], han.groupValues[3])
        val section = SECTION.find(address)?.groupValues?.get(1) ?: ""
        val lane = LANE.find(address)?.groupValues?.get(1) ?: ""
        for (seg in address.split(',')) {
            val s = seg.replace(Regex("[\\u4e00-\\u9fff]+"), " ").trim()
            val m = EN_ROAD.find(s) ?: continue
            val words = m.groupValues[1].split(' ').filter { it.isNotEmpty() && !it.equals("No.", true) && !it[0].isDigit() || ORDINAL.matches(it) }
            if (words.isEmpty()) continue
            val key = directed(words)
            // A road the map translates instead of romanizing ("City Hall Rd" is 市府路) is read through the table of Taipei's translated road names.
            ROAD_NAMES[key]?.let { return Addr(district, number, it, null, section, lane) }
            return Addr(district, number, null, key, section, lane)
        }
        return null
    }

    // ---- names

    private val CORP = Regex("\\(股\\)公司|\\(有\\)公司|股份有限公司|有限公司|股份公司|公司")
    private val SEP = Regex("[-－–—﹣|｜/／,，、·・:：()\\[\\]【】「」\\s]+")
    private val GENERIC = setOf("小吃", "餐廳", "餐館", "早餐", "咖啡", "便當", "麵店", "飲料", "火鍋", "燒烤", "牛排", "餐飲", "美食", "小吃店", "廚房", "食堂", "自助餐")

    private fun han(s: String) = s.filter { it in '一'..'鿿' }
    private fun latin(s: String) = s.filter { it in 'a'..'z' || it.isDigit() }

    private fun forms(s: String): Set<String> = buildSet {
        for (x in listOf(s, s.removeSuffix("分店").removeSuffix("店"))) {
            add(x)
            han(x).takeIf { it.length >= 2 }?.let { add(it) }
            latin(x).takeIf { it.length >= 4 && it.any { c -> c in 'a'..'z' } }?.let { add(it) }
        }
    }

    /** The comparable forms of a name: the whole, and its first part (the brand), each without a branch word ("店"), its Chinese letters alone and its Latin letters alone. */
    fun variants(name: String): Set<String> {
        val parts = SEP.split(CORP.replace(fold(name), " ")).filter { it.isNotEmpty() }
        if (parts.isEmpty()) return emptySet()
        return (forms(parts.joinToString("")) + forms(parts.first())).filter { it.length >= 2 && it !in GENERIC }.toSet()
    }

    /** Names of the map entry: a native-name field may hold several names split by "|". */
    fun sameName(place: String, listed: String): Boolean {
        val l = variants(listed)
        return place.split('|', '｜').any { p -> variants(p).any { it in l } }
    }
}

internal class TaiwanHygieneSource(
    private val open: () -> InputStream? = { TaiwanHygieneSource::class.java.getResourceAsStream(RESOURCE) },
) : FoodInspectionSource {
    override val id = "tw-taipei-hygiene"
    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, 24.95, 121.44, 25.22, 121.68)

    internal class Row(val name: String, val address: String, val grade: String, val district: String, val number: String, val road: String, val keys: Set<String>, val section: String, val lane: String)

    private val byNumber: Map<String, List<Row>> by lazy {
        val rows = ArrayList<Row>()
        try {
            open()?.use { raw ->
                GZIPInputStream(raw).bufferedReader(Charsets.UTF_8).forEachLine { line ->
                    val f = line.split('\t')
                    if (f.size >= 9) rows.add(Row(f[0], f[1], f[2], f[3], f[4], TaiwanMatch.fold(f[5]), f[6].split('|').toSet(), f[7], f[8]))
                }
            }
        } catch (e: java.io.IOException) {
            rows.clear()
        }
        rows.groupBy { it.district + "|" + it.number }
    }

    /** A bundled list answers without a request; a place with no Chinese or Pinyin-readable address, or a name that is not in the list, shows nothing. */
    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val a = TaiwanMatch.parse(address ?: return null) ?: return null
        val best = byNumber[a.district + "|" + a.number].orEmpty()
            .filter { r -> r.section == a.section && r.lane == a.lane && (if (a.road != null) r.road == a.road else a.roadKey in r.keys) && TaiwanMatch.sameName(name, r.name) }
            .minByOrNull { it.grade } ?: return null
        InspectionMatcher.noteMatch(name, best.name, best.address)
        return toRecord(best)
    }

    internal fun toRecord(r: Row): InspectionRecord? {
        val word = GRADES[r.grade] ?: return null
        val text = "Hygiene grade: $word"
        return InspectionRecord(
            "Taipei City Department of Health, restaurant hygiene grading", InspectionStatus.PASS, text, text, word, "",
            listOf(InspectionEntry("", text, InspectionStatus.PASS, null)), "https://data.gov.tw/dataset/145738", null, "CERTIFIED",
        )
    }

    internal fun size() = byNumber.values.sumOf { it.size }

    companion object {
        const val RESOURCE = "/app/vela/core/inspect/bulk_tw.tsv.gz"
        private val GRADES = mapOf("1" to "Excellent", "2" to "Good")
    }
}

/**
 * Address and name matcher for Taiwan outside Taipei (all 20 other counties and cities from the Taiwan FDA 113/114
 * national lists). Matches both Chinese addresses ("新北市板橋區新站路28號7樓") and English map addresses
 * ("No. 28, Xinzhan Rd, Banqiao District, New Taipei City, Taiwan 220") by confirming city/county, district/township,
 * road (Chinese or Pinyin readings), section, lane, house number and business name.
 */
internal object TaiwanNationalMatch {
    private val CITY_EN = listOf(
        "new taipei" to "新北市",
        "taoyuan" to "桃園市",
        "taichung" to "台中市",
        "tainan" to "台南市",
        "kaohsiung" to "高雄市",
        "keelung" to "基隆市",
        "hsinchu county" to "新竹縣",
        "hsinchu city" to "新竹市",
        "hsinchu" to "新竹市",
        "miaoli" to "苗栗縣",
        "changhua" to "彰化縣",
        "nantou" to "南投縣",
        "yunlin" to "雲林縣",
        "chiayi county" to "嘉義縣",
        "chiayi city" to "嘉義市",
        "chiayi" to "嘉義市",
        "pingtung" to "屏東縣",
        "yilan" to "宜蘭縣",
        "hualien" to "花蓮縣",
        "taitung" to "台東縣",
        "penghu" to "澎湖縣",
        "kinmen" to "金門縣",
        "lienchiang" to "連江縣",
    )

    private val CITY_HAN = listOf(
        "新北市", "桃園市", "台中市", "台南市", "高雄市",
        "基隆市", "新竹市", "嘉義市",
        "新竹縣", "苗栗縣", "彰化縣", "南投縣", "雲林縣", "嘉義縣",
        "屏東縣", "宜蘭縣", "花蓮縣", "台東縣", "澎湖縣", "金門縣", "連江縣",
    )

    /** Official non-Hanyu-Pinyin romanizations used by Taiwan municipalities on maps. */
    private val DISTRICT_ALIASES = mapOf(
        "tamsui" to "淡水區", "sanchong" to "三重區", "panchiao" to "板橋區", "hsintien" to "新店區",
        "chungli" to "中壢區", "lukang" to "鹿港鎮", "tsoying" to "左營區",
    )

    private val HAN_NUMBER = Regex("(\\d+(?:[-之]\\d+)?)\\s*號")
    private val EN_NUMBER = Regex("(?i)\\bNo\\.?\\s*(\\d+(?:-\\d+)?)")
    private val HAN_DIST = Regex("([\\u4e00-\\u9fff]{1,4}?[區鄉鎮市])")
    private val EN_DIST = Regex("([A-Za-z’'`\\-]+)\\s+(?:District|Township|City)\\b", RegexOption.IGNORE_CASE)
    private val SECTION = Regex("(?i)\\b(?:Section|Sec\\.?)\\s*(\\d+)")
    private val LANE = Regex("(?i)\\bLane\\s*(\\d+)")
    private val EN_ROAD = Regex("(?i)^(.+?)\\s+(?:Rd|Road|St|Street|Ave|Avenue|Blvd|Boulevard)\\.?$")
    private val ORDINAL = Regex("(?i)^(\\d+)(?:st|nd|rd|th)$")
    private val HAN_ROAD = Regex("([^\\d段巷弄區鄉鎮市縣里村鄰,，\\s]+?(?:大道|路|街))(?:([一二三四五六七八九十\\d]+)段)?(?:(\\d+)巷)?(?:\\d+弄)?\\s*\\d+(?:[-之]\\d+)?\\s*號")
    private val PAREN = Regex("[（(]([^()（）]{2,40})[）)]")
    private val CN_NUM = mapOf("一" to "1", "二" to "2", "三" to "3", "四" to "4", "五" to "5", "六" to "6", "七" to "7", "八" to "8", "九" to "9", "十" to "10")

    class Addr(
        val city: String,
        val districtHan: String?,
        val districtKey: String?,
        val number: String,
        val road: String?,
        val roadKey: String?,
        val section: String,
        val lane: String,
    )

    private fun cnInt(s: String): String {
        if (s.isEmpty() || s.all(Char::isDigit)) return s
        if (s.length == 2 && s[0] == '十') return "1" + (CN_NUM[s[1].toString()] ?: s[1].toString())
        if (s.length == 2 && s[1] == '十') return (CN_NUM[s[0].toString()] ?: s[0].toString()) + "0"
        if (s.length == 3 && s[1] == '十') return (CN_NUM[s[0].toString()] ?: s[0].toString()) + (CN_NUM[s[2].toString()] ?: s[2].toString())
        return CN_NUM[s] ?: s
    }

    private fun directed(words: List<String>): String {
        val sb = StringBuilder()
        for ((i, w) in words.withIndex()) {
            val l = w.lowercase(Locale.ROOT)
            val dir = if (i == words.lastIndex && i > 0) when (l) { "e", "east" -> "dong"; "w", "west" -> "xi"; "s", "south" -> "nan"; "n", "north" -> "bei"; else -> null } else null
            sb.append(dir ?: ORDINAL.find(l)?.groupValues?.get(1) ?: l.filter { it in 'a'..'z' || it.isDigit() })
        }
        return sb.toString()
    }

    private fun cityOf(folded: String): String? {
        CITY_HAN.firstOrNull { it in folded }?.let { return it }
        if ("taipei" in folded && "new taipei" !in folded) return null
        val lower = folded.replace(Regex("\\s+"), " ")
        return CITY_EN.firstOrNull { (k, _) -> Regex("\\b" + Regex.escape(k) + "\\b").containsMatchIn(lower) }?.second
    }

    fun parse(address: String): Addr? {
        val a = TaiwanMatch.fold(address)
        val city = cityOf(a) ?: return null
        val number = (HAN_NUMBER.find(a)?.groupValues?.get(1) ?: EN_NUMBER.find(address)?.groupValues?.get(1))?.replace('之', '-') ?: return null
        val afterCity = a.substringAfter(city, a)
        val hanDist = HAN_DIST.find(afterCity)?.groupValues?.get(1)?.takeIf { it != city }
        var distHan = hanDist
        var distKey: String? = null
        if (distHan == null) {
            val cityEnStem = CITY_EN.firstOrNull { it.second == city }?.first?.replace(" city", "")?.replace(" county", "")?.filter { it in 'a'..'z' }
            for (m in EN_DIST.findAll(address)) {
                val raw = m.groupValues[1].filter { it in 'A'..'Z' || it in 'a'..'z' }.lowercase(Locale.ROOT)
                if (raw.isEmpty()) continue
                val whole = m.value.lowercase(Locale.ROOT)
                // Skip the top-level municipality itself ("New Taipei City", "Taichung City"), unless it is a county seat ("Nantou City" inside "Nantou County")
                if (whole.endsWith("city") && raw == cityEnStem && city.endsWith("市")) continue
                if (raw == "taipei") continue
                DISTRICT_ALIASES[raw]?.let { distHan = it; break }
                distKey = raw
                break
            }
        }
        if (distHan == null && distKey == null) return null

        val hanRoad = HAN_ROAD.find(afterCity)
        if (hanRoad != null) {
            return Addr(city, distHan, distKey, number, hanRoad.groupValues[1], null, cnInt(hanRoad.groupValues[2]), hanRoad.groupValues[3])
        }
        val section = SECTION.find(address)?.groupValues?.get(1) ?: ""
        val lane = LANE.find(address)?.groupValues?.get(1) ?: ""
        for (seg in address.split(',')) {
            val s = seg.replace(Regex("[\\u4e00-\\u9fff]+"), " ").replace(SECTION, " ").replace(LANE, " ").trim()
            val m = EN_ROAD.find(s) ?: continue
            val words = m.groupValues[1].split(Regex("\\s+")).filter { it.isNotEmpty() && !it.equals("No.", true) && !it.equals("No", true) && (!it[0].isDigit() || ORDINAL.matches(it)) }
            if (words.isEmpty()) continue
            return Addr(city, distHan, distKey, number, null, directed(words), section, lane)
        }
        return null
    }

    /** Same business name, also admitting a parenthesized trade brand such as "Legal Co (Brand Name)". */
    fun sameName(place: String, listed: String): Boolean {
        if (TaiwanMatch.sameName(place, listed)) return true
        for (m in PAREN.findAll(listed)) {
            if (TaiwanMatch.sameName(place, m.groupValues[1])) return true
        }
        for (m in PAREN.findAll(place)) {
            if (TaiwanMatch.sameName(m.groupValues[1], listed)) return true
        }
        return false
    }
}

/**
 * Taiwan (outside Taipei City): Taiwan FDA Food Service Hygiene Rating Program (114/2025 and 113/2024 annual lists across
 * 20 counties and cities, bundled in bulk_tw_fda.tsv.gz by tools/inspect/build_bulk_tw_fda.py). Positive-only CERTIFIED
 * list (Excellent / Good); no network request.
 */
internal class TaiwanNationalHygieneSource(
    private val open: () -> InputStream? = { TaiwanNationalHygieneSource::class.java.getResourceAsStream(RESOURCE) },
) : FoodInspectionSource {
    override val id = "tw-fda-hygiene"

    /** Taiwan main island plus Penghu, Kinmen and Matsu (Taipei City rows are served by tw-taipei-hygiene). */
    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, 21.8, 118.0, 26.4, 122.2)

    internal class Row(
        val name: String,
        val address: String,
        val grade: String,
        val city: String,
        val district: String,
        val distKeys: Set<String>,
        val number: String,
        val road: String,
        val roadKeys: Set<String>,
        val section: String,
        val lane: String,
        val year: String,
    )

    private val byCityNumber: Map<String, List<Row>> by lazy {
        val rows = ArrayList<Row>()
        try {
            open()?.use { raw ->
                GZIPInputStream(raw).bufferedReader(Charsets.UTF_8).forEachLine { line ->
                    if (line.startsWith("#")) return@forEachLine
                    val f = line.split('\t')
                    if (f.size >= 12) {
                        rows.add(
                            Row(
                                f[0], f[1], f[2], f[3], f[4], f[5].split('|').filter { it.isNotEmpty() }.toSet(),
                                f[6], TaiwanMatch.fold(f[7]), f[8].split('|').filter { it.isNotEmpty() }.toSet(),
                                f[9], f[10], f[11],
                            ),
                        )
                    }
                }
            }
        } catch (e: java.io.IOException) {
            rows.clear()
        }
        rows.groupBy { it.city + "|" + it.number }
    }

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val a = TaiwanNationalMatch.parse(address ?: return null) ?: return null
        val best = byCityNumber[a.city + "|" + a.number].orEmpty()
            .filter { r ->
                val distOk = if (a.districtHan != null) r.district == a.districtHan else a.districtKey in r.distKeys
                val roadOk = if (a.road != null) r.road == a.road else a.roadKey in r.roadKeys
                distOk && roadOk && r.section == a.section && r.lane == a.lane && TaiwanNationalMatch.sameName(name, r.name)
            }
            .sortedWith(compareByDescending<Row> { it.year }.thenBy { it.grade })
            .firstOrNull() ?: return null
        InspectionMatcher.noteMatch(name, best.name, best.address)
        return toRecord(best)
    }

    internal fun toRecord(r: Row): InspectionRecord? {
        val word = GRADES[r.grade] ?: return null
        val text = "Hygiene grade: $word" + if (r.year.length == 4) " (${r.year})" else ""
        return InspectionRecord(
            AUTHORITY, InspectionStatus.PASS, text, text, word, "",
            listOf(InspectionEntry("", text, InspectionStatus.PASS, null)), PAGE, null, "CERTIFIED",
        )
    }

    internal fun size() = byCityNumber.values.sumOf { it.size }

    companion object {
        const val RESOURCE = "/app/vela/core/inspect/bulk_tw_fda.tsv.gz"
        const val AUTHORITY = "Taiwan FDA, food service hygiene grading"
        const val PAGE = "https://www.fda.gov.tw/TC/site.aspx?sid=2305"
        private val GRADES = mapOf("1" to "Excellent", "2" to "Good")
    }
}
