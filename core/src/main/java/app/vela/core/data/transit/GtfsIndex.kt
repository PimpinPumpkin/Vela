package app.vela.core.data.transit

import java.io.InputStream
import java.util.zip.ZipInputStream
import kotlin.math.abs
import kotlin.math.cos

/**
 * The routes, stops and agencies of one schedule, enough of the GTFS tables to turn the names and the place of a stop page
 * into the ids an alert's selectors use. Pure.
 */
class GtfsIndex(val agencies: List<Agency>, val routes: List<Route>, val stops: List<Stop>) {
    data class Agency(val id: String, val name: String)
    data class Route(val id: String, val agencyId: String?, val shortName: String, val longName: String, val type: Int?)
    data class Stop(val id: String, val name: String, val lat: Double, val lng: Double)

    private val routeIds = routes.mapTo(HashSet()) { it.id }

    fun hasRoute(id: String) = id in routeIds
    /** Whether [key] is an agency's id or name here. */
    fun hasAgency(key: String) = norm(key).let { k -> agencies.any { norm(it.id) == k || norm(it.name) == k } }
    private val stopById by lazy { stops.associateBy { it.id } }
    fun stop(id: String): Stop? = stopById[id]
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
        for (s in stops) {
            val dy = (s.lat - lat) * 110_540.0
            if (abs(dy) > 150) continue
            val d = Math.hypot((s.lng - lng) * kx, dy)
            if (d <= 40 || (d <= 150 && n.isNotEmpty() && norm(s.name).let { it.isNotEmpty() && (it.contains(n) || n.contains(it)) })) out += s.id
        }
        return out
    }

    companion object {
        internal fun norm(s: String) = s.trim().lowercase().replace(Regex("^(route|bus|line)\\s+"), "").replace(Regex("\\s+"), " ")

        /** Largest table read; a bigger one is left out, never grown into memory. */
        internal const val MAX_TABLE = 40 * 1024 * 1024
        internal val TABLES = setOf("routes.txt", "stops.txt", "agency.txt")

        private fun rows(text: String?): List<Map<String, String>> {
            val r = csv(text.orEmpty().removePrefix("\ufeff"))
            if (r.isEmpty()) return emptyList()
            val head = r[0].map { it.trim() }
            return r.drop(1).map { row -> head.indices.associate { head[it] to row.getOrElse(it) { "" }.trim() } }
        }

        /** The index of the tables' text by file name; a missing table is just empty. */
        fun parse(tables: Map<String, String>): GtfsIndex = GtfsIndex(
            rows(tables["agency.txt"]).map { Agency(it["agency_id"].orEmpty(), it["agency_name"].orEmpty()) },
            rows(tables["routes.txt"]).mapNotNull { r ->
                val id = r["route_id"]?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                Route(id, r["agency_id"]?.ifEmpty { null }, r["route_short_name"].orEmpty(), r["route_long_name"].orEmpty(), r["route_type"]?.toIntOrNull())
            },
            rows(tables["stops.txt"]).mapNotNull { r ->
                val id = r["stop_id"]?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val lat = r["stop_lat"]?.toDoubleOrNull() ?: return@mapNotNull null
                val lng = r["stop_lon"]?.toDoubleOrNull() ?: return@mapNotNull null
                Stop(id, r["stop_name"].orEmpty(), lat, lng)
            },
        )

        /** The index out of a schedule zip read from its start: only the three small tables are kept. */
        fun fromZip(zip: InputStream, maxTable: Int = MAX_TABLE): GtfsIndex {
            val got = HashMap<String, String>()
            ZipInputStream(zip).use { z ->
                while (got.size < TABLES.size) {
                    val e = z.nextEntry ?: break
                    if (e.name in TABLES) atMost(z, maxTable)?.let { got[e.name] = it.toString(Charsets.UTF_8) }
                }
            }
            return parse(got)
        }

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
        internal fun csv(text: String): List<List<String>> {
            val rows = ArrayList<List<String>>()
            var row = ArrayList<String>()
            val sb = StringBuilder()
            var quoted = false
            var i = 0
            fun endField() { row.add(sb.toString()); sb.setLength(0) }
            fun endRow() { endField(); if (row.size > 1 || row[0].isNotEmpty()) rows.add(row); row = ArrayList() }
            while (i < text.length) {
                val c = text[i]
                if (quoted) {
                    if (c != '"') sb.append(c)
                    else if (i + 1 < text.length && text[i + 1] == '"') { sb.append('"'); i++ }
                    else quoted = false
                } else when (c) {
                    '"' -> if (sb.isEmpty()) quoted = true else sb.append(c)
                    ',' -> endField()
                    '\r' -> { if (i + 1 < text.length && text[i + 1] == '\n') i++; endRow() }
                    '\n' -> endRow()
                    else -> sb.append(c)
                }
                i++
            }
            if (sb.isNotEmpty() || row.isNotEmpty()) endRow()
            return rows
        }
    }
}
