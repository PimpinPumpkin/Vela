package app.vela.core.safety

import app.vela.core.model.LatLng
import java.io.ByteArrayInputStream
import kotlinx.coroutines.sync.withLock
import java.time.format.DateTimeFormatter
import java.util.zip.GZIPInputStream

/** One decoded geobuf feature: its properties by name and its geometry (type 0 point .. 5 multipolygon); [coords] are flat lng,lat pairs already divided by 10^precision, [parts] the point ranges of each ring or line (a point or multipoint is one part). */
internal class GeobufFeature(val props: Map<String, Any?>, val type: Int, val coords: DoubleArray, val parts: List<IntRange>)

/**
 * A minimal reader for Mapbox geobuf (protobuf): a feature collection with a shared key table and value table, each
 * feature holding packed key/value index pairs and one geometry whose coordinates are zig-zag deltas. Deltas run on
 * across the points of a point or multipoint, and restart from zero at the start of every ring or line (as the
 * reference decoder does); a multipolygon's lengths are nested (polygon count, then per polygon its ring count and
 * each ring's point count). Gzip is undone when the bytes start with its magic (the result is capped at [MAX_BYTES]).
 * Only what the Queensland Police online crime map sends is read; null when the bytes are not a well-formed feature
 * collection (every length is checked against its buffer, so garbage cannot loop or run past the end).
 */
internal object Geobuf {
    const val MAX_BYTES = 8 * 1024 * 1024

    private class Reader(val b: ByteArray, var pos: Int = 0, val end: Int = b.size) {
        fun more() = pos < end
        fun varint(): Long {
            var r = 0L
            var s = 0
            while (pos < end) {
                val c = b[pos++].toInt() and 0xff
                r = r or ((c and 0x7f).toLong() shl s)
                if (c and 0x80 == 0) return r
                s += 7
                if (s > 63) break
            }
            throw IllegalArgumentException("bad varint")
        }
        private fun take(n: Long): Int {
            if (n < 0 || n > end - pos) throw IllegalArgumentException("bad length")
            return n.toInt()
        }
        fun bytes(): Reader {
            val n = take(varint())
            return Reader(b, pos, pos + n).also { pos += n }
        }
        fun skip(wire: Int) {
            when (wire) {
                0 -> varint()
                1 -> pos += take(8)
                2 -> pos += take(varint())
                5 -> pos += take(4)
                else -> throw IllegalArgumentException("wire type")
            }
        }
        fun fixed64(): Long {
            val n = take(8)
            return java.nio.ByteBuffer.wrap(b, pos, n).order(java.nio.ByteOrder.LITTLE_ENDIAN).long.also { pos += n }
        }
        fun string(): String = bytes().let { String(b, it.pos, it.end - it.pos, Charsets.UTF_8) }
        fun packed(): LongArray {
            val r = bytes()
            val out = ArrayList<Long>()
            while (r.more()) out += r.varint()
            return out.toLongArray()
        }
    }

    private fun zigzag(n: Long): Long = (n ushr 1) xor -(n and 1)

    private fun value(r: Reader): Any? {
        var v: Any? = null
        while (r.more()) {
            val tag = r.varint().toInt()
            when (tag) {
                (1 shl 3) or 2, (6 shl 3) or 2 -> v = r.string()
                (2 shl 3) or 1 -> v = java.lang.Double.longBitsToDouble(r.fixed64())
                (3 shl 3) -> v = r.varint().toDouble()
                (4 shl 3) -> v = -r.varint().toDouble()
                (5 shl 3) -> v = r.varint() != 0L
                else -> r.skip(tag and 7)
            }
        }
        return v
    }

    /** The point ranges of the rings or lines of a geometry with [points] points, empty when its lengths do not add up. */
    private fun partsOf(type: Int, lengths: IntArray, points: Int): List<IntRange> {
        val counts = ArrayList<Int>()
        when {
            type == 5 && lengths.isNotEmpty() -> {
                var i = 0
                val polys = lengths[i++]
                repeat(polys) {
                    val rings = lengths.getOrNull(i++) ?: return emptyList()
                    repeat(rings) { counts += lengths.getOrNull(i++) ?: return emptyList() }
                }
            }
            (type == 3 || type == 4) && lengths.isNotEmpty() -> counts += lengths.toList()
            else -> counts += points
        }
        val out = ArrayList<IntRange>()
        var at = 0
        for (n in counts) {
            if (n == 0) continue // an empty ring or line carries no points: it must not consume a restart
            if (n < 0 || n > points - at) return emptyList()
            out += at until at + n
            at += n
        }
        return out
    }

