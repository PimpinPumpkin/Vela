package app.vela.core.safety

import app.vela.core.model.LatLng
import app.vela.core.util.scan
import java.io.ByteArrayInputStream
import java.nio.charset.Charset
import java.util.zip.ZipInputStream
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/**
 * Asia-Pacific + Middle East area sources (2026-11-30): New South Wales BOCSAR by LGA, Tokyo MPD by ward
 * (cho-chome rows summed), Israel Police by locality (Yeshuv), Hong Kong Police territory-wide. All four are
 * area sources (counts per district, scored through [SafetyScorer.scoreArea] with a local baseline); none
 * publishes point coordinates, so the privacy-offset check for point sources does not apply to this file.
 */
internal object ApacXlsx {
    private val SI = Regex("""<si>(.*?)</si>""", RegexOption.DOT_MATCHES_ALL)
    private val SI_TEXT = Regex("""<t(\s[^>]*)?/>|<t(\s[^>]*)?>(.*?)</t>""", RegexOption.DOT_MATCHES_ALL)
    /** Inflated bytes one sheet may stream through; the NSW sheet is about 5 MB. */
    const val MAX_INFLATED = 32 * 1024 * 1024

    private fun unesc(s: String) = s.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")

    fun strings(bytes: ByteArray): List<String> = try {
        ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
            var e = z.nextEntry
            while (e != null && e.name != "xl/sharedStrings.xml") e = z.nextEntry
            if (e == null) return emptyList()
            // The string table is held whole only up to XlsxScan's 16 MB string cap (the NSW table is about 0.1 MB).
            val xml = XlsxScan.readCapped(z, XlsxScan.MAX_STRINGS_BYTES)?.toString(Charsets.UTF_8) ?: return emptyList()
            // One entry per <si>: join rich-text runs; a self-closing <t/> is an empty run.
            SI.scan(xml).map { si ->
                val inner = si.groupValues[1]
                val sb = StringBuilder()
                for (m in SI_TEXT.scan(inner)) {
                    if (m.value.endsWith("/>")) continue
                    sb.append(unesc(m.groupValues[3]))
                }
                sb.toString()
            }.toList()
        }
    } catch (e: Exception) {
        emptyList()
    }

    /**
     * Every row of the first worksheet as positional cell text (shared strings resolved, missing cells empty). Streamed
     * row by row through [XlsxScan.forEachRow] (no whole-sheet String, no regex over the sheet), capped at
     * [MAX_INFLATED] bytes inflated and [XlsxScan.MAX_ROW_BYTES] per row.
     */
    fun sheetRows(bytes: ByteArray): List<List<String>> {
        val dict = strings(bytes)
        if (dict.isEmpty()) return emptyList()
        val out = ArrayList<List<String>>()
        try {
            ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
                var e = z.nextEntry
                while (e != null && e.name != "xl/worksheets/sheet1.xml") e = z.nextEntry
                if (e == null) return emptyList()
                val whole = XlsxScan.forEachRow(z, MAX_INFLATED.toLong(), XlsxScan.MAX_ROW_BYTES) { rowXml ->
                    val cells = XlsxScan.cells(rowXml)
                    if (cells.isEmpty()) return@forEachRow
                    val row = ArrayList<String>()
                    for (c in cells) {
                        if (c.col >= 0) while (row.size < c.col) row += ""
                        row += if (c.shared) dict.getOrElse(c.value.toIntOrNull() ?: -1) { "" } else unesc(c.value)
                    }
                    out += row
                }
                if (!whole) return emptyList()
            }
        } catch (e: Exception) {
            return emptyList()
        }
        return out
    }
}

/** Small bundled name tables ({"key":"English name"}): the Latin display names of areas whose figures come from a live source. */
internal object NameTables {
    private val cache = java.util.concurrent.ConcurrentHashMap<String, Map<String, String>>()

    fun load(resource: String): Map<String, String> = cache.getOrPut(resource) {
        val body = try {
            NameTables::class.java.getResourceAsStream("/app/vela/core/safety/$resource")?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
        } catch (e: Exception) { "" }
        val root = parseObject(body) ?: return@getOrPut emptyMap()
        root.mapNotNull { (k, v) -> v.str()?.let { k to it } }.toMap()
    }
}

