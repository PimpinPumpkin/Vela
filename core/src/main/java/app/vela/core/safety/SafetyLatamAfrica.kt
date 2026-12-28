package app.vela.core.safety

import app.vela.core.model.LatLng
import app.vela.core.model.LatLngBounds
import app.vela.core.util.scan
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import java.io.ByteArrayInputStream
import java.time.LocalDate
import java.util.zip.ZipInputStream

private fun box(s: Double, w: Double, n: Double, e: Double) = LatLngBounds(s, w, n, e)
private fun inBox(p: LatLng, b: LatLngBounds) = p.lat in b.south..b.north && p.lng in b.west..b.east

/**
 * Colombia, municipality level: three of the Policia Nacional tables on the national open-data portal
 * (datos.gov.co, Socrata, keyless): intentional homicide [HOMICIDE], theft from persons [THEFT_PERSON] and
 * vehicle theft [VEHICLE]. Every row carries the 5-digit DIVIPOLA municipality code, so each covered city is
 * a fixed code and one small aggregate query per table answers a place (monthly sums, grouped server-side).
 * All three tables run to Oct 2026 (verified 2026-11-30). The reference is the national 12-month sum per
 * 1,000 residents (World Bank 2025 population 53,425,635), measured the same day. Residents are the latest
 * DANE figure per city (Bogota 2024 projection, the rest CNPV 2018 / 2023 as noted). No point coordinates are
 * published, so this is an area source: the whole municipality.
 */
class ColombiaSource(private val fetcher: SafetyFetcher) : SafetySource {
    override val id = "co-policia"
    override val attribution = "Policia Nacional de Colombia, datos.gov.co (CC BY-SA 4.0)"

    class City(val code: String, val name: String, val residents: Int, val box: LatLngBounds)

    private fun ym(d: LocalDate) = "%04d-%02d".format(java.util.Locale.US, d.year, d.monthValue)

    private fun aggUrl(dataset: String, code: String, from: String, to: String): String {
        val where = "cod_muni='$code' AND fecha_hecho>='$from' AND fecha_hecho<='$to'"
        return "https://www.datos.gov.co/resource/$dataset.json?" +
            "\$select=${enc("date_trunc_ym(fecha_hecho) as ym,sum(cantidad) as n")}&\$where=${enc(where)}&\$group=${enc("ym")}&\$order=${enc("ym")}&\$limit=24"
    }

    private fun parseYm(body: String?): Map<String, Int>? {
        val rows = body?.let { parseArray(it) } ?: return null
        val out = HashMap<String, Int>()
        for (e in rows) {
            val o = e as? JsonObject ?: continue
            val m = o.s("ym")?.takeIf { it.length >= 7 }?.substring(0, 7) ?: continue
            out.merge(m, o["n"].dbl()?.toInt() ?: continue, Int::plus)
        }
        return out
    }

    override suspend fun load(req: SafetyRequest): SafetyData? {
        val city = CITIES.values.firstOrNull { inBox(req.center, it.box) } ?: return null
        // The 12 months ending with the window (the tables ran to Oct 2026 when read, so Nov 2026 is absent).
        val want = (1..12).map { ym(req.window.end.minusMonths(it.toLong())) }.toSet()
        val wantFrom = want.min() ?: return null
        val wantTo = want.max() ?: return null
        val from = "$wantFrom-01"
        val to = req.window.end.toString()
        val hom = parseYm(fetcher.get(aggUrl(HOMICIDE, city.code, from, to))) ?: return null
        val per = parseYm(fetcher.get(aggUrl(HURTO_PERSONAS, city.code, from, to))) ?: return null
        val veh = parseYm(fetcher.get(aggUrl(HURTO_VEHICULOS, city.code, from, to))) ?: return null
        fun sum(m: Map<String, Int>): Int = want.filter { it >= wantFrom }.sumOf { m[it] ?: 0 }
        // One lagging (or empty) table must not emit a zero for its category: every table
        // needs at least 9 of the 12 months. A partial year is still scored, but the
        // national reference is scaled to the months actually covered, with their labels.
        fun cov(m: Map<String, Int>): Int = want.count { (m[it] ?: 0) > 0 }
        if (cov(hom) < 9 || cov(per) < 9 || cov(veh) < 9) return null
        val covered = want.filter { (hom[it] ?: 0) + (per[it] ?: 0) + (veh[it] ?: 0) > 0 }.sorted()
        if (covered.size < 9) return null
        val counts = HashMap<SafetyCategory, Int>()
        counts[SafetyCategory.VIOLENCE] = sum(hom)
        counts[SafetyCategory.THEFT_PERSON] = sum(per)
        counts[SafetyCategory.VEHICLE] = sum(veh)
        val ref = if (covered.size == 12) NATIONAL_PER_1000
        else NATIONAL_PER_1000.mapValues { it.value * covered.size / 12.0 }
        val lo = SafetyScorer.monthLabel(LocalDate.parse(covered.first() + "-01"))
        val hi = SafetyScorer.monthLabel(LocalDate.parse(covered.last() + "-01"))
        return AreaData(
            id, city.name, AreaUnit.MUNICIPALITY, counts, city.residents,
            ref, "the Colombian national rate", "$lo to $hi", TRACKED,
        )
    }

