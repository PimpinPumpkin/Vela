package app.vela.core.data

import app.vela.core.config.Calibration
import app.vela.core.config.CalibrationStore
import app.vela.core.model.LatLng
import app.vela.core.model.StreetViewPano
import app.vela.core.model.distanceTo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Bing Streetside, for a spot where Google has no Street View (SPEC 10.7). No key and no cookie: one
 * request lists the pictures ("bubbles") in a box, and each picture is a cube of 256 px JPEG tiles.
 */
object BingStreetside {
    /** Compiled in, so a pushed bundle can change the paths and never where they are asked. */
    const val LIST_HOST = "tiles.virtualearth.net"
    const val TILE_HOST = "t0.ssl.ak.tiles.virtualearth.net"
    const val DEFAULT_LIST_PATH = "/tiles/cmd/StreetSideBubbleMetaData?north={N}&south={S}&east={E}&west={W}&count={COUNT}"
    const val DEFAULT_TILE_PATH = "/tiles/hs{KEY}.jpg?g=0&n=z"

    const val TILE = 256
    const val COPYRIGHT = "\u00A9 Microsoft"
    private const val PREFIX = "bing:"

    /** Half the side of the box asked for, in meters. The reply is cut at [COUNT] with no order to
     *  it, so a wide box in a town can miss the nearest picture: the small one is asked first. */
    private val BOX_M = doubleArrayOf(40.0, 200.0)
    private const val COUNT = 300

    /** Faces clockwise from the way the car drove, then up and down. */
    private val FACES = listOf("01", "02", "03", "10", "11", "12")
    private val DATE = Regex("""(\d{1,2})/(\d{1,2})/(\d{4})""")

    @Volatile internal var source: () -> Calibration = { CalibrationStore.latest }

    /** Whether a pano came from here: its id carries the prefix, so it is never asked of Google. */
    fun isBing(panoId: String): Boolean = panoId.startsWith(PREFIX)

    class Bubble(
        val id: Long, val at: LatLng, val headingDeg: Double, val year: Int?, val month: Int?,
        /** The day it was taken, as milliseconds: pictures of one drive are close in it. */
        val takenMs: Long?,
    )

    /** The picture nearest [at], or [panoId] itself, with the ones it leads to. Null when there is
     *  none within the boxes, on a failure, or with the `bingStreetOff` dial set. */
    suspend fun pano(http: OkHttpClient, at: LatLng, panoId: String? = null): StreetViewPano? = withContext(Dispatchers.IO) {
        val c = source()
        if (c.tune("bingStreetOff", 0.0) >= 0.5) return@withContext null
        val want = panoId?.removePrefix(PREFIX)?.toLongOrNull()
        for (half in BOX_M) {
            val all = parse(get(http, listUrl(c, at, half))?.decodeToString() ?: return@withContext null)
            val hit = (if (want != null) all.firstOrNull { it.id == want } else null) ?: all.minByOrNull { it.at.distanceTo(at) } ?: continue
            return@withContext toPano(hit, all)
        }
        null
    }

    internal fun listUrl(c: Calibration, at: LatLng, halfM: Double): String {
        fun num(x: Double) = String.format(Locale.US, "%.6f", x)
        val dLat = halfM / 111_320.0
        val dLng = dLat / cos(Math.toRadians(at.lat)).coerceAtLeast(0.01)
        return "https://$LIST_HOST" + c.bingStreetListPath
            .replace("{N}", num((at.lat + dLat).coerceAtMost(90.0))).replace("{S}", num((at.lat - dLat).coerceAtLeast(-90.0)))
            .replace("{E}", num((at.lng + dLng).coerceAtMost(180.0))).replace("{W}", num((at.lng - dLng).coerceAtLeast(-180.0)))
            .replace("{COUNT}", COUNT.toString())
    }