/** Keyless reverse geocoder (OpenStreetMap Nominatim): suburb/city/ward names for area lookups, one request per assessment. */
internal object Nominatim {
    fun url(lat: Double, lng: Double, lang: String): String =
        "https://nominatim.openstreetmap.org/reverse?lat=${"%.6f".format(java.util.Locale.ROOT, lat)}&lon=${"%.6f".format(java.util.Locale.ROOT, lng)}&format=json&zoom=14"

    fun address(body: String?): JsonObject? {
        if (body == null) return null
        val root = parseObject(body) ?: return null
        return root["address"] as? JsonObject
    }

    fun headers(lang: String): Map<String, String> = mapOf("Accept-Language" to lang, "User-Agent" to app.vela.core.VelaConfig.VELA_UA)

    /** Hebrew/French-style loose key: spaces, hyphens and dashes dropped, so "תל־אביב–יפו" meets "תל אביב -יפו". */
    fun loose(s: String): String = s.replace(Regex("""[\s\u05BE\u2013\u2014-]+"""), "")

    suspend fun lookup(fetcher: SafetyFetcher, lat: Double, lng: Double, lang: String): JsonObject? =
        app.vela.core.data.NominatimGate.SHARED.pass { address(fetcher.get(url(lat, lng, lang), headers(lang))) }
}

/**
 * New South Wales, LGA level: the BOCSAR recorded-crime workbook (one row per LGA and offence type, ten July-June
 * years plus the latest year's rate per 100,000, keyless, 676 KB, cached a week) and the place's LGA from the NSW
 * Spatial Services administrative boundaries (layer 8, keyless point query). Residents come from each LGA's own
 * counts over its rate (the Dutch pattern); the reference is the same sums over every LGA per 1,000 of their
 * residents. BOCSAR offence names are English and run through [OffenceMapper] (robbery variants, steal from
 * person/motor vehicle, assault, weapons offences all map; burglary, fraud, drugs map to nothing and are untracked).
 */