    companion object {
        const val HOMICIDE = "m8fd-ahd9"
        const val HURTO_PERSONAS = "4rxi-8m8d"
        const val HURTO_VEHICULOS = "csb4-y6v2"
        val TRACKED = setOf(SafetyCategory.VIOLENCE, SafetyCategory.THEFT_PERSON, SafetyCategory.VEHICLE)

        /** National Nov 2025 to Oct 2026 sums per 1,000 of 53,425,635 residents (measured 2026-11-30). */
        val NATIONAL_PER_1000: Map<SafetyCategory, Double> = mapOf(
            SafetyCategory.VIOLENCE to 0.2620,
            SafetyCategory.THEFT_PERSON to 4.8706,
            SafetyCategory.VEHICLE to 0.7821,
        )

        val CITIES: Map<String, City> = listOf(
            City("11001", "Bogota", 8_034_649, box(4.50, -74.25, 4.85, -73.95)),
            City("05001", "Medellin", 2_529_403, box(6.10, -75.75, 6.40, -75.45)),
            City("76001", "Cali", 2_471_474, box(3.25, -76.65, 3.55, -76.40)),
            City("08001", "Barranquilla", 1_326_588, box(10.85, -75.00, 11.10, -74.75)),
            City("13001", "Cartagena", 973_035, box(10.30, -75.65, 10.50, -75.40)),
        ).associateBy { it.code }
    }
}

/**
 * Reads the single worksheet and shared strings of a municipal xlsx (SESNSP files) as a STREAM: the sheet
 * is inflated in chunks and cut into one `<row>` at a time, so memory is one row plus the rows kept, never
 * the sheet. The national SESNSP sheet is about 125 MB of XML inside a 3.7 MB file; reading it whole into a
 * String and running `java.util.regex` over it (ICU, which copies its input to native UTF-16) grew the app
 * past 2 GB of native heap and got it killed. Cells are parsed by hand, no regex per row: SESNSP writes
 * `r="A2"` on the first cell of a row only, so the cell order inside a row is the column (A-I strings, J on
 * numbers), unless a cell names its column, which then wins. Caps: [MAX_SHEET_BYTES] inflated bytes per
 * sheet, [MAX_ROW_BYTES] per row (a longer row is skipped), [MAX_STRINGS_BYTES] for the shared strings.
 */
internal object XlsxScan {
    const val MAX_SHEET_BYTES = 256L * 1024 * 1024
    const val MAX_ROW_BYTES = 64 * 1024
    const val MAX_STRINGS_BYTES = 16 * 1024 * 1024
    private val TEXT = Regex("""<t[^>]*>(.*?)</t>""", RegexOption.DOT_MATCHES_ALL)

    private fun unesc(s: String) = s.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")

