package app.vela.core.data.transit

import java.io.InputStream
import java.io.PushbackReader
import java.io.Reader
import java.io.StringReader
import kotlin.math.abs
import kotlin.math.cos

/**
 * The routes, stops and agencies of one schedule, enough of the GTFS tables to turn the names and the place of a stop page
 * into the ids an alert's selectors use. The stops of a country's schedule are hundreds of thousands: they are read row by
 * row ([Stops]) and only the ones asked for are kept. Pure.
 */
class GtfsIndex(val agencies: List<Agency>, val routes: List<Route>, private val table: Stops) {
    constructor(agencies: List<Agency>, routes: List<Route>, stops: List<Stop>) : this(agencies, routes, Stops { take -> stops.forEach(take) })

    /** The stops, one pass each time they are asked for. */
    fun interface Stops { fun each(take: (Stop) -> Unit) }

    data class Agency(val id: String, val name: String)
    data class Route(val id: String, val agencyId: String?, val shortName: String, val longName: String, val type: Int?)
    data class Stop(val id: String, val name: String, val lat: Double, val lng: Double)

    private val routeIds = routes.mapTo(HashSet()) { it.id }

    fun hasRoute(id: String) = id in routeIds
    /** Whether [key] is an agency's id or name here. */
    fun hasAgency(key: String) = norm(key).let { k -> agencies.any { norm(it.id) == k || norm(it.name) == k } }
    /** Every stop, for a caller that wants them all (tests). */
    val stops: List<Stop> get() = ArrayList<Stop>().also { all -> table.each { all.add(it) } }

    private val known = HashMap<String, Stop?>()

    /** The stops with these ids, in one pass over the table; what was looked up before is not looked for again. */
    @Synchronized fun find(ids: Collection<String>): Map<String, Stop> {
        val wanted = ids.filterTo(HashSet()) { it !in known }
        if (wanted.isNotEmpty()) {
            table.each { if (it.id in wanted) known[it.id] = it }
            wanted.forEach { if (it !in known) known[it] = null }
        }
        return ids.mapNotNull { id -> known[id]?.let { id to it } }.toMap()
    }

    fun stop(id: String): Stop? = find(listOf(id))[id]
    fun agencyName(id: String?): String? = agencies.firstOrNull { it.id == id }?.name ?: agencies.singleOrNull()?.name.takeIf { id.isNullOrEmpty() }

    /** The routes a board's line label means: short name equal, long name equal, or a label that starts or ends with the short name ("201 Larkspur"). */
    fun routesNamed(label: String): List<Route> {
        val l = norm(label)
        if (l.isEmpty()) return emptyList()
        return routes.filter { r ->
            val s = norm(r.shortName); val long = norm(r.longName)
            (s.isNotEmpty() && (s == l || (s.length <= 4 && (l.startsWith("$s ") || l.endsWith(" $s"))))) || (long.isNotEmpty() && long == l)
        }
    }

    /** The stops at a stop page's place: within 40 m, or within 150 m under the same name. */
    fun stopsAt(name: String?, lat: Double, lng: Double): Set<String> {
        val kx = cos(Math.toRadians(lat)) * 111_320.0
        val n = name?.let(::norm).orEmpty()
        val out = HashSet<String>()
        table.each { s ->
            val dy = (s.lat - lat) * 110_540.0
            if (abs(dy) > 150) return@each
            val d = Math.hypot((s.lng - lng) * kx, dy)
            if (d <= 40 || (d <= 150 && n.isNotEmpty() && norm(s.name).let { it.isNotEmpty() && (it.contains(n) || n.contains(it)) })) out += s.id
        }
        return out
    }

    companion object {
        internal fun norm(s: String) = s.trim().lowercase().replace(Regex("^(route|bus|line)\\s+"), "").replace(Regex("\\s+"), " ")

        /** Largest table read, unpacked; a schedule with a bigger one is not fetched. */
        internal const val MAX_TABLE = 60 * 1024 * 1024
        internal val TABLES = setOf("routes.txt", "stops.txt", "agency.txt")

        /** Each row of a table as a lookup by column name, one row at a time. */
        private fun rows(text: Reader, take: ((String) -> String) -> Unit) {
            var head: Map<String, Int>? = null
            csv(text) { row ->
                val h = head
                if (h == null) head = row.mapIndexed { i, name -> name.removePrefix("\ufeff").trim() to i }.toMap()
                else take { name -> h[name]?.let { row.getOrNull(it) }?.trim().orEmpty() }
            }
        }

        private fun stopsIn(open: () -> Reader?) = Stops { take ->
            open()?.use { text ->
                rows(text) { col ->
                    val id = col("stop_id")
                    val lat = col("stop_lat").toDoubleOrNull()
                    val lng = col("stop_lon").toDoubleOrNull()
                    if (id.isNotEmpty() && lat != null && lng != null) take(Stop(id, col("stop_name"), lat, lng))
                }
            }
        }

        /** The index of the tables [open] gives by file name (null = no such table); the stops stay where they are. */
        fun of(open: (String) -> Reader?): GtfsIndex {
            val agencies = ArrayList<Agency>()
            open("agency.txt")?.use { t -> rows(t) { col -> agencies.add(Agency(col("agency_id"), col("agency_name"))) } }
            val routes = ArrayList<Route>()
            open("routes.txt")?.use { t ->
                rows(t) { col ->
                    val id = col("route_id")
                    if (id.isNotEmpty()) routes.add(Route(id, col("agency_id").ifEmpty { null }, col("route_short_name"), col("route_long_name"), col("route_type").toIntOrNull()))
                }
            }
            return GtfsIndex(agencies, routes, stopsIn { open("stops.txt") })
        }

        /** The index of the tables' text by file name; a missing table is just empty. */
        fun parse(tables: Map<String, String>): GtfsIndex = of { tables[it]?.let(::StringReader) }

        /** Everything in [ins], or null when it holds more than [max] bytes. */
        internal fun atMost(ins: InputStream, max: Int): ByteArray? {
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            while (true) {
                val n = ins.read(buf)
                if (n < 0) return out.toByteArray()
                out.write(buf, 0, n)
                if (out.size() > max) return null
            }
        }

        /** RFC 4180 rows: quoted fields may hold commas, line breaks and doubled quotes. A quote inside an unquoted field is a plain character. */
        internal fun csv(text: String): List<List<String>> = ArrayList<List<String>>().also { all -> csv(StringReader(text)) { all.add(it) } }

        /** The same, a row at a time. */
        internal fun csv(from: Reader, take: (List<String>) -> Unit) {
            val input = PushbackReader(from.buffered())
            var row = ArrayList<String>()
            val sb = StringBuilder()
            var quoted = false
            fun endField() { row.add(sb.toString()); sb.setLength(0) }
            fun endRow() { endField(); if (row.size > 1 || row[0].isNotEmpty()) take(row); row = ArrayList() }
            fun next(want: Char): Boolean {
                val n = input.read()
                if (n == want.code) return true
                if (n >= 0) input.unread(n)
                return false
            }
            while (true) {
                val n = input.read()
                if (n < 0) break
                val c = n.toChar()
                if (quoted) {
                    if (c != '"') sb.append(c)
                    else if (next('"')) sb.append('"')
                    else quoted = false
                } else when (c) {
                    '"' -> if (sb.isEmpty()) quoted = true else sb.append(c)
                    ',' -> endField()
                    '\r' -> { next('\n'); endRow() }
                    '\n' -> endRow()
                    else -> sb.append(c)
                }
            }
            if (sb.isNotEmpty() || row.isNotEmpty()) endRow()
        }
    }
}