class NswBocsSource(
    private val fetcher: SafetyFetcher,
    private val clock: () -> Long = System::currentTimeMillis,
) : SafetySource {
    override val id = "nsw-bocsar"
    override val attribution = "NSW Bureau of Crime Statistics and Research, recorded crime by LGA; LGA boundaries: NSW Spatial Services"

    private class Cached(val atMs: Long, val rows: List<List<String>>)

    @Volatile private var cached: Cached? = null

    internal fun lgaUrl(lat: Double, lng: Double): String {
        val f = { d: Double -> "%.6f".format(java.util.Locale.ROOT, d) }
        return "$LOOKUP/query?where=${enc("1=1")}&geometry=${f(lng)},${f(lat)}&geometryType=esriGeometryPoint&inSR=4326" +
            "&spatialRel=esriSpatialRelIntersects&outFields=lganame&returnGeometry=false&f=json"
    }

    internal suspend fun lgaAt(lat: Double, lng: Double): String? {
        val feats = fetcher.get(lgaUrl(lat, lng))?.let { parseObject(it) }?.get("features") as? JsonArray ?: return null
        return ((feats.firstOrNull() as? JsonObject)?.get("attributes") as? JsonObject)?.s("lganame")?.takeIf { it.isNotBlank() }
    }

    private suspend fun rows(): List<List<String>>? {
        cached?.takeIf { clock() - it.atMs in 0 until CACHE_MS }?.let { return it.rows }
        val bytes = fetcher.getBytes(FILE_URL) ?: return null
        if (bytes.size > MAX_BYTES) return null
        val rows = ApacXlsx.sheetRows(bytes).takeIf { it.size > 4 } ?: return null
        cached = Cached(clock(), rows)
        return rows
    }

    internal fun parse(rows: List<List<String>>, wantLga: String?): AreaData? {
        if (rows.size < 4) return null
        val header = rows[2]
        val rateCol = header.indexOfFirst { it.startsWith("Rate per 100,000") }.takeIf { it >= 2 } ?: return null
        val countCol = rateCol - 1
        val period = header[countCol].takeIf { it.isNotBlank() } ?: return null
        val counts = HashMap<SafetyCategory, Int>()
        val seen = HashMap<SafetyCategory, MutableSet<String>>()
        var residents: Int? = null
        var bestResidentsN = -1
        var sawWant = false
        val natCounts = HashMap<SafetyCategory, Long>()
        val natPop = HashMap<String, Pair<Int, Int>>()
        for (r in rows.subList(3, rows.size)) {
            val lga = r.getOrNull(0) ?: continue
            if (lga.isBlank()) continue
            val offence = r.getOrNull(1) ?: continue
            if (offence.isBlank()) continue
            val cat = OffenceMapper.map(offence)?.category ?: continue
            val n = r.getOrNull(countCol)?.replace(",", "")?.toDoubleOrNull()?.toInt() ?: continue
            val isWant = wantLga != null && lga.equals(wantLga, ignoreCase = true)
            if (isWant) sawWant = true
            val rate = r.getOrNull(rateCol)?.takeIf { it != "nc" }?.replace(",", "")?.toDoubleOrNull()
            val res = if (rate != null && rate > 0 && n > 0) (n / rate * 100_000).toInt() else null
            if (res != null) {
                natCounts.merge(cat, n.toLong(), Long::plus)
                // One population estimate per LGA (the max-n row's), not one per offence row.
                val prev = natPop[lga.lowercase()]
                if (prev == null || n > prev.first) natPop[lga.lowercase()] = n to res
                if (isWant) {
                    counts.merge(cat, n, Int::plus)
                    seen.getOrPut(cat) { HashSet() } += offence
                    if (n > bestResidentsN) {
                        bestResidentsN = n
                        residents = res
                    }
                }
            } else if (n > 0) {
                // A withheld rate ("nc") still counts nationally; locally it cannot give residents.
                natCounts.merge(cat, n.toLong(), Long::plus)
                if (isWant) {
                    counts.merge(cat, n, Int::plus)
                    seen.getOrPut(cat) { HashSet() } += offence
                }
            }
        }
        var natResidents = 0L
        for ((_, pr) in natPop) natResidents += pr.second
        if (natResidents <= 0 || natCounts.isEmpty()) return null
        if (wantLga == null || !sawWant || (residents ?: 0) <= 0) return null
        // Published-zero stays tracked: a category measured nationally but absent locally is 0, not unknown.
        for (c in natCounts.keys) counts.putIfAbsent(c, 0)
        val reference = natCounts.mapValues { (_, n) -> n * 1000.0 / natResidents }
        val name = rows.subList(3, rows.size).firstOrNull { it.getOrNull(0)?.equals(wantLga, ignoreCase = true) == true }?.getOrNull(0) ?: wantLga
        return AreaData(id, name, AreaUnit.MUNICIPALITY, counts, residents, reference, "the New South Wales rate", period, natCounts.keys.toSet())
    }

    override suspend fun load(req: SafetyRequest): SafetyData? {
        val lga = lgaAt(req.center.lat, req.center.lng) ?: return null
        return parse(rows() ?: return null, lga)
    }

    companion object {
        const val FILE_URL = "https://bocsar.nsw.gov.au/content/dam/dcj/bocsar/documents/open-datasets/LGA_trends.xlsx"
        const val LOOKUP = "https://portal.spatial.nsw.gov.au/server/rest/services/NSW_Administrative_Boundaries_Theme/FeatureServer/8"
        const val CACHE_MS = 7L * 24 * 3_600_000
        const val MAX_BYTES = 8 * 1024 * 1024
    }
}

/**
 * Tokyo, ward level: the Metropolitan Police Department's annual cho-chome file (R7 = 2025, Shift-JIS, 502 KB,
 * cached a week) summed to wards and cities, with ward populations from the metropolitan statistics bureau's
 * quarterly CSV (7 KB, same cache). The place's ward comes from Nominatim (Japanese); the reference is the same
 * ward sums over Tokyo's 14.08 M residents. Column names are Japanese and mapped in [WARDS] by header text, so the
 * English-only rule holds: no Japanese text ever reaches a notice. Other prefectures publish no equivalent
 * open-data CSV (Osaka's page links no CSV, Kanagawa's URL 404s), so Tokyo only.
 */