    /** The rest of the current zip entry, or null once it passes [cap] bytes (nothing over the cap is kept). */
    internal fun readCapped(input: java.io.InputStream, cap: Int): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            if (out.size().toLong() + n > cap) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    fun strings(bytes: ByteArray): List<String> = try {
        ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
            var e = z.nextEntry
            while (e != null && e.name != "xl/sharedStrings.xml") e = z.nextEntry
            if (e == null) return emptyList()
            val xml = readCapped(z, MAX_STRINGS_BYTES)?.toString(Charsets.UTF_8) ?: return emptyList()
            TEXT.scan(xml).map { unesc(it.groupValues[1]) }.toList()
        }
    } catch (ex: Exception) {
        emptyList()
    }

    private val ROW_OPEN = "<row".toByteArray()
    private val ROW_CLOSE = "</row>".toByteArray()
    private const val GT = '>'.code.toByte()
    private const val SLASH = '/'.code.toByte()
    private const val SPACE = ' '.code.toByte()

    private fun startsAt(b: ByteArray, i: Int, end: Int, tag: ByteArray): Boolean {
        if (i + tag.size > end) return false
        for (k in tag.indices) if (b[i + k] != tag[k]) return false
        return true
    }

    /** First index in [from, end) where [tag] starts, or -1. */
    private fun find(b: ByteArray, from: Int, end: Int, tag: ByteArray): Int {
        var i = from
        val last = end - tag.size
        val first = tag[0]
        while (i <= last) {
            if (b[i] == first && startsAt(b, i, end, tag)) return i
            i++
        }
        return -1
    }

    /**
     * Calls [onRow] with the XML of each `<row ...>...</row>` of a sheet stream (open tag included). Returns false
     * when the stream passes [maxBytes] (the caller treats the sheet as unreadable). Rows longer than [maxRowBytes]
     * are skipped whole. Bytes are scanned, not chars: every tag is ASCII and UTF-8 never puts an ASCII byte inside
     * a multi-byte character. Memory is one read buffer that grows only to hold one row.
     */
    internal fun forEachRow(input: java.io.InputStream, maxBytes: Long, maxRowBytes: Int, onRow: (String) -> Unit): Boolean {
        var buf = ByteArray(128 * 1024)
        var len = 0
        var total = 0L
        var skipping = false // inside an over-long row: drop bytes until its </row>
        while (true) {
            if (len == buf.size) buf = buf.copyOf(buf.size * 2)
            val n = input.read(buf, len, buf.size - len)
            if (n < 0) return true
            total += n
            if (total > maxBytes) return false
            len += n
            var pos = 0
            while (true) {
                if (skipping) {
                    val c = find(buf, pos, len, ROW_CLOSE)
                    if (c < 0) { pos = maxOf(pos, len - ROW_CLOSE.size + 1); break }
                    pos = c + ROW_CLOSE.size
                    skipping = false
                    continue
                }
                var s = find(buf, pos, len, ROW_OPEN)
                while (s >= 0 && s + 4 < len && buf[s + 4] != SPACE && buf[s + 4] != GT && buf[s + 4] != SLASH) s = find(buf, s + 4, len, ROW_OPEN)
                if (s < 0) { pos = maxOf(pos, len - ROW_OPEN.size); break }
                if (s + 4 >= len) { pos = s; break }
                // The open tag; a self-closing <row .../> is an empty row.
                var g = s + 4
                while (g < len && buf[g] != GT) g++
                if (g >= len) { pos = s; break }
                if (buf[g - 1] == SLASH) { pos = g + 1; continue }
                val c = find(buf, g + 1, len, ROW_CLOSE)
                if (c < 0) {
                    if (len - s > maxRowBytes) {
                        skipping = true
                        pos = maxOf(s, len - ROW_CLOSE.size + 1)
                    } else {
                        pos = s
                    }
                    break
                }
                val end = c + ROW_CLOSE.size
                if (end - s <= maxRowBytes) onRow(String(buf, s, end - s, Charsets.UTF_8))
                pos = end
            }
            if (pos > 0) {
                System.arraycopy(buf, pos, buf, 0, len - pos)
                len -= pos
            }
        }
    }

    /** One cell: its column (0 based) when the cell names it, else -1; whether it is a shared string; its value. */
    internal class Cell(val col: Int, val shared: Boolean, val value: String)

    private fun attr(tag: String, name: String): String? {
        var i = tag.indexOf(" $name=")
        if (i < 0) return null
        i += name.length + 2
        if (i >= tag.length) return null
        val q = tag[i]
        if (q != '"' && q != '\'') return null
        val e = tag.indexOf(q, i + 1)
        return if (e < 0) null else tag.substring(i + 1, e)
    }

    private fun colOf(ref: String?): Int {
        if (ref.isNullOrEmpty()) return -1
        var n = 0
        var k = 0
        while (k < ref.length && ref[k] in 'A'..'Z') {
            n = n * 26 + (ref[k] - 'A' + 1)
            k++
        }
        return if (k == 0) -1 else n - 1
    }

    /** The row number in a row's open tag, or null. */
    internal fun rowNumber(row: String): Int? {
        val g = row.indexOf('>')
        if (g < 0) return null
        return attr(row.substring(0, g), "r")?.toIntOrNull()
    }

    /** The cells of one row, in order (an inline string `<is><t>` reads as its text). */
    internal fun cells(row: String): List<Cell> {
        val out = ArrayList<Cell>()
        var i = row.indexOf('>') + 1
        while (true) {
            var s = row.indexOf("<c", i)
            while (s >= 0 && s + 2 < row.length && row[s + 2] != ' ' && row[s + 2] != '>' && row[s + 2] != '/') s = row.indexOf("<c", s + 2)
            if (s < 0 || s + 2 >= row.length) break
            val g = row.indexOf('>', s)
            if (g < 0) break
            val tag = row.substring(s, g)
            val col = colOf(attr(tag, "r"))
            val shared = attr(tag, "t") == "s"
            if (row[g - 1] == '/') {
                out += Cell(col, shared, "")
                i = g + 1
                continue
            }
            val close = row.indexOf("</c>", g)
            if (close < 0) break
            val body = row.substring(g + 1, close)
            val a = body.indexOf("<v>")
            val b = if (a < 0) -1 else body.indexOf("</v>", a)
            val v = if (b >= 0) body.substring(a + 3, b) else TEXT.find(body)?.groupValues?.get(1)?.let { unesc(it) } ?: ""
            out += Cell(col, shared, v)
            i = close + 4
        }
        return out
    }

    /**
     * Each kept row as (strings, numbers): string cells resolved, number cells raw. The first row (the header) is
     * always kept. Empty when the file has no shared strings or sheet, or the sheet passes [maxSheetBytes].
     */
    fun rows(
        bytes: ByteArray,
        maxSheetBytes: Long = MAX_SHEET_BYTES,
        keep: (strings: List<String>, colD: String) -> Boolean,
    ): List<Pair<List<String>, List<Double>>> {
        val dict = strings(bytes)
        if (dict.isEmpty()) return emptyList()
        val out = ArrayList<Pair<List<String>, List<Double>>>()
        try {
            ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
                var e = z.nextEntry
                while (e != null && !e.name.startsWith("xl/worksheets/sheet")) e = z.nextEntry
                if (e == null) return emptyList()
                var seen = 0
                // Raw (non-shared) string cells repeat on every row (the year, the municipality code): one copy each.
                val raw = HashMap<String, String>()
                val whole = forEachRow(z, maxSheetBytes, MAX_ROW_BYTES) { row ->
                    seen++
                    val cells = cells(row)
                    if (cells.isEmpty()) return@forEachRow
                    val rowIdx = rowNumber(row) ?: seen
                    // A numeric cell without t="s" holds its raw value, not a shared-string index.
                    val strs = ArrayList<String>(9)
                    var nums = DoubleArray(12)
                    var nNums = 0
                    var at = 0
                    for (c in cells) {
                        if (c.col >= 0) at = c.col
                        if (at < 9) {
                            while (strs.size < at) strs += ""
                            strs += if (c.shared) dict.getOrElse(c.value.toIntOrNull() ?: -1) { "" } else raw.getOrPut(c.value) { c.value }
                        } else {
                            while (strs.size < 9) strs += ""
                            val k = at - 9
                            if (k >= nums.size) nums = nums.copyOf(maxOf(k + 1, nums.size * 2))
                            nums[k] = c.value.toDoubleOrNull() ?: 0.0
                            nNums = k + 1
                        }
                        at++
                    }
                    if (strs.size < 9) return@forEachRow
                    if (rowIdx > 1 && !keep(strs, strs[3])) return@forEachRow
                    // Primitive storage behind the List: a kept national file is tens of thousands of rows.
                    out += strs to (if (nNums == nums.size) nums else nums.copyOf(nNums)).asList()
                }
                if (!whole) {
                    runCatching { android.util.Log.w("VelaSafety", "xlsx sheet over ${maxSheetBytes / (1024 * 1024)} MB inflated, dropped") }
                    return emptyList()
                }
            }
        } catch (ex: Exception) {
            return emptyList()
        }
        return out
    }
}