    /** The bubbles in a reply. One that cannot be read is left out. */
    fun parse(body: String): List<Bubble> {
        val rows = runCatching { Json.parseToJsonElement(body) as? JsonArray }.getOrNull() ?: return emptyList()
        return rows.mapNotNull { row ->
            val o = row as? JsonObject ?: return@mapNotNull null
            fun long(e: JsonObject, k: String) = (e[k] as? JsonPrimitive)?.longOrNull
            fun num(k: String) = (o[k] as? JsonPrimitive)?.doubleOrNull
            val id = long(o, "id") ?: return@mapNotNull null
            val at = LatLng(num("la") ?: return@mapNotNull null, num("lo") ?: return@mapNotNull null)
            val date = (o["cd"] as? JsonPrimitive)?.content?.let { DATE.find(it) }
            val (month, day, year) = date?.destructured?.toList()?.map { it.toInt() } ?: listOf(null, null, null)
            val taken = if (year == null) null else runCatching {
                java.time.LocalDate.of(year, month!!, day!!).toEpochDay() * 86_400_000L
            }.getOrNull()
            Bubble(id, at, num("he") ?: 0.0, year, month, taken)
        }
    }

    /** The viewer's id for [b]. */
    fun id(b: Bubble): String = PREFIX + b.id

    internal fun toPano(b: Bubble, all: List<Bubble>) = StreetViewPano(
        panoId = id(b), lat = b.at.lat, lng = b.at.lng, headingDeg = b.headingDeg,
        copyright = COPYRIGHT, captureYear = b.year, captureMonth = b.month,
        neighbors = BingWalk.links(b, all),
    )

    /** The tile at ([x], [y]) of a face at [level], where a face is 2^level tiles a side: the picture's
     *  number in base 4 on 16 digits, the face, then one digit per level. */
    internal fun tileKey(id: Long, face: String, level: Int, x: Int, y: Int): String = buildString {
        append(id.toString(4).padStart(16, '0')).append(face)
        for (i in level - 1 downTo 0) append(((x shr i) and 1) + 2 * ((y shr i) and 1))
    }

    /** The six faces of [panoId] at [level], each a square of ARGB pixels, or null if any tile is missing.
     *  [decode] turns a tile's JPEG into its 256 by 256 pixels. */
    suspend fun faces(http: OkHttpClient, panoId: String, level: Int, decode: (ByteArray) -> IntArray?): List<IntArray>? = coroutineScope {
        val id = panoId.removePrefix(PREFIX).toLongOrNull() ?: return@coroutineScope null
        val path = source().bingStreetTilePath
        val n = 1 shl level
        val side = TILE * n
        FACES.map { face ->
            val out = IntArray(side * side)
            val whole = (0 until n * n).map { t ->
                async(Dispatchers.IO) {
                    val x = t % n; val y = t / n
                    val px = get(http, "https://$TILE_HOST" + path.replace("{KEY}", tileKey(id, face, level, x, y)))
                        ?.let(decode)?.takeIf { it.size == TILE * TILE } ?: return@async false
                    for (r in 0 until TILE) System.arraycopy(px, r * TILE, out, (y * TILE + r) * side + x * TILE, TILE)
                    true
                }
            }.awaitAll()
            if (whole.any { !it }) return@coroutineScope null
            out
        }
    }

    /**
     * The cube as the flat 360 by 180 degree picture the viewer takes, one row at a time so the whole
     * picture is never held twice. The middle column looks the way the car drove and the view turns
     * clockwise to the right, as in Google's.
     */
    fun toEquirect(faces: List<IntArray>, width: Int, row: (y: Int, pixels: IntArray) -> Unit) {
        val height = width / 2
        val side = kotlin.math.sqrt(faces[0].size.toDouble()).toInt()
        val cosLon = DoubleArray(width) { cos((it + 0.5) / width * 2 * PI - PI) }
        val sinLon = DoubleArray(width) { sin((it + 0.5) / width * 2 * PI - PI) }
        val line = IntArray(width)
        for (j in 0 until height) {
            val lat = PI / 2 - (j + 0.5) / height * PI
            val flat = cos(lat); val y = sin(lat)
            for (i in 0 until width) line[i] = colorAt(faces, side, sinLon[i] * flat, y, cosLon[i] * flat)
            row(j, line)
        }
    }