class TokyoMpdSource(
    private val fetcher: SafetyFetcher,
    private val clock: () -> Long = System::currentTimeMillis,
) : SafetySource {
    override val id = "tokyo-mpd"
    override val attribution = "Tokyo Metropolitan Police Department, crimes by neighborhood"

    private class Files(val atMs: Long, val crime: List<List<String>>, val pop: Map<String, Int>)

    @Volatile private var files: Files? = null

    private fun splitCsvLine(line: String): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var quoted = false
        for (ch in line) {
            when {
                ch == '"' -> quoted = !quoted
                ch == ',' && !quoted -> {
                    out += sb.toString()
                    sb.clear()
                }
                else -> sb.append(ch)
            }
        }
        out += sb.toString()
        return out
    }

    internal fun parseCsv(body: String): List<List<String>> = body.lineSequence().filter { it.isNotBlank() }.map { splitCsvLine(it) }.toList()

    internal fun wardOf(chome: String): String? {
        var s = chome
        if (s.startsWith("西多摩郡")) s = s.removePrefix("西多摩郡")
        Regex("""^(.+?[区市])""").find(s)?.let { return it.groupValues[1] }
        return Regex("""^(.+?[町村])""").find(s)?.groupValues?.get(1)
    }

    /** Longest population-table key prefixing the row address (after stripping Nishitama county). */
    internal fun wardOf(chome: String, pop: Map<String, Int>): String? {
        var s = chome
        if (s.startsWith("西多摩郡")) s = s.removePrefix("西多摩郡")
        var best: String? = null
        for (k in pop.keys) if (s.startsWith(k) && (best == null || k.length > best.length)) best = k
        return best ?: wardOf(s)
    }

    private suspend fun files(): Files? {
        files?.takeIf { clock() - it.atMs in 0 until CACHE_MS }?.let { return it }
        val crimeBytes = fetcher.getBytes(CRIME_URL) ?: return null
        if (crimeBytes.size > MAX_BYTES) return null
        val crime: List<List<String>> = try {
            parseCsv(crimeBytes.toString(Charset.forName("Windows-31J")))
        } catch (e: Exception) {
            return null
        }.takeIf { it.size > 2 } ?: return null
        val popBody = fetcher.get(POP_URL) ?: return null
        val pop = HashMap<String, Int>()
        for ((i, line) in popBody.lineSequence().filter { it.isNotBlank() }.withIndex()) {
            if (i == 0) continue
            val p = splitCsvLine(line)
            val name = p.getOrNull(2) ?: continue
            if (name == "総数" || name == "区部" || name == "市部" || name == "郡部" || name == "島部") continue
            val n = p.getOrNull(4)?.replace(",", "")?.toIntOrNull() ?: continue
            if (n > 0) pop[name] = n
        }
        if (pop.isEmpty()) return null
        return Files(clock(), crime, pop).also { files = it }
    }

    internal fun parse(crime: List<List<String>>, pop: Map<String, Int>, wantWard: String, displayName: String = wantWard): AreaData? {
        val header = crime[0]
        fun col(vararg names: String): List<Int> = names.mapNotNull { n -> header.indexOf(n).takeIf { it >= 0 } }
        val robbery = col("凶悪犯強盗")
        val violence = col("凶悪犯その他", "粗暴犯暴行", "粗暴犯傷害", "粗暴犯脅迫", "粗暴犯恐喝")
        val vehicle = col("非侵入窃盗自動車盗", "非侵入窃盗オートバイ盗", "非侵入窃盗車上ねらい")
        val bike = col("非侵入窃盗自転車盗")
        val person = col("非侵入窃盗すり", "非侵入窃盗ひったくり")
        val weapons = col("粗暴犯凶器準備集合")
        if (robbery.isEmpty() || violence.isEmpty() || vehicle.isEmpty()) return null
        val counts = HashMap<SafetyCategory, Long>()
        val nat = HashMap<SafetyCategory, Long>()
        var natResidents = 0L
        // Wards present in the population table; every crime row belongs to exactly one.
        for ((ward, residents) in pop) natResidents += residents
        fun add(row: List<String>, into: MutableMap<SafetyCategory, Long>) {
            fun sum(cols: List<Int>): Long = cols.sumOf { row.getOrNull(it)?.replace(",", "")?.toLongOrNull() ?: 0L }
            val parts = mapOf(
                SafetyCategory.ROBBERY to sum(robbery), SafetyCategory.VIOLENCE to sum(violence),
                SafetyCategory.VEHICLE to sum(vehicle), SafetyCategory.BIKE_THEFT to sum(bike),
                SafetyCategory.THEFT_PERSON to sum(person), SafetyCategory.WEAPONS to sum(weapons),
            )
            for ((c, n) in parts) if (n > 0) into.merge(c, n, Long::plus)
        }
        var sawWant = false
        for (row in crime.subList(1, crime.size)) {
            val w = row.getOrNull(0)?.let { wardOf(it, pop) } ?: continue
            if (w !in pop) continue
            add(row, nat)
            if (w == wantWard) { sawWant = true; add(row, counts) }
        }
        if (nat.isEmpty() || natResidents <= 0 || !sawWant) return null
        val residents = pop[wantWard] ?: return null
        // Published-zero stays tracked: a category measured across Tokyo but absent in this ward is 0.
        for (c in nat.keys) counts.putIfAbsent(c, 0L)
        if (counts.isEmpty()) return null
        val reference = nat.mapValues { (_, n) -> n * 1000.0 / natResidents }
        return AreaData(
            id, displayName, AreaUnit.MUNICIPALITY, counts.mapValues { it.value.toInt() }, residents,
            reference, "the Tokyo rate", "2025", nat.keys.toSet(),
        )
    }

    override suspend fun load(req: SafetyRequest): SafetyData? {
        val f = files() ?: return null
        val addr = Nominatim.lookup(fetcher, req.center.lat, req.center.lng, "ja") ?: return null
        val ward = (addr["city"] ?: addr["town"] ?: addr["village"])?.str() ?: return null
        if (ward !in f.pop) return null
        // The source keeps answering at ward level; only the name is English: the bundled ward romaji, else a neutral word.
        val display = NameTables.load("jp_tokyo_wards.json")[ward] ?: "Tokyo (municipality)"
        return parse(f.crime, f.pop, ward, display)
    }

    companion object {
        const val CRIME_URL = "https://www.keishicho.metro.tokyo.lg.jp/about_mpd/jokyo_tokei/jokyo/ninchikensu.files/R7.csv"
        const val POP_URL = "https://www.toukei.metro.tokyo.lg.jp/juukiy/2026/jy26qv0100.csv"
        const val CACHE_MS = 7L * 24 * 3_600_000
        const val MAX_BYTES = 8 * 1024 * 1024
    }
}

