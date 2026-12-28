package app.vela.core.data.camera

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.GZIPInputStream

/** One camera, decoded when it is needed from [TrafficCameraDataset]. [index] is its row there, -1 for one kept outside it (a pinned camera). */
data class TrafficCamera(
    val index: Int,
    val lat: Double,
    val lng: Double,
    val live: Boolean,
    /** The agency's own refresh time for a still, in seconds (30 when the feed did not say). */
    val refreshS: Int,
    val source: String,
    val country: String,
    val name: String,
    val url: String,
    /** How [url] gives its picture: "" = it is the picture or the playlist; else the word after `~` in the row's kind (`mp4`, `mjpeg`, `b64json`, `jsonpick`). */
    val resolver: String = "",
    /** traffic (default), city_street, beach_nature, airport, rail or other: what the view shows. */
    val category: String = "traffic",
    /** What [url] is: 's' still image, 'h' HLS playlist, 'y' YouTube live (the URL is the video id), 'p' a web page with a live view. */
    val kind: Char = if (live) 'h' else 's',
)

/**
 * The cameras that ship with the app (SPEC 4.9c): a gzip of tab-separated text built by `tools/cameras/build.py`
 * (`#vela-cameras 1 <count> <yyyymmdd>`, then `lat lng kind refresh source country name url` per row; the kind is `s` a still picture,
 * `h` an HLS playlist, `y` a YouTube broadcast or `p` a web page, with an optional `~resolver` and `^category`, e.g. `s^beach_nature`).
 * About 56,000 rows in 1.2 MB.
 *
 * Memory: the decompressed text stays as ONE byte array (names and URLs are decoded only for the few cameras
 * a viewport or a tap needs) beside flat primitive arrays for the position, kind and refresh, and a 0.1 degree
 * grid index. [parse] reads through a stream with a hard byte cap, so a corrupt or hostile file cannot grow
 * the heap without bound.
 */
