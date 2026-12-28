package app.vela.core.safety

import java.io.ByteArrayInputStream
import java.time.LocalDate
import java.util.Locale
import java.util.zip.ZipInputStream
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/**
 * Western Australia, police district level, read from the state's own site when a place there is opened. The site's terms allow
 * personal use of its figures, so no figure is bundled: the phone reads WA Police Force's monthly workbook (3.7 MB, one sheet
 * per district) and keeps the newest twelve months of each district in memory for [CACHE_MS]. The district of a place is a point
 * query to the state's boundary service. Only [RESIDENTS] is in the code: the Australian Bureau of Statistics' estimate for 2024,
 * summed by district. Violence = homicide, recent sexual offenses and assault; vehicle = theft of and from a vehicle; theft =
 * every kind of stealing. The reference is the rate of the fifteen districts together. Any failure is no data, and the place
 * reads the country's figure.
 */
class WaPoliceSource(
    private val fetcher: SafetyFetcher,
    private val clock: () -> Long = System::currentTimeMillis,
) : SafetySource {
    override val id = "au-wa"
    override val attribution = "WA Police Force crime time series; Australian Bureau of Statistics, residents (CC BY 4.0)"

    /** Twelve months of one district. */
    internal class Counts(val violence: Int, val robbery: Int, val vehicle: Int, val theft: Int)
    internal class Year(val label: String, val byDistrict: Map<String, Counts>)

    private val lock = Mutex()
    @Volatile private var year: Pair<Long, Year>? = null

    override suspend fun load(req: SafetyRequest): SafetyData? {
        val key = districtAt(req.center.lat, req.center.lng) ?: return null
        val residents = RESIDENTS[key] ?: return null
        val y = year() ?: return null
        val mine = y.byDistrict[key] ?: return null
        val all = y.byDistrict.values
        val total = y.byDistrict.keys.sumOf { RESIDENTS.getValue(it) }
        fun rate(of: (Counts) -> Int) = all.sumOf(of) * 1000.0 / total
        val counts = mapOf(
            SafetyCategory.VIOLENCE to mine.violence, SafetyCategory.ROBBERY to mine.robbery,
            SafetyCategory.VEHICLE to mine.vehicle, SafetyCategory.THEFT_PERSON to mine.theft,
        )
        val reference = mapOf(
            SafetyCategory.VIOLENCE to rate { it.violence }, SafetyCategory.ROBBERY to rate { it.robbery },
            SafetyCategory.VEHICLE to rate { it.vehicle }, SafetyCategory.THEFT_PERSON to rate { it.theft },
        )
        val name = key.lowercase(Locale.ROOT).replace(Regex("(^|[ -])[a-z]")) { it.value.uppercase(Locale.ROOT) } + " District"
        return AreaData(id, name, AreaUnit.REGION, counts, residents, reference, "the Western Australian rate", y.label, generalTheft = true, compare = true)
    }

    private suspend fun districtAt(lat: Double, lng: Double): String? {
        val f = { d: Double -> String.format(Locale.ROOT, "%.5f", d) }
        val body = fetcher.get(
            "$BOUNDARIES/query?geometry=${f(lng)},${f(lat)}&geometryType=esriGeometryPoint&inSR=4326" +
                "&spatialRel=esriSpatialRelIntersects&outFields=district&returnGeometry=false&f=json",
        ) ?: return null
        val hit = (parseObject(body)?.get("features") as? JsonArray)?.firstOrNull() as? JsonObject
        return (hit?.get("attributes") as? JsonObject)?.s("district")?.trim()?.uppercase(Locale.ROOT)
    }

    private suspend fun year(): Year? {
        fresh()?.let { return it }
        return lock.withLock {
            fresh() ?: fetcher.getBytes(WORKBOOK)?.let { parse(it) }?.also { year = clock() to it }
        }
    }

    private fun fresh(): Year? = year?.takeIf { clock() - it.first in 0 until CACHE_MS }?.second

    /** The newest twelve months of every district sheet; null unless all fifteen are there and end in one month. */
    internal fun parse(bytes: ByteArray): Year? {
        val dict = ApacXlsx.strings(bytes)
        val sheets = sheetFiles(bytes)
        if (dict.isEmpty() || sheets.size != RESIDENTS.size) return null
        val counts = HashMap<String, Counts>()
        val ends = HashSet<LocalDate>()
        try {
            ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
                while (true) {
                    val key = sheets[(z.nextEntry ?: break).name] ?: continue
                    val (end, c) = district(z, dict) ?: return null
                    ends += end
                    counts[key] = c
                }
            }
        } catch (e: Exception) {
            return null
        }
        if (counts.size != RESIDENTS.size || ends.size != 1) return null
        val end = ends.first()
        return Year("${SafetyScorer.monthLabel(end.minusMonths(11))} to ${SafetyScorer.monthLabel(end)}", counts)
    }

    private fun district(sheet: java.io.InputStream, dict: List<String>): Pair<LocalDate, Counts>? {
        var columns: List<List<Int>>? = null
        val last = ArrayDeque<Pair<LocalDate, List<Int>>>()
        val whole = XlsxScan.forEachRow(sheet, MAX_SHEET, XlsxScan.MAX_ROW_BYTES) { xml ->
            val cells = XlsxScan.cells(xml)
            fun text(c: XlsxScan.Cell) = (if (c.shared) dict.getOrNull(c.value.toIntOrNull() ?: -1).orEmpty() else c.value).trim()
            val cols = columns
            if (cols == null) {
                if (cells.firstOrNull()?.let(::text) == "Month and Year") {
                    fun col(head: String) = cells.firstOrNull { text(it).startsWith(head) }?.col
                    val found = HEADS.map { group -> group.map { col(it) ?: return@forEachRow } }
                    columns = found
                }
                return@forEachRow
            }
            val day = cells.firstOrNull()?.takeIf { it.col == 0 && !it.shared }?.value?.toDoubleOrNull()?.toLong() ?: return@forEachRow
            val byCol = cells.associate { it.col to (it.value.toDoubleOrNull()?.toInt() ?: 0) }
            last.addLast(EXCEL_ZERO.plusDays(day) to cols.map { g -> g.sumOf { byCol[it] ?: 0 } })
            if (last.size > 12) last.removeFirst()
        }
        if (!whole || last.size != 12) return null
        fun sum(i: Int) = last.sumOf { it.second[i] }
        return last.last().first to Counts(sum(0), sum(1), sum(2), sum(3))
    }

    /** Zip entry name to district, for the sheets named "<district> District". */
    private fun sheetFiles(bytes: ByteArray): Map<String, String> {
        var book = ""
        var rels = ""
        try {
            ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
                while (book.isEmpty() || rels.isEmpty()) {
                    val e = z.nextEntry ?: break
                    if (e.name == "xl/workbook.xml") book = XlsxScan.readCapped(z, MAX_PART)?.toString(Charsets.UTF_8).orEmpty()
                    if (e.name == "xl/_rels/workbook.xml.rels") rels = XlsxScan.readCapped(z, MAX_PART)?.toString(Charsets.UTF_8).orEmpty()
                }
            }
        } catch (e: Exception) {
            return emptyMap()
        }
        fun attr(tag: String, name: String) = Regex("""\s$name="([^"]*)"""").find(tag)?.groupValues?.get(1)
        val files = Regex("<Relationship [^>]*>").findAll(rels).mapNotNull { m -> attr(m.value, "Id")?.let { id -> attr(m.value, "Target")?.let { id to it } } }.toMap()
        return Regex("<sheet [^>]*>").findAll(book).mapNotNull { m ->
            val key = attr(m.value, "name")?.trim()?.takeIf { it.endsWith(" District") }?.removeSuffix(" District")?.uppercase(Locale.ROOT)
            val file = files[attr(m.value, "r:id")]
            if (key == null || key !in RESIDENTS || file == null) null else "xl/${file.removePrefix("/xl/")}" to key
        }.toMap()
    }

    companion object {
        const val WORKBOOK = "https://www.wa.gov.au/media/48429/download"
        const val BOUNDARIES = "https://public-services.slip.wa.gov.au/public/rest/services/SLIP_Public_Services/Boundaries/MapServer/19"
        const val CACHE_MS = 7L * 24 * 3_600_000
        private const val MAX_SHEET = 8L * 1024 * 1024
        private const val MAX_PART = 256 * 1024
        private val EXCEL_ZERO: LocalDate = LocalDate.of(1899, 12, 30)

        /** Header starts summed into violence, robbery, vehicle and theft. "Stealing Total" does not hold the vehicles themselves. */
        private val HEADS = listOf(
            listOf("Homicide Total", "Recent Sexual Offence", "Assault (Family) Total", "Assault (Non-Family) Total"),
            listOf("Robbery Total"),
            listOf("Stealing of Motor Vehicle", "Stealing From Motor Vehicle"),
            listOf("Stealing Total", "Stealing of Motor Vehicle"),
        )

        /** Residents by police district: ABS estimated resident population 2024 (CC BY 4.0) of the statistical areas whose center lies in it. */
        internal val RESIDENTS: Map<String, Int> = mapOf(
            "JOONDALUP" to 412_790, "MANDURAH" to 333_085, "MIRRABOOKA" to 325_033, "FREMANTLE" to 316_068, "MIDLAND" to 296_570,
            "ARMADALE" to 278_076, "CANNINGTON" to 245_917, "SOUTH WEST" to 207_015, "PERTH" to 187_138, "GREAT SOUTHERN" to 86_576,
            "MID WEST-GASCOYNE" to 69_549, "PILBARA" to 61_201, "WHEATBELT" to 61_000, "GOLDFIELDS-ESPERANCE" to 57_943, "KIMBERLEY" to 40_186,
        )
    }
}