/**
 * Israel, locality (Yeshuv) level: the Police case file on data.gov.il (2025 resource, one row per offence with a
 * statistical offence type; keyless CKAN) counted server-side per type with limit=0 (a full city's rows would be
 * megabytes, so rows are never downloaded), the locality's CBS code and 2022-census population from the CBS
 * locality table, and the place's locality from Nominatim (Hebrew, loosely matched). The national reference per
 * 1,000 of the 9.59 M census residents was measured 2026-11-30 and is pinned below (Queensland precedent).
 */
class IsraelPoliceSource(
    private val fetcher: SafetyFetcher,
    private val clock: () -> Long = System::currentTimeMillis,
) : SafetySource {
    override val id = "il-police"
    override val attribution = "Israel Police via data.gov.il; population: Israel Central Bureau of Statistics 2022 Census"

    private class Localities(val atMs: Long, val byName: Map<String, Pair<Int, Int>>)

    @Volatile private var localities: Localities? = null

    internal fun countsUrl(yCode: Int, tCode: Int): String {
        val filters = enc("""{"YeshuvKod":$yCode,"StatisticTypeKod":$tCode}""")
        return "$DATASTORE?resource_id=$CRIME_RESOURCE&filters=$filters&limit=0"
    }

    internal fun countOf(body: String?): Int? {
        val root = body?.let { parseObject(it) } ?: return null
        val result = root["result"] as? JsonObject ?: return null
        return result["total"].dbl()?.toInt()
    }

    private suspend fun localities(): Map<String, Pair<Int, Int>>? {
        localities?.takeIf { clock() - it.atMs in 0 until CACHE_MS }?.let { return it.byName }
        val body = fetcher.get("$DATASTORE?resource_id=$POP_RESOURCE&limit=1500") ?: return null
        val records = (parseObject(body)?.get("result") as? JsonObject)?.get("records") as? JsonArray ?: return null
        val map = HashMap<String, Pair<Int, Int>>()
        for (e in records) {
            val o = e as? JsonObject ?: continue
            val code = o["LocalityCode"].dbl()?.toInt() ?: continue
            val name = o.s("LocNameHeb") ?: continue
            val pop = o.s("Total_Population")?.replace(",", "")?.toIntOrNull()?.takeIf { it > 0 } ?: continue
            map[Nominatim.loose(name)] = code to pop
        }
        if (map.isEmpty()) return null
        localities = Localities(clock(), map)
        return map
    }

    override suspend fun load(req: SafetyRequest): SafetyData? {
        val addr = Nominatim.lookup(fetcher, req.center.lat, req.center.lng, "he") ?: return null
        val city = (addr["city"] ?: addr["town"] ?: addr["village"] ?: addr["municipality"])?.str()?.takeIf { it.isNotBlank() } ?: return null
        val table = localities() ?: return null
        val (code, residents) = table[Nominatim.loose(city)] ?: return null
        // The English name comes from the bundled CBS locality list by the code the source holds, never from the geocoder.
        val display = NameTables.load("il_localities_en.json")[code.toString()] ?: "Israel (locality)"
        val gate = Semaphore(4)
        // A missing answer is never 0: a type that fails drops its whole category.
        val fetched: List<Pair<Int, Int?>> = coroutineScope {
            TYPES.keys.map { type ->
                async {
                    gate.withPermit { type to countOf(fetcher.get(countsUrl(code, type))) }
                }
            }.awaitAll()
        }
        val byCat = HashMap<SafetyCategory, MutableList<Int?>>()
        for ((type, n) in fetched) byCat.getOrPut(TYPES.getValue(type)) { ArrayList() } += n
        val counts = HashMap<SafetyCategory, Int>()
        for ((cat, ns) in byCat) {
            if (ns.any { it == null }) continue
            counts[cat] = ns.sumOf { it!! }
        }
        if (counts.isEmpty()) return null
        return AreaData(id, display, AreaUnit.MUNICIPALITY, counts, residents, NATIONAL_PER_1000, "the Israeli national rate", "2025", counts.keys.toSet())
    }

    companion object {
        const val DATASTORE = "https://data.gov.il/api/3/action/datastore_search"
        const val CRIME_RESOURCE = "e311b6a1-be5a-4a82-8298-f3afbee07b6b"
        const val POP_RESOURCE = "38207cf8-afe2-48ed-a3b0-c8f70c796015"
        const val CACHE_MS = 30L * 24 * 3_600_000

        /** StatisticTypeKod to category (Hebrew offence names; English categories only reach the app). */
        val TYPES: Map<Int, SafetyCategory> = mapOf(
            301 to SafetyCategory.VIOLENCE, 302 to SafetyCategory.VIOLENCE, 303 to SafetyCategory.VIOLENCE,
            305 to SafetyCategory.VIOLENCE, 306 to SafetyCategory.VIOLENCE, 307 to SafetyCategory.VIOLENCE,
            308 to SafetyCategory.VIOLENCE, 401 to SafetyCategory.VIOLENCE, 403 to SafetyCategory.VIOLENCE,
            404 to SafetyCategory.VIOLENCE, 405 to SafetyCategory.VIOLENCE, 406 to SafetyCategory.VIOLENCE,
            407 to SafetyCategory.VIOLENCE, 410 to SafetyCategory.VIOLENCE, 412 to SafetyCategory.VIOLENCE,
            701 to SafetyCategory.ROBBERY, 702 to SafetyCategory.ROBBERY, 704 to SafetyCategory.ROBBERY,
            711 to SafetyCategory.VEHICLE, 712 to SafetyCategory.VEHICLE, 723 to SafetyCategory.VEHICLE,
            713 to SafetyCategory.BIKE_THEFT, 714 to SafetyCategory.THEFT_PERSON, 722 to SafetyCategory.THEFT_PERSON,
            223 to SafetyCategory.WEAPONS,
        )

        /** 2025 national counts per 1,000 of 9,593,408 residents (measured 2026-11-30). */
        val NATIONAL_PER_1000: Map<SafetyCategory, Double> = mapOf(
            SafetyCategory.VIOLENCE to 6.456, SafetyCategory.ROBBERY to 0.1461, SafetyCategory.VEHICLE to 3.308,
            SafetyCategory.BIKE_THEFT to 0.5893, SafetyCategory.THEFT_PERSON to 0.07788, SafetyCategory.WEAPONS to 0.02158,
        )
    }
}