    /** The color in the direction ([x] right, [y] up, [z] the way the car drove). */
    private fun colorAt(faces: List<IntArray>, side: Int, x: Double, y: Double, z: Double): Int {
        val ax = abs(x); val ay = abs(y); val az = abs(z)
        return when {
            ay > ax && ay > az -> if (y > 0) sample(faces[4], side, x / ay, -z / ay) else sample(faces[5], side, x / ay, z / ay)
            az >= ax -> if (z > 0) sample(faces[0], side, x / z, y / z) else sample(faces[2], side, x / z, y / -z)
            x > 0 -> sample(faces[1], side, -z / x, y / x)
            else -> sample(faces[3], side, z / -x, y / -x)
        }
    }

    /** A photo of the cube as a camera takes it, straight lines straight: [w] by [h] pixels, [fovDeg] wide, level, turned
     *  [turnDeg] clockwise from the way the car drove. */
    fun photo(faces: List<IntArray>, turnDeg: Double, w: Int, h: Int, fovDeg: Double): IntArray {
        val side = kotlin.math.sqrt(faces[0].size.toDouble()).toInt()
        val half = kotlin.math.tan(Math.toRadians(fovDeg / 2))
        val s = sin(Math.toRadians(turnDeg)); val c = cos(Math.toRadians(turnDeg))
        val out = IntArray(w * h)
        for (j in 0 until h) {
            val y = (1 - 2 * (j + 0.5) / h) * half * h / w
            for (i in 0 until w) {
                val x = (2 * (i + 0.5) / w - 1) * half
                out[j * w + i] = colorAt(faces, side, x * c + s, y, c - x * s)
            }
        }
        return out
    }

    /** The color at ([u], [v]) of a face, each from -1 to 1, right and up, between its four pixels. */
    private fun sample(img: IntArray, s: Int, u: Double, v: Double): Int {
        val px = ((u + 1) / 2 * s - 0.5).coerceIn(0.0, s - 1.001)
        val py = ((1 - v) / 2 * s - 0.5).coerceIn(0.0, s - 1.001)
        val i = py.toInt() * s + px.toInt()
        val fx = px - px.toInt(); val fy = py - py.toInt()
        val a = img[i]; val b = img[i + 1]; val c = img[i + s]; val d = img[i + s + 1]
        fun ch(sh: Int): Int = (
            ((a shr sh) and 255) * (1 - fx) * (1 - fy) + ((b shr sh) and 255) * fx * (1 - fy) +
                ((c shr sh) and 255) * (1 - fx) * fy + ((d shr sh) and 255) * fx * fy + 0.5
            ).toInt()
        return (255 shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /** Asked uncompressed: the list's gzip reply ends without its closing bytes, which OkHttp takes for a broken one, so no picture was ever found. */
    private fun get(http: OkHttpClient, url: String): ByteArray? = runCatching {
        val req = Request.Builder().url(url).header("User-Agent", source().userAgent).header("Accept-Encoding", "identity").build()
        http.newBuilder().cookieJar(CookieJar.NO_COOKIES).build().newCall(req).execute().use { r ->
            r.body?.takeIf { r.isSuccessful && it.contentLength() < MAX_BYTES }?.bytes()
        }
    }.getOrNull()

    private const val MAX_BYTES = 4L * 1024 * 1024

    /** Whether a pushed path can be used: from the root, printable, with what the code fills in. */
    internal fun usablePath(s: String, vararg needs: String): Boolean =
        s.startsWith("/") && s.length <= 1000 && s.all { it.code in 0x21..0x7E } && needs.all { it in s }
}
