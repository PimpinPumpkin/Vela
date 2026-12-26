package app.vela.core.data.camera

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.GZIPInputStream

/** One camera, decoded when it is needed from [TrafficCameraDataset]. [index] is its row there, -1 for one kept outside it (a pinned camera). */
data class TrafficCamera(
    val index: Int,
    val lat: Double,
    val lng: Double,
    /** Live video: a stream of any kind. A clip the operator renews is not ([motion]). */
    val live: Boolean,
    /** The agency's own refresh time for a still, in seconds (30 when the feed did not say). */
    val refreshS: Int,
    val source: String,
    val country: String,
    val name: String,
    val url: String,
    /** How [url] gives its picture: "" = it is the picture or the playlist; else the word after `~` in the row's kind (`mp4`, `mjpeg`, `b64json`, `jsonpick`, `jsonurl`). */
    val resolver: String = "",
    /** traffic (default), city_street, beach_nature, airport, rail or other: what the view shows. */
    val category: String = "traffic",
    /** What [url] is: 's' still image, 'h' HLS playlist, 'y' YouTube live (the URL is the video id), 'p' a web page with a live view. */
    val kind: Char = if (live) 'h' else 's',
) {
    /** What the camera shows, in the words of every list and sheet: only [LIVE] is ever called live. */
    enum class Motion { LIVE, CLIP, PAGE, STILL }

    val motion: Motion get() = if (live) Motion.LIVE else if (resolver == "mp4") Motion.CLIP else if (kind == 'p') Motion.PAGE else Motion.STILL

    /** Live or a renewed clip: the live pin color, and kept by the live filters. */
    val moving: Boolean get() = motion == Motion.LIVE || motion == Motion.CLIP
}

/**
 * The cameras that ship with the app (SPEC 4.9c): a gzip of tab-separated text built by `tools/cameras/build.py`
 * (`#vela-cameras 1 <count> <yyyymmdd>`, then `lat lng kind refresh source country name url` per row; the kind is `s` a still picture,
 * `h` an HLS playlist, `y` a YouTube broadcast or `p` a web page, with an optional `~resolver`, `~geo` (it plays only inside the row's
 * country) and `^category`, e.g. `s~mjpeg~geo` or `s^beach_nature`).
 *
 * Memory: the end of each line (source, country, name, address) stays as bytes in blocks of 256 KB, decoded only for the few cameras
 * a viewport or a tap needs, beside flat primitive arrays for the position, kind and refresh, and a 0.1 degree grid index. [parse] reads
 * line by line, so loading needs hardly more than what is kept, and stops at a byte cap, so a broken file cannot grow the heap without bound.
 */