/**
 * Mexico, municipality level: the SESNSP municipal file (xlsx, one row per municipality, crime type and
 * month, Jan to Oct 2026, 3.7 MB, cached a week). The current file is found on the historical-reports page
 * (its upload id changes every month); the last verified file is the fallback. Tracked: intentional
 * homicide, femicide, intentional injury and rape = violence; street robbery = robbery; car, motorcycle and
 * parts theft = vehicle. Home and business burglary, fraud, threats, domestic violence and attempts are not
 * traveller categories and are left out (documented, like France's withheld indicators). The reference is
 * the same file's national sums over the same months. Residents are INEGI Censo 2020 per city.
 */
class MexicoSource(
    private val fetcher: SafetyFetcher,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Fewest tracked rows a file must hold to be taken as the national file; tests with a trimmed fixture lower it. */
    private val minRows: Int = MIN_ROWS,
) : SafetySource {
    override val id = "mx-sesnsp"
    override val attribution = "Mexico's National Public Security System"

    class City(val name: String, val codes: Set<String>, val residents: Int, val box: LatLngBounds)

    private class Cached(val atMs: Long, val url: String, val rows: List<Pair<List<String>, List<Double>>>)

    @Volatile private var cached: Cached? = null
    /** When the last full attempt (every URL) failed; no new download or parse until [FAIL_RETRY_MS] later. */
    @Volatile private var failedAtMs: Long? = null
    private val lock = kotlinx.coroutines.sync.Mutex()

    private suspend fun rows(): Pair<String, List<Pair<List<String>, List<Double>>>>? {
        fun fresh() = cached?.takeIf { clock() - it.atMs in 0 until CACHE_MS }
        fun backingOff() = failedAtMs?.let { clock() - it in 0 until FAIL_RETRY_MS } == true
        fresh()?.let { return it.url to it.rows }
        if (backingOff()) return null
        return lock.withLock {
            fresh()?.let { return@withLock it.url to it.rows }
            if (backingOff()) return@withLock null
            val page = fetcher.get(HISTORICO)
            val link = page?.let {
                Regex("""https://www\.gob\.mx/cms/uploads/attachment/file/\d+/RNID-Delitos_Municipal-20\d\d-[a-z0-9]+\.xlsx""")
                    .scan(it).map { m -> m.value }.lastOrNull()
            }
            for (url in listOfNotNull(link, FALLBACK_URL).distinct()) {
                val bytes = fetcher.getBytes(url) ?: continue
                if (bytes.size > MAX_BYTES) continue
                // Keep every row for the national baseline, but only tracked crime types (bounds the memory).
                val rows = XlsxScan.rows(bytes) { strs, _ -> (strs[5] + " " + strs[6] + " " + strs[7]) in TRACKED_KEYS }
                if (rows.size < minRows) continue
                // All-zero rows add nothing to a sum; only a covered city's own rows are kept whole (a published zero
                // still marks its category as tracked there). About a fifth of the national rows survive.
                val slim = rows.filterIndexed { i, (strs, nums) -> i == 0 || strs[3].trimStart('0') in CITY_CODES || nums.any { it != 0.0 } }
                cached = Cached(clock(), url, slim)
                failedAtMs = null
                return@withLock url to slim
            }
            // A file that does not parse is not fetched and parsed again on every place open.
            failedAtMs = clock()
            null
        }
    }

    override suspend fun load(req: SafetyRequest): SafetyData? {
        val city = CITIES.firstOrNull { inBox(req.center, it.box) } ?: return null
        val (_, rows) = rows() ?: return null
        if (rows.isEmpty()) return null
        val header = rows[0].first
        if (header.size < 9) return null
        val nMonths = rows[0].second.size.coerceAtMost(12)
        // Months the file actually publishes (trailing all-zero months are not published yet).
        // The header row holds shared-string indices, not counts, so it stays out of the sums.
        val national = DoubleArray(nMonths)
        for ((_, nums) in rows.drop(1)) for (m in 0 until nMonths) national[m] += nums.getOrElse(m) { 0.0 }
        var last = -1
        for (m in 0 until nMonths) if (national[m] > 0) last = m
        if (last < 8) return null
        val counts = HashMap<SafetyCategory, Int>()
        val ref = HashMap<SafetyCategory, Double>()
        val nationalCat = HashMap<SafetyCategory, Double>()
        // File codes mix zero-padded ("02004") and unpadded ("9002") forms; compare unpadded.
        val codes = city.codes.map { it.trimStart('0') }.toSet()
        for ((strs, nums) in rows) {
            val cat = TRACKED[strs[5] + " " + strs[6] + " " + strs[7]]?.let { OffenceMapper.map(it)?.category } ?: continue
            var n = 0.0
            for (m in 0..last) n += nums.getOrElse(m) { 0.0 }
            nationalCat.merge(cat, n, Double::plus)
            if (strs[3].trimStart('0') in codes) counts.merge(cat, n.toInt(), Int::plus)
        }
        if (counts.isEmpty() || counts.values.sum() == 0) return null
        for ((c, n) in nationalCat) ref[c] = n / MX_POP * 1000.0
        val year = rows.drop(1).firstOrNull { it.first[0].toIntOrNull() != null }?.first?.get(0)?.toInt() ?: 2026
        val lo = SafetyScorer.monthLabel(LocalDate.of(year, 1, 1))
        val hi = SafetyScorer.monthLabel(LocalDate.of(year, last + 1, 1))
        return AreaData(id, city.name, AreaUnit.MUNICIPALITY, counts, city.residents, ref, "the Mexican national rate", "$lo to $hi", counts.keys.toSet())
    }

    companion object {
        const val HISTORICO = "https://www.gob.mx/sesnsp/documentos/historico-de-incidencia-delictiva-del-fuero-comun?state=published"
        const val FALLBACK_URL = "https://www.gob.mx/cms/uploads/attachment/file/1085040/RNID-Delitos_Municipal-2026-oct2026.xlsx"
        const val CACHE_MS = 7L * 24 * 3_600_000
        const val FAIL_RETRY_MS = 30L * 60_000
        const val MAX_BYTES = 5 * 1024 * 1024
        const val MIN_ROWS = 100
        /** INEGI World Bank 2025 population used for the national reference. */
        const val MX_POP = 131_946_900.0

        /** "Tipo Subtipo" phrases passed through [OffenceMapper]; anything else is untracked. */
        val TRACKED: Map<String, String> = mapOf(
            "La vida y la Integridad corporal Homicidio Homicidio doloso" to "homicidio doloso",
            "La vida y la Integridad corporal Feminicidio Feminicidio" to "feminicidio",
            "La vida y la Integridad corporal Lesiones Lesiones dolosas" to "lesiones dolosas",
            "La libertad y la seguridad sexual Violación Violación simple" to "violacion",
            "La libertad y la seguridad sexual Violación Violación equiparada" to "violacion",
            "La libertad y la seguridad sexual Abuso sexual Abuso sexual" to "abuso sexual",
            "La libertad y la seguridad sexual Acoso sexual Acoso sexual" to "acoso sexual",
            "El patrimonio Robo Robo a transeúnte en vía pública" to "robo a transeunte",
            "El patrimonio Robo Robo a transeúnte en espacio abierto al público" to "robo a transeunte",
            "El patrimonio Robo Robo a transportista" to "robo a transportista",
            "El patrimonio Robo Robo en transporte público colectivo" to "robo en transporte",
            "El patrimonio Robo Robo en transporte individual" to "robo en transporte",
            "El patrimonio Robo Robo en transporte público individual" to "robo en transporte",
            "El patrimonio Robo Robo a institución bancaria" to "robo a banco",
            "El patrimonio Robo Robo de vehículo automotor - Coche de 4 ruedas" to "robo de vehiculo automotor",
            "El patrimonio Robo Robo de vehículo automotor - Motocicleta" to "robo de vehiculo automotor",
            "El patrimonio Robo Robo de autopartes" to "robo de autopartes",
        )
        val TRACKED_KEYS: Set<String> = TRACKED.keys

        val CITIES: List<City> = listOf(
            City(
                "Mexico City",
                setOf("9002", "9003", "9004", "9005", "9006", "9007", "9008", "9009", "9010", "9011", "9012", "9013", "9014", "9015", "9016", "9017"),
                9_209_944, box(19.05, -99.36, 19.72, -98.94),
            ),
            City("Guadalajara", setOf("14039"), 1_385_621, box(20.55, -103.55, 20.85, -103.20)),
            City("Monterrey", setOf("19039"), 1_142_953, box(25.55, -100.50, 25.85, -100.10)),
            City("Puebla", setOf("21114"), 1_692_181, box(18.90, -98.30, 19.20, -98.00)),
            City("Tijuana", setOf("02004"), 1_922_523, box(32.35, -117.15, 32.65, -116.75)),
            City("Juarez", setOf("08037"), 1_512_450, box(31.55, -106.65, 31.90, -106.30)),
        )

        /** Every covered city's municipality codes, unpadded. */
        private val CITY_CODES: Set<String> by lazy { CITIES.flatMap { it.codes }.map { it.trimStart('0') }.toSet() }
    }
}

