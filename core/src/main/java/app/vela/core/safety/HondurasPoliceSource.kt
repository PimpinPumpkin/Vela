package app.vela.core.safety

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Honduras by municipality: the National Police's own statistics form, asked for the last twelve full months of homicides. One
 * request answers the whole country and the municipality is found on the phone from the bundled outlines
 * (`hn_municipalities.json`, which holds names and residents and no police figure), so the police learn no place.
 */
class HondurasPoliceSource(
    override val attribution: String,
    private val fetcher: SafetyFetcher,
    private val today: () -> LocalDate = LocalDate::now,
    private val clock: () -> Long = System::currentTimeMillis,
) : SafetySource {
    override val id = ID

    private class Report(val atMs: Long, val period: String, val counts: Map<String, Int>)

    private var held: Report? = null
    private val gate = Mutex()

    override suspend fun load(req: SafetyRequest): SafetyData? {
        val table = AreaTables.load(TABLE)
        val key = table.keyAt(req.center.lat, req.center.lng) ?: return null
        val row = table.rows[key] ?: return null
        val national = table.ref?.residents?.takeIf { it > 0 } ?: return null
        val report = report() ?: return null
        val homicides = report.counts[key] ?: return null
        val kind = SafetyCategory.VIOLENCE
        return AreaData(
            id, row.name, AreaUnit.MUNICIPALITY, mapOf(kind to homicides), row.residents,
            mapOf(kind to report.counts.values.sum() * 1000.0 / national), table.referenceName, report.period, setOf(kind),
            compare = true, levelLabel = "municipality level", only = table.only,
        )
    }

    /** The country's report, kept for a day; null when the page did not answer with the whole list. */
    private suspend fun report(): Report? = gate.withLock {
        held?.takeIf { clock() - it.atMs in 0 until HELD_MS }?.let { return@withLock it }
        val (from, to) = window(today())
        val page = fetcher.get(
            URL, mapOf("Content-Type" to "application/x-www-form-urlencoded", "Accept" to "text/html"),
            "incact_cod=homicidios&anio=&fch_inicio=${DAY.format(from)}&fch_fin=${DAY.format(to)}&ejecutar-busqueda=SI",
        ) ?: return@withLock null
        val counts = parse(page)
        if (counts.size < MIN_ROWS) return@withLock null
        Report(clock(), "the year to " + MONTH.format(to), counts).also { held = it }
    }

    companion object {
        const val ID = "hn-municipality"
        const val TABLE = "hn_municipalities.json"
        const val URL = "https://www.sepol.hn/sepol-estadisticas-incidencia-delito-municipio.php"
        private const val HELD_MS = 24L * 3_600_000

        /** The form lists all 298 municipalities, those with none as well; fewer than this is not the list. */
        private const val MIN_ROWS = 250

        private val DAY = DateTimeFormatter.ofPattern("dd-MM-yyyy", Locale.ROOT)
        private val MONTH = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.US)

        private val ROW = Regex("<tr[^>]*>\\s*<td[^>]*>\\s*\\d+\\s*</td>\\s*<td[^>]*>([^<]*)</td>\\s*<td[^>]*>\\s*(\\d+)\\s*</td>")
        private val NAME = Regex("^(.*) \\((.*)\\)\\s*$")

        /** The twelve full months that end with the last month that is over by ten days, so a month still being entered is left out. */
        fun window(today: LocalDate): Pair<LocalDate, LocalDate> {
            val to = today.minusDays(10).withDayOfMonth(1).minusDays(1)
            return to.plusDays(1).minusMonths(12) to to
        }

        /** The letters a-z and digits only: the page is Latin-1 and read as UTF-8, so accented letters are dropped on both sides. */
        fun key(name: String): String = name.lowercase(Locale.ROOT).filter { it in 'a'..'z' || it in '0'..'9' }

        /** `department/municipality` keys to homicides, from the rows "MUNICIPALITY (DEPARTMENT)" and a count. */
        fun parse(page: String): Map<String, Int> = ROW.findAll(page).mapNotNull { m ->
            val name = NAME.find(m.groupValues[1].trim()) ?: return@mapNotNull null
            val count = m.groupValues[2].toIntOrNull() ?: return@mapNotNull null
            "${key(name.groupValues[2])}/${key(name.groupValues[1])}" to count
        }.toMap()
    }
}