class TrafficCameraDataset private constructor(
    val version: Int,
    private val latE5: IntArray,
    private val lngE5: IntArray,
    private val refresh: ShortArray,
    /** Where a row's text starts: the block in the high bits, the place in it in the low [BLOCK_BITS]; it runs to the line end. */
    private val tailAt: IntArray,
    private val blocks: Array<ByteArray>,
    private val kindChar: ByteArray,
    private val resolverCode: ByteArray,
    private val resolverNames: Array<String>,
    private val categoryCode: ByteArray,
    private val homeCode: ByteArray,
    private val homeNames: Array<String>,
) {
    val size: Int get() = latE5.size

    /** Approximate heap held, for the memory-pressure log. */
    val bytesHeld: Long get() = blocks.sumOf { it.size.toLong() } + size * 18L

    private val movingResolver = BooleanArray(resolverNames.size) { resolverNames[it] == "mp4" || resolverNames[it] == "mjpeg" }

    private val grid: HashMap<Long, IntArray> by lazy(LazyThreadSafetyMode.PUBLICATION) { buildGrid() }

    fun lat(i: Int): Double = latE5[i] / 1e5
    fun lng(i: Int): Double = lngE5[i] / 1e5
    fun isLive(i: Int): Boolean = kindChar[i] == HLS || kindChar[i] == YOUTUBE

    /** Moving pictures of any kind: [isLive], a clip the operator renews every few minutes, or an MJPEG stream. */
    fun isMoving(i: Int): Boolean = isLive(i) || movingResolver[resolverCode[i].toInt() and 0xff]

    /** Category of row [i]; rows without a `^category` suffix are traffic cameras. */
    fun category(i: Int): String = CATEGORIES[categoryCode[i].toInt()]

    /** The only country row [i] plays in (its `cc`, for a row marked `~geo`), "" for a camera that plays from anywhere. */
    fun homeCountry(i: Int): String = homeNames[homeCode[i].toInt() and 0xff]

    /** The resolver kind of row [i] ("" for a plain still or HLS URL). */
    fun resolver(i: Int): String = resolverNames[resolverCode[i].toInt() and 0xff]

    fun camera(i: Int): TrafficCamera {
        val block = blocks[tailAt[i] ushr BLOCK_BITS]
        val from = tailAt[i] and (BLOCK - 1)
        var to = from
        while (block[to] != NL) to++
        val f = String(block, from, to - from, Charsets.UTF_8).split('\t', limit = 4)
        return TrafficCamera(
            index = i, lat = lat(i), lng = lng(i), live = isLive(i) || resolver(i) == "mjpeg", refreshS = refresh[i].toInt(),
            source = f.getOrElse(0) { "" }, country = f.getOrElse(1) { "" },
            name = f.getOrElse(2) { "" }, url = f.getOrElse(3) { "" }, resolver = resolver(i),
            category = category(i), kind = kindChar[i].toInt().toChar(),
        )
    }

    /** The country of the camera nearest to a point, "" with none within about 100 km. Good enough to say which country the phone is in without a map of borders. */
    fun countryNear(lat: Double, lng: Double): String {
        val near = inBox(lat - 1.0, lng - 1.0, lat + 1.0, lng + 1.0).minByOrNull { CameraBrowseModel.distanceKm(lat, lng, lat(it), lng(it)) } ?: return ""
        return camera(near).country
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
        /** Decompressed size cap: a row takes about 140 bytes, so this is about 1.9 million cameras. */
        const val DEFAULT_MAX_BYTES = 256 * 1024 * 1024
        private const val BLOCK_BITS = 18
        private const val BLOCK = 1 shl BLOCK_BITS
        private const val TAB: Byte = 9
        private const val NL: Byte = 10
        private const val HLS: Byte = 104 // 'h'
        private const val YOUTUBE: Byte = 121 // 'y'
        private const val CARET: Byte = 94 // '^'

        private fun cell(v: Double): Long = Math.floor(v / CELL_DEG).toLong()
        private fun key(r: Long, c: Long): Long = (r shl 32) xor (c and 0xffffffffL)

        /** Parse the gzip stream; null when it cannot be read, its header is wrong or its text passes [maxBytes], and [onRefused] hears why. */
        fun parse(gz: InputStream, maxBytes: Int = DEFAULT_MAX_BYTES, onRefused: (String) -> Unit = {}): TrafficCameraDataset? =
            try { read(Lines(GZIPInputStream(gz, 64 * 1024), maxBytes)) } catch (e: IOException) { onRefused(e.toString()); null }

        /** The version in the header of the gzip stream, read without the rest of the file; null when that is no camera list. */
        fun version(gz: InputStream): Int? = try { head(Lines(GZIPInputStream(gz), 64 * 1024 * 1024)).second } catch (e: IOException) { null }

        internal fun parseText(b: ByteArray): TrafficCameraDataset? = try { read(Lines(ByteArrayInputStream(b), Int.MAX_VALUE)) } catch (e: IOException) { null }

        /** The lines of a stream, one at a time and in place: [buf] from [start] until [end]. The buffer grows only for a line longer than itself. */
        private class Lines(private val input: InputStream, private val max: Int) {
            var buf = ByteArray(64 * 1024)
                private set
            var start = 0
                private set
            var end = 0
                private set
            private var after = 0
            private var filled = 0
            private var total = 0L
            private var done = false

            fun next(): Boolean {
                start = after
                var p = start
                while (true) {
                    while (p < filled && buf[p] != NL) p++
                    if (p < filled) { end = p; after = p + 1; return true }
                    if (done) { end = p; after = p; return p > start }
                    if (start > 0) { // the unfinished line moves to the front
                        System.arraycopy(buf, start, buf, 0, filled - start)
                        filled -= start; p -= start; start = 0
                    }
                    if (filled == buf.size) buf = buf.copyOf(buf.size * 2)
                    val n = input.read(buf, filled, buf.size - filled)
                    if (n < 0) done = true else { filled += n; total += n }
                    if (total > max) throw IOException("more than $max bytes of text")
                }
            }
        }

        /** The kept ends of the lines, each closed by a line end, in blocks: nothing is copied over when more is added. */
        private class Tails {
            val blocks = ArrayList<ByteArray>()
            private var cur = ByteArray(BLOCK)
            private var used = 0

            fun add(b: ByteArray, from: Int, to: Int): Int {
                val len = to - from
                if (used + len + 1 > cur.size) { close(); cur = ByteArray(maxOf(BLOCK, len + 1)); used = 0 }
                val at = (blocks.size shl BLOCK_BITS) or used
                System.arraycopy(b, from, cur, used, len)
                cur[used + len] = NL
                used += len + 1
                return at
            }

            fun close() { blocks.add(cur.copyOf(used)) }
        }

        /** The header's row count and version. */
        private fun head(lines: Lines): Pair<Int, Int> {
            val f = if (lines.next()) String(lines.buf, lines.start, lines.end - lines.start, Charsets.UTF_8).split('\t') else emptyList()
            val count = f.getOrNull(2)?.toIntOrNull()
            val version = f.getOrNull(3)?.toIntOrNull()
            if (f.size < 4 || f[0] != "#vela-cameras" || f[1] != "1" || count == null || version == null || count !in 0..2_000_000) throw IOException("no camera list header")
            return count to version
        }

        private fun read(lines: Lines): TrafficCameraDataset {
            val (declared, version) = head(lines)
            val la = IntArray(declared); val ln = IntArray(declared)
            val rf = ShortArray(declared); val ts = IntArray(declared); val tails = Tails()
            val rc = ByteArray(declared); val names = arrayListOf("")
            val kc = ByteArray(declared); val cat = ByteArray(declared)
            val hc = ByteArray(declared); val homes = arrayListOf("")
            var n = 0
            while (n < declared && lines.next()) {
                val b = lines.buf; val p = lines.start; val end = lines.end
                fun scan(from: Int, to: Int, ch: Byte): Int { var i = from; while (i < to && b[i] != ch) i++; return i }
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
                            // kind = letter [~resolver] [~geo] [^category]: s still, h HLS, y YouTube live, p embed page
                            val kl = b[t2 + 1]
                            kc[n] = kl
                            var kEnd = t3
                            val caret = scan(t2 + 2, t3, CARET)
                            if (caret < t3) {
                                kEnd = caret
                                val cn = String(b, caret + 1, t3 - caret - 1, Charsets.UTF_8)
                                val ci = CATEGORIES.indexOf(cn)
                                cat[n] = (if (ci < 0) 0 else ci).toByte()
                            }
                            if (kEnd - t2 > 3 && b[t2 + 2] == '~'.code.toByte()) {
                                val marks = String(b, t2 + 3, kEnd - t2 - 3, Charsets.UTF_8).split('~')
                                val rn = marks.filter { it != "geo" }.joinToString("~")
                                var k = names.indexOf(rn)
                                if (k < 0 && names.size < 255) { names.add(rn); k = names.size - 1 }
                                rc[n] = (if (k < 0) 0 else k).toByte()
                                if ("geo" in marks) { // the country is the row's own cc field (source \t cc \t ...)
                                    val s = scan(t4 + 1, end, TAB)
                                    val e = if (s < end) scan(s + 1, end, TAB) else s
                                    if (e - s == 3) {
                                        val cc = String(b, s + 1, 2, Charsets.UTF_8)
                                        var h = homes.indexOf(cc)
                                        if (h < 0 && homes.size < 255) { homes.add(cc); h = homes.size - 1 }
                                        hc[n] = (if (h < 0) 0 else h).toByte()
                                    }
                                }
                            }
                            rf[n] = (e5(b, t3 + 1, t4)?.div(100_000) ?: 30).coerceIn(5, 3600).toShort()
                            ts[n] = tails.add(b, t4 + 1, end)
                            n++
                        }
                    }
                }
            }
            if (n == 0) throw IOException("no row can be read")
            tails.close()
            return TrafficCameraDataset(
                version, la.copyOf(n), ln.copyOf(n), rf.copyOf(n), ts.copyOf(n), tails.blocks.toTypedArray(), kc.copyOf(n),
                rc.copyOf(n), names.toTypedArray(), cat.copyOf(n), hc.copyOf(n), homes.toTypedArray(),
            )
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