/**
 * Rio de Janeiro city, municipality level: the ISP monthly precinct file (CSV, whole state, one row per
 * precinct and month since 2003). The file is too big to download whole, but rows are chronological, so one
 * Range request takes the tail (about two years) and the last 12 months are filtered in-app. Capital rows
 * are the ones with munic "Rio de Janeiro" (IBGE 3304557); the state totals from the same tail are the
 * reference ("the Rio de Janeiro state rate"). Attempted, negligent and traffic offences, "other thefts",
 * drugs, fraud and disappearances are not traveller categories and are left out. Residents are IBGE Censo
 * 2022 (city 6,211,223, state 16,055,174, verified 2026-11-30).
 */
class RioSource(private val fetcher: SafetyFetcher) : SafetySource {
    override val id = "br-isp"
    override val attribution = "Rio de Janeiro Public Security Institute"

    private val MONTH = Regex("""^\d{4}m(0[1-9]|1[0-2])$""")

    /** Data lines only: the Range fetch starts mid-row and never includes the header. */
    private fun dataLines(body: String): List<List<String>> = body.lineSequence()
        .filter { it.isNotEmpty() && (it[0].isDigit() || it[0] == '"') }
        .map { it.split(";") }
        .filter { it.size > IMUNIC && MONTH.matches(it[IMES].trim('"')) }
        .toList()