    fun decode(raw: ByteArray): List<GeobufFeature>? = try {
        val bytes = if (raw.size > 2 && raw[0] == 0x1f.toByte() && raw[1] == 0x8b.toByte()) {
            GZIPInputStream(ByteArrayInputStream(raw)).use { gz ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = gz.read(buf)
                    if (n < 0) break
                    if (out.size() + n > MAX_BYTES) throw IllegalArgumentException("too large")
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
        } else raw
        val top = Reader(bytes)
        val keys = ArrayList<String>()
        var precision = 6
        var dimensions = 2
        var collection: Reader? = null
        while (top.more()) {
            val tag = top.varint().toInt()
            when (tag) {
                (1 shl 3) or 2 -> keys += top.string()
                (2 shl 3) -> dimensions = top.varint().toInt()
                (3 shl 3) -> precision = top.varint().toInt()
                (4 shl 3) or 2 -> collection = top.bytes()
                else -> top.skip(tag and 7)
            }
        }
        // Coordinates are read as flat lng,lat pairs: a 3-D buffer would silently pair a height with the next point.
        if (dimensions != 2) throw IllegalArgumentException("dimensions")
        val scale = Math.pow(10.0, precision.toDouble())
        val c = collection ?: throw IllegalArgumentException("no collection")
        val features = ArrayList<Reader>()
        val shared = ArrayList<Any?>()
        while (c.more()) {
            val tag = c.varint().toInt()
            when (tag) {
                (1 shl 3) or 2 -> features += c.bytes()
                (13 shl 3) or 2 -> shared += value(c.bytes())
                else -> c.skip(tag and 7)
            }
        }
        features.map { f ->
            var type = 0
            var lengths = IntArray(0)
            var deltas = LongArray(0)
            val own = ArrayList<Any?>()
            var props = LongArray(0)
            while (f.more()) {
                val tag = f.varint().toInt()
                when (tag) {
                    (1 shl 3) or 2 -> {
                        val g = f.bytes()
                        while (g.more()) {
                            val gt = g.varint().toInt()
                            when (gt) {
                                (1 shl 3) -> type = g.varint().toInt()
                                // A packed field the writer split in two still belongs to the same list.
                                (2 shl 3) or 2 -> lengths += g.packed().map { it.toInt() }.toIntArray()
                                (3 shl 3) or 2 -> deltas += g.packed()
                                else -> g.skip(gt and 7)
                            }
                        }
                    }
                    (13 shl 3) or 2 -> own += value(f.bytes())
                    (14 shl 3) or 2 -> props += f.packed()
                    else -> f.skip(tag and 7)
                }
            }
            val points = deltas.size / 2
            val parts = partsOf(type, lengths, points)
            val coords = DoubleArray(points * 2)
            val restart = type in 2..5
            var sx = 0L
            var sy = 0L
            var next = 0
            for (i in 0 until points) {
                if (restart && next < parts.size && i == parts[next].first) { sx = 0; sy = 0; next++ }
                sx += zigzag(deltas[2 * i]); sy += zigzag(deltas[2 * i + 1])
                coords[2 * i] = sx / scale; coords[2 * i + 1] = sy / scale
            }
            val table = if (own.isNotEmpty()) own else shared
            val map = HashMap<String, Any?>()
            var i = 0
            while (i + 1 < props.size) {
                val k = keys.getOrNull(props[i].toInt())
                if (k != null) map[k] = table.getOrNull(props[i + 1].toInt())
                i += 2
            }
            GeobufFeature(map, type, coords, parts)
        }
    } catch (e: Exception) {
        null
    }
}

/**
 * Queensland (5.5 M), point level: the Queensland Police Service's Online Crime Map (the public page's own calls, its
 * API key is in the page's script and sent as the site sends it). The page lists areas as geobuf: `/dev/lut` holds
 * every suburb's bounding box, `/dev/lut/<id>` its polygon, `/dev/offences/<MM-dd-yyyy>/<MM-dd-yyyy>/<id>` every
 * offence of the suburb in the range as points with a Unix time and a QPS offence code. The request carries
 * `Authorization: Basic base64(reverse(epoch millis))` as the page builds it. Per place: the suburb list once per day,
 * the polygons of the suburbs whose box holds the place (usually one), then one request for the 24 months of that
 * suburb plus any neighbour whose box meets the 300 m circle. A point outside every Queensland suburb is no data, never quiet. Offence
 * codes: homicide 10 and 20, assault 90 and other offences against the person 180 = violence; 150 = robbery; 300
 * unlawful use of a motor vehicle = vehicle (theft from a vehicle sits in "other theft" 310 and cannot be told apart,
 * so the vehicle count is thefts of vehicles only); 645 Weapons Act = weapons. Time of day is Queensland time (UTC+10,
 * no daylight saving).
 */
class QueenslandSource(
    private val fetcher: SafetyFetcher,
    private val clock: () -> Long = System::currentTimeMillis,
) : SafetySource {
    override val id = "queensland"
    override val attribution = "Queensland Police Service, Online Crime Map"

    private class Suburb(val id: Int, val label: String, val west: Double, val south: Double, val east: Double, val north: Double) {
        fun boxContains(lat: Double, lng: Double) = lat in south..north && lng in west..east
        val area: Double get() = (east - west) * (north - south)
    }

    private class Lut(val atMs: Long, val suburbs: List<Suburb>)

    @Volatile private var lut: Lut? = null

    private fun headers(): Map<String, String> = mapOf(
        "x-api-key" to API_KEY,
        "Authorization" to "Basic " + java.util.Base64.getEncoder().encodeToString(clock().toString().reversed().toByteArray()),
        "Origin" to "https://qps-ocm.s3-ap-southeast-2.amazonaws.com",
        "Referer" to "https://qps-ocm.s3-ap-southeast-2.amazonaws.com/index.html",
    )

    private val lutLock = kotlinx.coroutines.sync.Mutex()

    private fun freshLut(): List<Suburb>? = lut?.takeIf { clock() - it.atMs in 0 until LUT_TTL_MS }?.suburbs

    private suspend fun suburbs(): List<Suburb>? {
        freshLut()?.let { return it }
        return lutLock.withLock { freshLut() ?: fetchLut() }
    }

    private suspend fun fetchLut(): List<Suburb>? {
        val features = fetcher.getBytes("$BASE/lut", headers())?.let { Geobuf.decode(it) } ?: return null
        val list = features.mapNotNull { f ->
            if (f.props["type"] != "Suburb" || f.coords.size < 4) return@mapNotNull null
            val id = (f.props["objectid"] as? Double)?.toInt() ?: return@mapNotNull null
            val label = f.props["label"] as? String ?: return@mapNotNull null
            Suburb(id, label, minOf(f.coords[0], f.coords[2]), minOf(f.coords[1], f.coords[3]), maxOf(f.coords[0], f.coords[2]), maxOf(f.coords[1], f.coords[3]))
        }
        if (list.isEmpty()) return null
        lut = Lut(clock(), list)
        return list
    }

    /** Even-odd test of a point against every ring of a polygon feature (a hole or an island flips it, as it should). */
    internal fun inside(f: GeobufFeature, lat: Double, lng: Double): Boolean {
        var odd = false
        for (part in f.parts) {
            if (part.isEmpty()) continue
            var j = part.last
            for (i in part) {
                val xi = f.coords[2 * i]; val yi = f.coords[2 * i + 1]
                val xj = f.coords[2 * j]; val yj = f.coords[2 * j + 1]
                if ((yi > lat) != (yj > lat) && lng < (xj - xi) * (lat - yi) / (yj - yi) + xi) odd = !odd
                j = i
            }
        }
        return odd
    }

    private suspend fun suburbAt(p: LatLng): Suburb? {
        val candidates = (suburbs() ?: return null).filter { it.boxContains(p.lat, p.lng) }.sortedBy { it.area }.take(MAX_CANDIDATES)
        for (s in candidates) {
            val poly = fetcher.getBytes("$BASE/lut/${s.id}", headers())?.let { Geobuf.decode(it) }?.firstOrNull() ?: continue
            if (inside(poly, p.lat, p.lng)) return s
        }
        return null
    }

    internal fun category(code: Int): SafetyCategory? = when (code) {
        10, 20, 90, 180 -> SafetyCategory.VIOLENCE
        150 -> SafetyCategory.ROBBERY
        300 -> SafetyCategory.VEHICLE
        645 -> SafetyCategory.WEAPONS
        else -> null
    }

    override suspend fun load(req: SafetyRequest): SafetyData? {
        val suburb = suburbAt(req.center) ?: return null
        // Offences just over a suburb border are still inside the circle: every suburb whose box meets the
        // circle is asked too (usually only the place's own). A neighbour that fails marks the counts
        // truncated (lower bounds), never silently complete; the place's own suburb failing is no data.
        val dLat = req.radiusM / 110_574.0
        val dLng = req.radiusM / (111_320.0 * kotlin.math.cos(Math.toRadians(req.center.lat.coerceIn(-85.0, 85.0))))
        val allNeighbours = (suburbs() ?: return null).filter { s ->
            s.id != suburb.id && s.south <= req.center.lat + dLat && s.north >= req.center.lat - dLat &&
                s.west <= req.center.lng + dLng && s.east >= req.center.lng - dLng
        }.sortedBy { it.area }
        // The neighbour list is capped: suburbs past the cap are never asked, so a cut list is a lower bound.
        val neighbours = allNeighbours.take(MAX_CANDIDATES - 1)
        var incomplete = allNeighbours.size > neighbours.size
        val fmt = DateTimeFormatter.ofPattern("MM-dd-yyyy", java.util.Locale.ROOT)
        fun offencesUrl(s: Suburb) = "$BASE/offences/${req.window.priorStart.format(fmt)}/${req.window.end.format(fmt)}/${s.id}"
        val records = ArrayList<CrimeRecord>()
        for (s in listOf(suburb) + neighbours) {
            val features = fetcher.getBytes(offencesUrl(s), headers())?.let { Geobuf.decode(it) }
            if (features == null) {
                if (s.id == suburb.id) return null
                incomplete = true
                continue
            }
            for (f in features) {
                if (f.coords.size < 2) continue
                val cat = category((f.props["o_code"] as? Double)?.toInt() ?: continue) ?: continue
                val t = (f.props["date"] as? Double)?.toLong() ?: continue
                val local = t + QLD_OFFSET_S
                records += CrimeRecord(f.coords[1], f.coords[0], cat, Math.floorDiv(local, 86_400L), (Math.floorMod(local, 86_400L) / 3600).toInt(), cat == SafetyCategory.WEAPONS)
            }
        }
        if (records.isEmpty()) return null
        return PointData(
            id, records, req.window.periodLabel(),
            monthsCovered = 12, priorYearCovered = true, truncated = incomplete, tracked = TRACKED,
        )
    }

    /** Queensland-wide offences of the 12 months to November 2026 per category (the state's 7 regions, month by month, measured 2026-11-29: 11 months scaled to 12). */
    override suspend fun cityTotals(window: SafetyWindow): Map<SafetyCategory, Int>? = STATE_TOTALS

    companion object {
        const val BASE = "https://4w0qhtalkj.execute-api.ap-southeast-2.amazonaws.com/dev"
        const val API_KEY = "XoeWxarxOs1PKmZ2UkAnm8LfSjo29sei4P01NEbo"
        const val LUT_TTL_MS = 24L * 3_600_000
        const val MAX_CANDIDATES = 4
        const val QLD_OFFSET_S = 10L * 3600
        val TRACKED = setOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE, SafetyCategory.WEAPONS)
        val STATE_TOTALS: Map<SafetyCategory, Int> = mapOf(
            SafetyCategory.VIOLENCE to 49_082, SafetyCategory.ROBBERY to 2_198,
            SafetyCategory.VEHICLE to 15_165, SafetyCategory.WEAPONS to 10_696,
        )
    }
}