class TrafficCameraDataset private constructor(
    val version: Int,
    private val blob: ByteArray,
    private val latE5: IntArray,
    private val lngE5: IntArray,
    private val live: ByteArray,
    private val refresh: ShortArray,
    private val tailStart: IntArray,
    private val tailEnd: IntArray,
    private val resolverCode: ByteArray = ByteArray(0),
    private val resolverNames: Array<String> = arrayOf(""),
    private val kindChar: ByteArray = ByteArray(0),
    private val categoryCode: ByteArray = ByteArray(0),
) {
    val size: Int get() = latE5.size

    /** Approximate heap held, for the memory-pressure log. */
    val bytesHeld: Long get() = blob.size.toLong() + size * 19L

    private val grid: HashMap<Long, IntArray> by lazy(LazyThreadSafetyMode.PUBLICATION) { buildGrid() }

    fun lat(i: Int): Double = latE5[i] / 1e5
    fun lng(i: Int): Double = lngE5[i] / 1e5
    fun isLive(i: Int): Boolean = live[i].toInt() != 0

    /** Category of row [i]; rows without a `^category` suffix are traffic cameras. */
    fun category(i: Int): String = if (i < categoryCode.size) CATEGORIES[categoryCode[i].toInt() and 0xff] else "traffic"

    /** The resolver kind of row [i] ("" for a plain still or HLS URL). */
    fun resolver(i: Int): String = if (i < resolverCode.size) resolverNames[resolverCode[i].toInt() and 0xff] else ""

    fun camera(i: Int): TrafficCamera {
        val f = String(blob, tailStart[i], tailEnd[i] - tailStart[i], Charsets.UTF_8).split('\t', limit = 4)
        return TrafficCamera(
            index = i, lat = lat(i), lng = lng(i), live = isLive(i), refreshS = refresh[i].toInt(),
            source = f.getOrElse(0) { "" }, country = f.getOrElse(1) { "" },
            name = f.getOrElse(2) { "" }, url = f.getOrElse(3) { "" }, resolver = resolver(i),
            category = category(i), kind = if (i < kindChar.size) kindChar[i].toInt().toChar() else if (isLive(i)) 'h' else 's',
        )
    }

    /** Row ids inside the box (a box that crosses the antimeridian is not supported: Vela never builds one). */
    fun inBox(south: Double, west: Double, north: Double, east: Double): IntArray {
        if (north < south || east < west) return IntArray(0)
        val out = IntArrayBuilder()
        val s = (south * 1e5).toInt(); val n = (north * 1e5).toInt()
        val w = (west * 1e5).toInt(); val e = (east * 1e5).toInt()
        val r0 = cell(south); val r1 = cell(north); val c0 = cell(west); val c1 = cell(east)
        if ((r1 - r0 + 1) * (c1 - c0 + 1) > MAX_CELLS) return IntArray(0) // a world-wide box: nothing sensible to draw
        for (r in r0..r1) for (c in c0..c1) {
            val rows = grid[key(r, c)] ?: continue
            for (i in rows) if (latE5[i] in s..n && lngE5[i] in w..e) out.add(i)
        }
        return out.toArray()
    }

    private fun buildGrid(): HashMap<Long, IntArray> {
        val tmp = HashMap<Long, IntArrayBuilder>()
        for (i in 0 until size) tmp.getOrPut(key(cell(lat(i)), cell(lng(i)))) { IntArrayBuilder() }.add(i)
        val out = HashMap<Long, IntArray>(tmp.size * 2)
        for ((k, v) in tmp) out[k] = v.toArray()
        return out
    }

    private class IntArrayBuilder {
        private var a = IntArray(8)
        private var n = 0
        fun add(v: Int) { if (n == a.size) a = a.copyOf(n * 2); a[n++] = v }
        fun toArray(): IntArray = a.copyOf(n)
    }

    companion object {
        const val CELL_DEG = 0.1
        /** Category names in code order (0 = traffic). */
        val CATEGORIES = listOf("traffic", "city_street", "beach_nature", "airport", "rail", "other")
        private const val MAX_CELLS = 40_000
        /** Decompressed size cap: the real one is about 8 MB. */
        const val DEFAULT_MAX_BYTES = 40 * 1024 * 1024
        private const val TAB: Byte = 9
        private const val NL: Byte = 10

        private fun cell(v: Double): Long = Math.floor(v / CELL_DEG).toLong()
        private fun key(r: Long, c: Long): Long = (r shl 32) xor (c and 0xffffffffL)

        /** Parse the gzip stream; null when the header is wrong or the text passes [maxBytes] decompressed. */
        fun parse(gz: InputStream, maxBytes: Int = DEFAULT_MAX_BYTES): TrafficCameraDataset? {
            val bytes = readCapped(GZIPInputStream(gz, 64 * 1024), maxBytes) ?: return null
            return parseText(bytes)
        }

        private fun readCapped(input: InputStream, max: Int): ByteArray? {
            val out = ByteArrayOutputStream(1 shl 20)
            val buf = ByteArray(64 * 1024)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > max) return null
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }

        internal fun parseText(b: ByteArray): TrafficCameraDataset? {
            fun scan(from: Int, to: Int, ch: Byte): Int { var i = from; while (i < to && b[i] != ch) i++; return i }
            val headEnd = scan(0, b.size, NL)
            val head = String(b, 0, headEnd, Charsets.UTF_8).split('\t')
            if (head.size < 4 || head[0] != "#vela-cameras" || head[1] != "1") return null
            val declared = head[2].toIntOrNull() ?: return null
            val version = head[3].toIntOrNull() ?: return null
            if (declared < 0 || declared > 2_000_000) return null
            val la = IntArray(declared); val ln = IntArray(declared); val lv = ByteArray(declared)
            val rf = ShortArray(declared); val ts = IntArray(declared); val te = IntArray(declared)
            val rc = ByteArray(declared); val names = arrayListOf("")
            val kc = ByteArray(declared); val cat = ByteArray(declared)
            var n = 0
            var p = headEnd + 1
            while (p < b.size && n < declared) {
                val end = scan(p, b.size, NL)
                if (end > p) {
                    // lat \t lng \t kind \t refresh \t tail...
                    val t1 = scan(p, end, TAB)
                    val t2 = scan(t1 + 1, end, TAB)
                    val t3 = scan(t2 + 1, end, TAB)
                    val t4 = scan(t3 + 1, end, TAB)
                    if (t4 < end) {
                        val lat = e5(b, p, t1)
                        val lng = e5(b, t1 + 1, t2)
                        if (lat != null && lng != null && lat in -9_000_000..9_000_000 && lng in -18_000_000..18_000_000) {
                            la[n] = lat; ln[n] = lng
                            // kind = letter [~resolver] [^category]: s still, h HLS, y YouTube live, p web page
                            val kl = b[t2 + 1]
                            kc[n] = kl
                            lv[n] = if (kl == 'h'.code.toByte() || kl == 'y'.code.toByte()) 1 else 0
                            var kEnd = t3
                            val caret = (t2 + 2 until t3).firstOrNull { b[it] == '^'.code.toByte() }
                            if (caret != null) {
                                kEnd = caret
                                val cn = String(b, caret + 1, t3 - caret - 1, Charsets.UTF_8)
                                val ci = CATEGORIES.indexOf(cn)
                                cat[n] = (if (ci < 0) 0 else ci).toByte()
                            }
                            if (kEnd - t2 > 3 && b[t2 + 2] == '~'.code.toByte()) {
                                val rn = String(b, t2 + 3, kEnd - t2 - 3, Charsets.UTF_8)
                                var k = names.indexOf(rn)
                                if (k < 0 && names.size < 255) { names.add(rn); k = names.size - 1 }
                                rc[n] = (if (k < 0) 0 else k).toByte()
                            }
                            rf[n] = (e5(b, t3 + 1, t4)?.div(100_000) ?: 30).coerceIn(5, 3600).toShort()
                            ts[n] = t4 + 1; te[n] = end
                            n++
                        }
                    }
                }
                p = end + 1
            }
            if (n == 0) return null
            return TrafficCameraDataset(version, b, la.copyOf(n), ln.copyOf(n), lv.copyOf(n), rf.copyOf(n), ts.copyOf(n), te.copyOf(n), rc.copyOf(n), names.toTypedArray(), kc.copyOf(n), cat.copyOf(n))
        }

        /** Decimal text between [from] and [to] as value * 1e5 ("-33.86882" -> -3386882), null when it is not a number. */
        private fun e5(b: ByteArray, from: Int, to: Int): Int? {
            if (from >= to) return null
            var i = from
            var neg = false
            if (b[i] == '-'.code.toByte()) { neg = true; i++ }
            var whole = 0L; var frac = 0L; var fd = 0; var dot = false; var any = false
            while (i < to) {
                val c = b[i].toInt()
                when {
                    c == '.'.code -> { if (dot) return null; dot = true }
                    c in 48..57 -> {
                        any = true
                        if (dot) { if (fd < 5) { frac = frac * 10 + (c - 48); fd++ } } else whole = whole * 10 + (c - 48)
                        if (whole > 20_000) return null
                    }
                    else -> return null
                }
                i++
            }
            if (!any) return null
            while (fd < 5) { frac *= 10; fd++ }
            val v = whole * 100_000 + frac
            return (if (neg) -v else v).toInt()
        }
    }
}