/**
 * Hong Kong, territory level: the Police "Police in Figures" JSON (annual to 2024, English labels, keyless,
 * 97 KB, cached a month) gives territory counts plus per-100,000 rates (residents derived Dutch-style); the
 * reference is the world median rate from the bundled UNODC/Eurostat table. District tables are a JS page with
 * no data endpoint, so the territory is the finest honest unit.
 */
class HkPifSource(
    private val fetcher: SafetyFetcher,
    private val clock: () -> Long = System::currentTimeMillis,
) : SafetySource {
    override val id = "hk-pif"
    override val attribution = "Hong Kong Police Force; peer rates: UNODC and Eurostat via crimewatches.com"

    private class Cached(val atMs: Long, val body: String)

    @Volatile private var cached: Cached? = null

    internal fun parse(body: String): AreaData? {
        val root = parseObject(body) ?: return null
        val year = root.keys.filter { it.all { c -> c.isDigit() } }.maxOrNull() ?: return null
        val items = root[year] as? JsonObject ?: return null
        fun num(vararg match: Pair<String, String?>): Int? {
            for ((_, v) in items) {
                val o = v as? JsonObject ?: continue
                if (match.all { (k, want) -> o.s(k) == want }) {
                    return o.s("Count")?.replace(" ", "")?.replace(",", "")?.toIntOrNull()
                }
            }
            return null
        }
        // Summary rows have no Item EN; sub-items (per-100k rate, detection rate, robbery types) do.
        val violent = num("Sub-cat EN" to "Violent crime", "Item EN" to null)
        val popRate = num("Sub-cat EN" to "Overall crime", "Item EN" to "Overall crime per 100 000 population")
        val popCount = items.values.mapNotNull { (it as? JsonObject)?.takeIf { o -> o.s("Sub-cat EN") == "Overall crime" && o.s("Item EN") == null }?.s("Count")?.replace(" ", "")?.replace(",", "")?.toIntOrNull() }.firstOrNull()
        val residents2 = if (popCount != null && popRate != null && popRate > 0) (popCount.toDouble() / popRate * 100_000).toInt() else null
        val counts = HashMap<SafetyCategory, Int>()
        val tracked = HashSet<SafetyCategory>()
        violent?.let { counts[SafetyCategory.VIOLENCE] = it; tracked += SafetyCategory.VIOLENCE }
        num("Sub-cat EN" to "Robbery", "Item EN" to null)?.let { counts[SafetyCategory.ROBBERY] = it; tracked += SafetyCategory.ROBBERY }
        val pick = num("Item EN" to "Pickpocketing")
        val snatch = num("Item EN" to "Snatching")
        if (pick != null && snatch != null) { counts[SafetyCategory.THEFT_PERSON] = pick + snatch; tracked += SafetyCategory.THEFT_PERSON }
        num("Item EN" to "Missing motor vehicles")?.let { counts[SafetyCategory.VEHICLE] = it; tracked += SafetyCategory.VEHICLE }
        if (tracked.isEmpty() || (residents2 ?: 0) <= 0) return null
        val medians = SafetyWorld.worldMedians()
        val reference = HashMap<SafetyCategory, Double>()
        for (c in tracked) medians[c]?.let { reference[c] = it / 100.0 }
        if (reference.isEmpty()) return null
        return AreaData(id, "Hong Kong", AreaUnit.MUNICIPALITY, counts, residents2, reference, "the world median rate", year, tracked)
    }

    /** True when the reverse-geocoded address is Hong Kong (ISO CN-HK, else a Hong Kong city/region name). */
    internal fun isHongKong(addr: JsonObject): Boolean {
        val iso = listOf("ISO3166-2-lvl3", "ISO3166-2-lvl4", "ISO3166-2-lvl5", "ISO3166-2-lvl6")
            .mapNotNull { addr[it]?.str() }
        if (iso.any { it.equals("CN-HK", ignoreCase = true) || it.uppercase().startsWith("CN-HK") }) return true
        val names = listOf("city", "town", "village", "municipality", "region", "state", "county", "state_district")
            .mapNotNull { addr[it]?.str()?.lowercase() }
        return names.any { it == "hong kong" || it.contains("hong kong") }
    }

    override suspend fun load(req: SafetyRequest): SafetyData? {
        // Territory source: answer only for points inside Hong Kong (the profile box also covers Shenzhen).
        val addr = Nominatim.lookup(fetcher, req.center.lat, req.center.lng, "en") ?: return null
        if (!isHongKong(addr)) return null
        cached?.takeIf { clock() - it.atMs in 0 until CACHE_MS }?.let { return parse(it.body) }
        val body = fetcher.get(PIF_URL) ?: return null
        cached = Cached(clock(), body)
        return parse(body)
    }

    companion object {
        const val PIF_URL = "https://www.police.gov.hk/info/psi/police-in-figures-crimes.json"
        const val CACHE_MS = 30L * 24 * 3_600_000
    }
}