    fun months(body: String): List<String> = dataLines(body).map { it[IMES].trim('"') }.distinct().sorted()

    internal fun parse(body: String, months: Set<String>): Pair<Map<SafetyCategory, Int>, Map<SafetyCategory, Int>>? {
        val lines = dataLines(body).filter { it[IMES].trim('"') in months }
        if (lines.isEmpty()) return null
        val colCat = COLUMNS.mapNotNull { (col, phrase) ->
            val i = COL_IDX[col] ?: return@mapNotNull null
            Triple(i, phrase, OffenceMapper.map(phrase)?.category ?: return@mapNotNull null)
        }
        if (colCat.isEmpty()) return null
        val city = HashMap<SafetyCategory, Int>()
        val state = HashMap<SafetyCategory, Int>()
        for (p in lines) {
            val capital = p[IMUNIC].trim('"') == "Rio de Janeiro"
            for ((i, _, cat) in colCat) {
                val n = p.getOrNull(i)?.trim('"')?.toDoubleOrNull()?.toInt() ?: continue
                if (n <= 0) continue
                state.merge(cat, n, Int::plus)
                if (capital) city.merge(cat, n, Int::plus)
            }
        }
        return city to state
    }

    override suspend fun load(req: SafetyRequest): SafetyData? {
        if (!inBox(req.center, BOX)) return null
        // Suffix-size tail via a fixed start: the file only grows, so this always holds 12+ months.
        val body = fetcher.get(URL, mapOf("Range" to "bytes=$TAIL_START-")) ?: return null
        // The tail is about 0.4 MB; a server that ignores Range sends the 7 MB file, which is refused rather than parsed.
        if (body.length > MAX_TAIL_CHARS) {
            runCatching { android.util.Log.w("VelaSafety", "br-isp: tail of ${body.length} chars refused (cap $MAX_TAIL_CHARS)") }
            return null
        }
        val all = months(body)
        if (all.size < 9) return null
        val want = all.takeLast(12).toSet()
        val (city, state) = parse(body, want) ?: return null
        if (city.isEmpty() || city.values.sum() == 0) return null
        val wantLo = want.min() ?: return null
        val wantHi = want.max() ?: return null
        val ref = HashMap<SafetyCategory, Double>()
        for ((c, n) in state) ref[c] = n / STATE_POP * 1000.0
        val lo = SafetyScorer.monthLabel(LocalDate.parse(wantLo.replace("m", "-") + "-01"))
        val hi = SafetyScorer.monthLabel(LocalDate.parse(wantHi.replace("m", "-") + "-01"))
        return AreaData(
            id, "Rio de Janeiro", AreaUnit.MUNICIPALITY, city, CITY_POP,
            ref, "the Rio de Janeiro state rate", "$lo to $hi", city.keys.toSet(),
        )
    }

