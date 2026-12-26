package app.vela.core.data.naming

import app.vela.core.model.LatLng
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayInputStream
import java.util.zip.GZIPInputStream
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.sinh
import kotlin.math.tan

/** A named street line from the map's vector tiles (OpenMapTiles `transportation_name`). With
 *  [link] it is instead a link road (`ramp` in the `transportation` layer): no name, and only
 *  there to tell a ramp from an at-grade turn onto a highway. */
data class NamedLine(val name: String, val ref: String?, val cls: String?, val points: List<LatLng>, val bridge: Boolean = false, val link: Boolean = false)

/**
 * The street names [LineNamer] labels a line with, read from the same vector tiles the map draws
 * (z14, OpenMapTiles schema). The app sets [fetch]: a downloaded region's basemap archive when one
 * holds the tile, else the live tile host. Decoded tiles are kept in a small LRU, so a reroute
 * along the same streets costs nothing.
 */
object RoadNameTiles {
    const val ZOOM = 14
    private const val MAX_TILES = 48

    /** Raw tile bytes (gzip or plain) for z/x/y, or null. Set by the app at start. */
    @Volatile var fetch: (suspend (z: Int, x: Int, y: Int) -> ByteArray?)? = null

    private val cache = object : LinkedHashMap<Long, List<NamedLine>>(64, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<Long, List<NamedLine>>) = size > 96
    }

    /** The tiles' own bytes, most recent [RAW_TILES]: the street names and the roads are two
     *  layers of one tile, and whichever is read second must not ask for it again. About 30 KB a
     *  tile; twice [MAX_TILES], so two stretches read in one build both keep theirs. */
    private const val RAW_TILES = 96
    private val raw = object : LinkedHashMap<Long, ByteArray>(64, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<Long, ByteArray>) = size > RAW_TILES
    }

    /** Tile x/y at [ZOOM], from the bytes in hand, else fetched when [fetchMissing]. */
    private suspend fun bytes(x: Int, y: Int, fetchMissing: Boolean): ByteArray? {
        val key = (x.toLong() shl 32) or y.toLong()
        synchronized(raw) { raw[key] }?.let { return it }
        if (!fetchMissing) return null
        val f = fetch ?: return null
        return runCatching { f(ZOOM, x, y) }.getOrNull()?.also { synchronized(raw) { raw[key] = it } }
    }

    /** Forget every tile read so far (tests, and when memory is short). */
    fun clearCache() {
        synchronized(cache) { cache.clear() }
        synchronized(roadCache) { roadCache.clear() }
        synchronized(raw) { raw.clear() }
    }

    /** Every named line in the tiles [poly] passes through (plus a ~60 m margin), or null when the
     *  tiles could not be read or the line crosses more than [MAX_TILES] of them. With [fetchMissing]
     *  false only tiles already read are used and nothing is requested: for a route past its
     *  deadline, which takes the names that are in hand. */
    suspend fun linesAlong(poly: List<LatLng>, fetchMissing: Boolean = true): List<NamedLine>? {
        if (fetch == null) return null
        val tiles = tilesAlong(poly)
        if (tiles.isEmpty() || tiles.size > MAX_TILES) return null
        val decoded = coroutineScope {
            tiles.map { (x, y) -> async { linesOf(x, y, fetchMissing) } }.awaitAll()
        }
        if (decoded.count { it == null } * 2 > decoded.size) return null
        return decoded.filterNotNull().flatten()
    }

    /** One tile's named lines, decoded once and kept. */
    private suspend fun linesOf(x: Int, y: Int, fetchMissing: Boolean): List<NamedLine>? {
        val key = (x.toLong() shl 32) or y.toLong()
        synchronized(cache) { cache[key] }?.let { return it }
        val bytes = bytes(x, y, fetchMissing) ?: return null
        val lines = runCatching { decode(bytes, ZOOM, x, y) }.getOrNull() ?: return null
        synchronized(cache) { cache[key] = lines }
        return lines
    }

    /** Tiles [namesNear] reads at most: the 3 by 3 around the center. */
    const val NAMES_NEAR_TILES = 9

    /** The names of the streets with a point within [radiusM] of [center] (a box), from the
     *  [maxTiles] tiles nearest the center, whatever zoom the map shows. A tile not read within
     *  [waitMs] is left out. For the voice search's sounds-like match (SPEC 9.3): zoomed out, the
     *  map's own tiles hold only the major roads' names. */
    suspend fun namesNear(center: LatLng, radiusM: Double, maxTiles: Int = NAMES_NEAR_TILES, waitMs: Long = 1_500): List<String> {
        if (fetch == null) return emptyList()
        val dLat = radiusM / 111_320.0
        val dLng = radiusM / (111_320.0 * cos(Math.toRadians(center.lat))).coerceAtLeast(1.0)
        val cx = tileX(center.lng)
        val cy = tileY(center.lat)
        val tiles = (tileX(center.lng - dLng)..tileX(center.lng + dLng)).flatMap { x ->
            (tileY(center.lat + dLat)..tileY(center.lat - dLat)).map { y -> x to y }
        }.sortedBy { (x, y) -> (x - cx) * (x - cx) + (y - cy) * (y - cy) }.take(maxTiles)
        val decoded = coroutineScope {
            tiles.map { (x, y) -> async { withTimeoutOrNull(waitMs) { linesOf(x, y, fetchMissing = true) } } }.awaitAll()
        }
        fun inBox(p: LatLng) = kotlin.math.abs(p.lat - center.lat) <= dLat && kotlin.math.abs(p.lng - center.lng) <= dLng
        val out = LinkedHashSet<String>()
        for (l in decoded.filterNotNull().flatten()) {
            if (l.name.isNotBlank() && l.name !in out && l.points.any(::inBox)) out += l.name
        }
        return out.toList()
    }

    internal fun tilesAlong(poly: List<LatLng>): Set<Pair<Int, Int>> {
        val out = LinkedHashSet<Pair<Int, Int>>()
        val pad = 60.0 / 111_320.0
        fun add(p: LatLng) {
            for (dy in listOf(-pad, 0.0, pad)) for (dx in listOf(-pad, 0.0, pad)) {
                out += tileX(p.lng + dx / cos(Math.toRadians(p.lat)).coerceAtLeast(0.2)) to tileY(p.lat + dy)
            }
        }
        for ((a, b) in poly.zipWithNext()) {
            val steps = (a.distance(b) / 200.0).toInt().coerceAtLeast(1)
            for (i in 0..steps) add(LatLng(a.lat + (b.lat - a.lat) * i / steps, a.lng + (b.lng - a.lng) * i / steps))
        }
        if (poly.size == 1) add(poly[0])
        return out
    }

    private fun tileX(lng: Double) = floor((lng + 180.0) / 360.0 * (1 shl ZOOM)).toInt()
    private fun tileY(lat: Double): Int {
        val r = Math.toRadians(lat)
        return floor((1.0 - ln(tan(r) + 1.0 / cos(r)) / PI) / 2.0 * (1 shl ZOOM)).toInt()
    }

    private fun LatLng.distance(o: LatLng): Double {
        val dy = (lat - o.lat) * 111_320.0
        val dx = (lng - o.lng) * 111_320.0 * cos(Math.toRadians(lat))
        return kotlin.math.sqrt(dx * dx + dy * dy)
    }

    /** The named street lines of one tile. Pure protobuf reading, no library: Tile.layers (3) ->
     *  Layer name (1), features (2), keys (3), values (4), extent (5) -> Feature tags (2), type (3),
     *  geometry (4). Only line features of `transportation_name` that carry a name are kept, plus
     *  the link roads of `transportation` as [NamedLine.link] lines. */
    fun decode(raw: ByteArray, z: Int, x: Int, y: Int): List<NamedLine> {
        val bytes = if (raw.size > 2 && raw[0] == 0x1f.toByte() && raw[1] == 0x8b.toByte())
            GZIPInputStream(ByteArrayInputStream(raw)).use { it.readBytes() } else raw
        val out = ArrayList<NamedLine>()
        val bridges = ArrayList<Pair<String?, List<LatLng>>>()
        val tile = Pb(bytes, 0, bytes.size)
        while (tile.more()) {
            val (field, wire) = tile.key()
            if (field == 3 && wire == 2) {
                val (s, e) = tile.lenRange()
                readLayer(bytes, s, e, z, x, y, out, bridges)
            } else tile.skip(wire)
        }
        if (bridges.isEmpty()) return out
        // A named line lying on a bridge segment of the same class is elevated: a flyover's name must
        // not label the street a walker takes underneath it. The names layer carries no bridge flag.
        return out.map { l ->
            val segs = if (l.link) emptyList() else bridges.filter { it.first == l.cls }.map { it.second }
            if (segs.isEmpty()) l else {
                val on = l.points.count { p -> segs.any { b -> b.zipWithNext().any { (a, c) -> segDist(p, a, c) < 6.0 } } }
                if (on * 2 > l.points.size) l.copy(bridge = true) else l
            }
        }
    }

    private fun segDist(p: LatLng, a: LatLng, b: LatLng): Double {
        val k = 111_320.0 * cos(Math.toRadians(p.lat))
        val bx = (b.lng - a.lng) * k; val by = (b.lat - a.lat) * 111_320.0
        val px = (p.lng - a.lng) * k; val py = (p.lat - a.lat) * 111_320.0
        val l = bx * bx + by * by
        val t = if (l == 0.0) 0.0 else ((px * bx + py * by) / l).coerceIn(0.0, 1.0)
        return kotlin.math.hypot(px - t * bx, py - t * by)
    }

    private fun readLayer(
        b: ByteArray, s: Int, e: Int, z: Int, x: Int, y: Int,
        out: MutableList<NamedLine>, bridges: MutableList<Pair<String?, List<LatLng>>>,
    ) {
        var name = ""
        val features = ArrayList<IntRange>()
        val keys = ArrayList<String>()
        val values = ArrayList<String?>()
        var extent = 4096
        val p = Pb(b, s, e)
        while (p.more()) {
            val (field, wire) = p.key()
            when {
                field == 1 && wire == 2 -> name = p.string()
                field == 2 && wire == 2 -> p.lenRange().let { features += it.first until it.second }
                field == 3 && wire == 2 -> keys += p.string()
                field == 4 && wire == 2 -> p.lenRange().let { values += readValue(b, it.first, it.second) }
                field == 5 && wire == 0 -> extent = p.varint().toInt()
                else -> p.skip(wire)
            }
        }
        if (name != "transportation_name" && name != "transportation") return
        val bridgeLayer = name == "transportation"
        val n = (1 shl z).toDouble()
        fun toLatLng(gx: Int, gy: Int): LatLng {
            val lng = (x + gx.toDouble() / extent) / n * 360.0 - 180.0
            val my = PI * (1 - 2 * (y + gy.toDouble() / extent) / n)
            return LatLng(Math.toDegrees(atan(sinh(my))), lng)
        }
        for (range in features) {
            val f = Pb(b, range.first, range.last + 1)
            var tags = IntArray(0)
            var type = 0
            var geom = IntArray(0)
            while (f.more()) {
                val (field, wire) = f.key()
                when {
                    field == 2 && wire == 2 -> tags = f.packed()
                    field == 3 && wire == 0 -> type = f.varint().toInt()
                    field == 4 && wire == 2 -> geom = f.packed()
                    else -> f.skip(wire)
                }
            }
            if (type != 2) continue // lines only
            var fname: String? = null; var ref: String? = null; var cls: String? = null; var brunnel: String? = null
            var ramp: String? = null; var network: String? = null; var route1: String? = null
            var i = 0
            while (i + 1 < tags.size) {
                val k = keys.getOrNull(tags[i]); val v = values.getOrNull(tags[i + 1])
                when (k) {
                    "name" -> fname = v; "ref" -> ref = v; "class" -> cls = v; "brunnel" -> brunnel = v; "ramp" -> ramp = v
                    "network" -> network = v; "route_1_network" -> route1 = v
                }
                i += 2
            }
            ref = tileRef(ref, network, route1)
            if (bridgeLayer) {
                if (brunnel != "bridge" && ramp != "1") continue
                for (part in lineParts(geom) { gx, gy -> toLatLng(gx, gy) }) {
                    if (brunnel == "bridge") bridges += cls to part
                    // `ramp` also marks steps, which are paths.
                    if (ramp == "1" && cls !in NOT_CAR_ROADS) out += NamedLine("", null, cls, part, link = true)
                }
                continue
            }
            if (fname.isNullOrBlank() && ref.isNullOrBlank()) continue
            for (part in lineParts(geom) { gx, gy -> toLatLng(gx, gy) }) out += NamedLine(fname ?: ref!!, ref, cls, part)
        }
    }

    /**
     * The route number as a sign writes it. The tiles give a route's number bare ("80") and its
     * system apart (`network` "us-interstate", `route_1_network` "US:CA"): "I 80", "US 50",
     * "CA 99", "ON 401". A bare number read as a route had no shield and no compass letter. A ref
     * that already has its letters ("CR J8", "I 80 Business") and any other network stay as they are.
     * A road's ID is dropped (`isRouteId`).
     */
    internal fun tileRef(ref: String?, network: String?, route1: String?): String? {
        val r = ref?.trim()?.takeIf { it.isNotEmpty() } ?: return ref
        if (app.vela.core.nav.isRouteId(r)) return null
        if (!r.first().isDigit()) return r
        // "US:CA" or "CA:ON": the state or province code, two letters.
        val region = route1?.split(':')?.getOrNull(1)?.takeIf { it.length == 2 && it.all(Char::isUpperCase) }
        val prefix = when {
            network == "us-interstate" -> "I"
            network == "us-highway" -> "US"
            network == "us-state" -> region ?: "SR"
            network != null && network.startsWith("ca-") && route1?.startsWith("CA:") == true -> region
            else -> null
        }
        return if (prefix != null) "$prefix $r" else r
    }

    /** A line feature's geometry as its parts. Commands: MoveTo (1) starts a part, LineTo (2)
     *  extends it; zigzag deltas in tile units. A part needs two points. */
    private fun lineParts(geom: IntArray, toLatLng: (Int, Int) -> LatLng): List<List<LatLng>> {
        val parts = ArrayList<List<LatLng>>()
        var cx = 0; var cy = 0; var gi = 0
        var part = ArrayList<LatLng>()
        while (gi < geom.size) {
            val cmd = geom[gi] and 7; val count = geom[gi] ushr 3; gi++
            when (cmd) {
                1, 2 -> repeat(count) {
                    if (gi + 1 >= geom.size + 1) return@repeat
                    cx += zigzag(geom[gi]); cy += zigzag(geom[gi + 1]); gi += 2
                    if (cmd == 1 && part.size >= 2) { parts += part; part = ArrayList() }
                    else if (cmd == 1) part = ArrayList()
                    part += toLatLng(cx, cy)
                }
                else -> {}
            }
        }
        if (part.size >= 2) parts += part
        return parts
    }

    /** A road from the map's `transportation` layer with its class ("primary", "minor",
     *  "service", ...) and, for a service road, its kind ("parking_aisle", "driveway", "alley").
     *  Named or not: a parking aisle has no name, and that is the one this is read for. */
    data class RoadLine(val cls: String?, val service: String?, val points: List<LatLng>)

    // Lines a car does not drive on; a footpath along a parking aisle must not stand in for it.
    private val NOT_CAR_ROADS = setOf("path", "rail", "transit", "ferry", "aerialway", "bridleway", "cycleway", "pier")

    private val roadCache = object : LinkedHashMap<Long, List<RoadLine>>(16, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<Long, List<RoadLine>>) = size > 16
    }

    /** Roads [roadsAlong] answers with instead of reading tiles (tests). */
    @Volatile internal var testRoads: List<RoadLine>? = null

    /** Every car road in the tiles around [poly], or null when the tiles could not be read or
     *  there are more than [maxTiles] of them (8: a short stretch round a turn). With
     *  [fetchMissing] false only tiles already in hand are used and nothing is requested: the
     *  roads of the tiles in hand come back and the others are left out. A longer read
     *  ([maxTiles] over 16) is decoded for the call and not kept. */
    suspend fun roadsAlong(poly: List<LatLng>, fetchMissing: Boolean = true, maxTiles: Int = 8): List<RoadLine>? {
        testRoads?.let { return it }
        if (fetch == null) return null
        val tiles = tilesAlong(poly)
        if (tiles.isEmpty() || tiles.size > maxTiles) return null
        val keep = maxTiles <= 16
        val decoded = coroutineScope {
            tiles.map { (x, y) ->
                async {
                    val key = (x.toLong() shl 32) or y.toLong()
                    synchronized(roadCache) { roadCache[key] }?.let { return@async it }
                    val bytes = bytes(x, y, fetchMissing) ?: return@async null
                    val roads = runCatching { decodeRoads(bytes, ZOOM, x, y) }.getOrNull() ?: return@async null
                    if (keep) synchronized(roadCache) { roadCache[key] = roads }
                    roads
                }
            }.awaitAll()
        }
        if (fetchMissing && decoded.any { it == null }) return null
        if (decoded.all { it == null }) return null
        return decoded.filterNotNull().flatten()
    }

    /** The `transportation` lines of [classes] (tracks, or streets) in the tiles [poly] passes through, for laying a transit
     *  run on the map's own lines. Null when none can be read or the run crosses more than [MAX_TILES] tiles. */
    suspend fun waysAlong(poly: List<LatLng>, classes: Set<String>): List<List<LatLng>>? {
        if (fetch == null) return null
        val tiles = tilesAlong(poly)
        if (tiles.isEmpty() || tiles.size > MAX_TILES) return null
        val decoded = coroutineScope {
            tiles.map { (x, y) ->
                async { bytes(x, y, fetchMissing = true)?.let { runCatching { decodeRoads(it, ZOOM, x, y, classes) }.getOrNull() } }
            }.awaitAll()
        }
        return decoded.filterNotNull().flatten().map { it.points }.takeIf { it.isNotEmpty() }
    }

    /** The car roads of one tile's `transportation` layer, with their class and service kind. With [only], the lines of
     *  those classes instead, rails included. */
    fun decodeRoads(raw: ByteArray, z: Int, x: Int, y: Int, only: Set<String>? = null): List<RoadLine> {
        val bytes = if (raw.size > 2 && raw[0] == 0x1f.toByte() && raw[1] == 0x8b.toByte())
            GZIPInputStream(ByteArrayInputStream(raw)).use { it.readBytes() } else raw
        val out = ArrayList<RoadLine>()
        val tile = Pb(bytes, 0, bytes.size)
        while (tile.more()) {
            val (field, wire) = tile.key()
            if (field == 3 && wire == 2) {
                val (s, e) = tile.lenRange()
                readRoadsLayer(bytes, s, e, z, x, y, out, only)
            } else tile.skip(wire)
        }
        return out
    }

    private fun readRoadsLayer(b: ByteArray, s: Int, e: Int, z: Int, x: Int, y: Int, out: MutableList<RoadLine>, only: Set<String>?) {
        var name = ""
        val features = ArrayList<IntRange>()
        val keys = ArrayList<String>()
        val values = ArrayList<String?>()
        var extent = 4096
        val p = Pb(b, s, e)
        while (p.more()) {
            val (field, wire) = p.key()
            when {
                field == 1 && wire == 2 -> name = p.string()
                field == 2 && wire == 2 -> p.lenRange().let { features += it.first until it.second }
                field == 3 && wire == 2 -> keys += p.string()
                field == 4 && wire == 2 -> p.lenRange().let { values += readValue(b, it.first, it.second) }
                field == 5 && wire == 0 -> extent = p.varint().toInt()
                else -> p.skip(wire)
            }
        }
        if (name != "transportation") return
        val n = (1 shl z).toDouble()
        fun toLatLng(gx: Int, gy: Int): LatLng {
            val lng = (x + gx.toDouble() / extent) / n * 360.0 - 180.0
            val my = PI * (1 - 2 * (y + gy.toDouble() / extent) / n)
            return LatLng(Math.toDegrees(atan(sinh(my))), lng)
        }
        for (range in features) {
            val f = Pb(b, range.first, range.last + 1)
            var tags = IntArray(0)
            var type = 0
            var geom = IntArray(0)
            while (f.more()) {
                val (field, wire) = f.key()
                when {
                    field == 2 && wire == 2 -> tags = f.packed()
                    field == 3 && wire == 0 -> type = f.varint().toInt()
                    field == 4 && wire == 2 -> geom = f.packed()
                    else -> f.skip(wire)
                }
            }
            if (type != 2) continue // lines only
            var cls: String? = null; var service: String? = null; var subclass: String? = null
            var i = 0
            while (i + 1 < tags.size) {
                val k = keys.getOrNull(tags[i]); val v = values.getOrNull(tags[i + 1])
                when (k) { "class" -> cls = v; "service" -> service = v; "subclass" -> subclass = v }
                i += 2
            }
            if (if (only != null) cls !in only else cls in NOT_CAR_ROADS || subclass in NOT_CAR_ROADS) continue
            for (part in lineParts(geom) { gx, gy -> toLatLng(gx, gy) }) out += RoadLine(cls, service, part)
        }
    }

    /** A tag value as text: a string, or an integer (int 4, uint 5, sint 6) in decimal, which is
     *  how `ramp` comes. */
    private fun readValue(b: ByteArray, s: Int, e: Int): String? {
        val p = Pb(b, s, e)
        while (p.more()) {
            val (field, wire) = p.key()
            when {
                field == 1 && wire == 2 -> return p.string()
                (field == 4 || field == 5) && wire == 0 -> return p.varint().toString()
                field == 6 && wire == 0 -> return p.varint().let { (it ushr 1) xor -(it and 1) }.toString()
                else -> p.skip(wire)
            }
        }
        return null
    }

    private fun zigzag(n: Int) = (n ushr 1) xor -(n and 1)

    /** A protobuf reader over bytes[pos, end). */
    private class Pb(val b: ByteArray, var pos: Int, val end: Int) {
        fun more() = pos < end
        fun varint(): Long {
            var shift = 0; var r = 0L
            while (true) {
                val c = b[pos++].toInt() and 0xff
                r = r or ((c and 0x7f).toLong() shl shift)
                if (c < 0x80) return r
                shift += 7
            }
        }
        fun key(): Pair<Int, Int> { val k = varint().toInt(); return (k ushr 3) to (k and 7) }
        fun lenRange(): Pair<Int, Int> { val n = varint().toInt(); val s = pos; pos += n; return s to pos }
        fun string(): String { val (s, e) = lenRange(); return String(b, s, e - s, Charsets.UTF_8) }
        fun packed(): IntArray {
            val (s, e) = lenRange()
            val q = Pb(b, s, e); val out = ArrayList<Int>()
            while (q.more()) out += q.varint().toInt()
            return out.toIntArray()
        }
        fun skip(wire: Int) {
            when (wire) {
                0 -> varint()
                1 -> pos += 8
                2 -> lenRange()
                5 -> pos += 4
                else -> pos = end
            }
        }
    }
}