    companion object {
        const val URL = "https://www.ispdados.rj.gov.br/Arquivos/BaseDPEvolucaoMensalCisp.csv"
        const val TAIL_START = "6800000"
        const val MAX_TAIL_CHARS = 3_000_000
        const val CITY_POP = 6_211_223
        const val STATE_POP = 16_055_174.0
        val BOX = box(-23.10, -43.80, -22.70, -43.05)

        /** Fixed layout positions (verified 2026-11-30): the Range tail never carries the header row. */
        const val IMES = 3
        const val IMUNIC = 6
        val COL_IDX: Map<String, Int> = mapOf(
            "hom_doloso" to 9, "lesao_corp_morte" to 10, "latrocinio" to 11, "hom_por_interv_policial" to 13,
            "feminicidio" to 14, "lesao_corp_dolosa" to 18, "estupro" to 19, "roubo_transeunte" to 22,
            "roubo_celular" to 23, "roubo_em_coletivo" to 24, "roubo_rua" to 25, "roubo_veiculo" to 26,
            "roubo_carga" to 27, "roubo_comercio" to 28, "roubo_residencia" to 29, "roubo_banco" to 30,
            "roubo_cx_eletronico" to 31, "roubo_conducao_saque" to 32, "roubo_apos_saque" to 33,
            "roubo_bicicleta" to 34, "outros_roubos" to 35, "furto_veiculos" to 37, "furto_transeunte" to 38,
            "furto_coletivo" to 39, "furto_celular" to 40, "furto_bicicleta" to 41,
        )

        /** ISP column to the Portuguese phrase [OffenceMapper] reads; unlisted columns are untracked. */
        val COLUMNS: Map<String, String> = mapOf(
            "hom_doloso" to "homicidio doloso",
            "lesao_corp_morte" to "lesion corporal muerte",
            "latrocinio" to "latrocinio",
            "hom_por_interv_policial" to "homicidio",
            "feminicidio" to "feminicidio",
            "lesao_corp_dolosa" to "lesion corporal dolosa",
            "estupro" to "estupro",
            "roubo_transeunte" to "roubo transeunte",
            "roubo_celular" to "roubo celular",
            "roubo_em_coletivo" to "roubo colectivo",
            "roubo_rua" to "roubo rua",
            "roubo_veiculo" to "roubo veiculo",
            "roubo_carga" to "roubo carga",
            "roubo_comercio" to "roubo comercio",
            "roubo_residencia" to "roubo residencia",
            "roubo_banco" to "roubo banco",
            "roubo_cx_eletronico" to "roubo caixa eletronico",
            "roubo_conducao_saque" to "roubo",
            "roubo_apos_saque" to "roubo",
            "roubo_bicicleta" to "roubo bicicleta",
            "outros_roubos" to "roubos",
            "furto_veiculos" to "furto veiculos",
            "furto_transeunte" to "furto transeunte",
            "furto_coletivo" to "furto transeunte coletivo",
            "furto_celular" to "furto celular",
            "furto_bicicleta" to "furto bicicleta",
        )
    }
}
