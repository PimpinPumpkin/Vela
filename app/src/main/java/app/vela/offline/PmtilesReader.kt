package app.vela.offline

import java.io.File
import java.io.RandomAccessFile
import java.util.zip.GZIPInputStream

/**
 * Just enough of the PMTiles v3 format to answer one question: does this archive actually hold a
 * tile at this place?
 *
 * The app needs it because an archive's bounding box is a rectangle and a region is not. A state's
 * box always overlaps its neighbors, so "the smallest box covering the view" can pick an archive
 * that has no tiles there, and the map then draws nothing at all - no error, no fallback, just the
 * land color with the traffic raster and the place pins still on top (issue #552). Asking the file
 * settles it.
 *
 * Reads the 127-byte header plus one or two directory pages, nothing else. Every failure answers
 * null, which callers treat as "cannot tell" and fall back to the old rule, so a format the reader
 * does not understand can never be worse than not having asked.
 */
object PmtilesReader {
    private const val HEADER_LEN = 127
    private const val COMPRESSION_NONE = 1
    private const val COMPRESSION_GZIP = 2

    /** The OpenMapTiles layer the roads live in; present only where the extract had data. */
    const val ROAD_LAYER = "transportation"

    /** A z12 vector tile is tens of kilobytes; anything past this is not one. */
    private const val MAX_TILE_BYTES = 4L * 1024 * 1024

    data class Header(
        val rootOffset: Long,
        val rootLength: Long,
        val metaOffset: Long,
        val metaLength: Long,
        val leafOffset: Long,
        val tileDataOffset: Long,
        val internalCompression: Int,
        val tileCompression: Int,
        val minZoom: Int,
        val maxZoom: Int,
        /** The archive's bounds as south, west, north, east (header bytes 102 to 117). */
        val bounds: DoubleArray? = null,
    )

    fun header(file: File): Header? = runCatching {
        RandomAccessFile(file, "r").use { f ->
            val head = ByteArray(HEADER_LEN)
            if (f.read(head) < HEADER_LEN) return null
            parseHeader(head)
        }
    }.getOrNull()

    /** The v3 header from an archive's first [HEADER_LEN] bytes, or null when they are not one. */
    fun parseHeader(head: ByteArray): Header? {
        if (head.size < HEADER_LEN || String(head, 0, 7) != "PMTiles" || head[7].toInt() != 3) return null
        return Header(
            rootOffset = le64(head, 8),
            rootLength = le64(head, 16),
            metaOffset = le64(head, 24),
            metaLength = le64(head, 32),
            leafOffset = le64(head, 40),
            tileDataOffset = le64(head, 56),
            internalCompression = head[97].toInt() and 0xFF,
            tileCompression = head[98].toInt() and 0xFF,
            minZoom = head[100].toInt() and 0xFF,
            maxZoom = head[101].toInt() and 0xFF,
            bounds = run {
                val b = java.nio.ByteBuffer.wrap(head, 102, 16).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                val w = b.int / 1e7; val s = b.int / 1e7; val e = b.int / 1e7; val n = b.int / 1e7
                if (s < n && w < e) doubleArrayOf(s, w, n, e) else null
            },
        )
    }

    /** True when the archive holds the tile, false when it demonstrably does not, null when the
     *  file could not be read the way this reader expects. */
    fun hasTile(file: File, z: Int, x: Int, y: Int): Boolean? = runCatching {
        Archive.file(file).use { it.hasTile(z, x, y, roads = false) }
    }.getOrNull()

    /** True when the archive's tile here carries the road network, false when it holds only the
     *  base layers, null when it cannot be told.
     *
     *  This, not mere tile presence, is the question the mount rule has to ask. A bake emits tiles
     *  across its WHOLE bounding box because planetiler's base data (water, landcover, Natural
     *  Earth) is global: a state archive therefore has tiles over its neighbors and out to sea, and
     *  they render as empty land. Only the OSM-derived layers stop at the extract, so the presence
     *  of [ROAD_LAYER] is what separates "this archive draws the map here" from "this archive draws
     *  nothing here". */
    fun hasRoads(file: File, z: Int, x: Int, y: Int): Boolean? = runCatching {
        Archive.file(file).use { it.hasTile(z, x, y, roads = true) }
    }.getOrNull()

    /** Each request has its own file position. Only the immutable directory is shared. */
    fun tileBytes(file: File, z: Int, x: Int, y: Int): ByteArray? = runCatching {
        Archive.file(file).use { it.tile(z, x, y) }
    }.getOrNull()

    /** Byte ranges of an archive: a local file or an HTTP URL. Null when the range cannot be read. */
    fun interface RangeReader {
        fun read(offset: Long, length: Int): ByteArray?
    }

    /**
     * Range reads of one archive over HTTP, each one `Range` request answered 206, that notice when
     * the file behind the address is replaced (a rebake uploads under the same release URL). The
     * first reply sets the file's identity: its total length from `Content-Range`, or its `ETag`
     * when a reply carries no length. Two bakes of a region never come out the same length.
     * A reply from another file answers null and sets [replaced], and so does every read after it,
     * so a reader never takes the new file's bytes at the old file's offsets.
     */
    class HttpRangeReader(private val client: okhttp3.OkHttpClient, private val url: String) : RangeReader {
        @Volatile private var identity: Pair<Long?, String?>? = null

        @Volatile var replaced = false
            private set

        override fun read(offset: Long, length: Int): ByteArray? {
            if (replaced) return null
            return runCatching {
                client.newCall(
                    okhttp3.Request.Builder().url(url).header("Range", "bytes=$offset-${offset + length - 1}").build(),
                ).execute().use { r ->
                    if (r.code != 206) return@use null
                    val total = r.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
                    val etag = r.header("ETag")?.removePrefix("W/")?.trim('"')?.takeIf { it.isNotEmpty() }
                    val seen = identity
                    if (seen == null) identity = total to etag
                    else if (differs(seen, total, etag)) { replaced = true; return@use null }
                    r.body?.bytes()?.takeIf { it.size == length }
                }
            }.getOrNull()
        }

        companion object {
            /** Another file: a different total length, or with no length on either reply a
             *  different ETag. */
            internal fun differs(seen: Pair<Long?, String?>, total: Long?, etag: String?): Boolean = when {
                seen.first != null && total != null -> seen.first != total
                seen.second != null && etag != null -> seen.second != etag
                else -> false
            }
        }
    }

    /** One archive, file or HTTP, held for many tile reads: the header once and each directory page
     *  once (directories are cached across searches too, keyed by the archive's own header so a
     *  rebaked file never reuses a stale one), and [tiles] reads a batch of tiles in as few ranges
     *  as their order in the file allows. For a search that walks a few hundred tiles; over HTTP a
     *  ring of neighbors is usually one or two requests, because PMTiles stores nearby tiles
     *  together. Not thread-safe; close it when done. */
    class Archive(private val keyBase: String, private val reader: RangeReader, private val onClose: () -> Unit = {}) : java.io.Closeable {
        private val headBytes: ByteArray? by lazy { reader.read(0, HEADER_LEN) }
        val header: Header? by lazy { headBytes?.let(::parseHeader) }
        private val key: String by lazy { keyBase + "|" + (headBytes?.contentHashCode() ?: 0) }

        /** The file behind an HTTP address was replaced since this archive read its header: every
         *  read now answers null, and the owner opens the address again ([HttpRangeReader]). */
        val replaced: Boolean get() = (reader as? HttpRangeReader)?.replaced == true

        private fun dir(h: Header, offset: Long, length: Long): Directory? {
            if (length !in 1..MAX_DIRECTORY_BYTES) return null
            val k = "$key|$offset|$length"
            // Share one read per page. Other files and HTTP requests can proceed in parallel.
            val load = synchronized(pages) {
                pages[k]?.let { return it }
                pending.getOrPut(k) {
                    lazy {
                        runCatching {
                            reader.read(offset, length.toInt())?.let { decodeDirectory(it, h.internalCompression) }
                        }.getOrNull()
                    }
                }
            }
            val page = load.value
            synchronized(pages) {
                if (pending.remove(k, load) && page != null && page.cost <= CACHE_BYTES) {
                    pages[k] = page
                    pageBytes += page.cost
                    val oldest = pages.values.iterator()
                    while (pages.size > 48 || pageBytes > CACHE_BYTES) {
                        pageBytes -= oldest.next().cost
                        oldest.remove()
                    }
                }
            }
            return page
        }

        internal fun hasTile(z: Int, x: Int, y: Int, roads: Boolean): Boolean? {
            val h = header ?: return null
            if (z !in h.minZoom..h.maxZoom) return null
            val e = entry(h, z, x, y) ?: return false
            if (!roads) return true
            return readTile(h, e)?.let { ROAD_LAYER in layerNames(it) }
        }

        private fun entry(h: Header, z: Int, x: Int, y: Int): Entry? {
            val want = tileId(z, x, y)
            var offset = h.rootOffset
            var length = h.rootLength
            repeat(4) {
                val e = dir(h, offset, length)?.find(want) ?: return null
                if (e.runLength > 0) return e
                offset = h.leafOffset + e.offset
                length = e.length
            }
            return null
        }

        fun tile(z: Int, x: Int, y: Int): ByteArray? = runCatching {
            val h = header ?: return null
            if (z !in h.minZoom..h.maxZoom) return null
            val e = entry(h, z, x, y) ?: return null
            readTile(h, e)
        }.getOrNull()

        private fun readTile(h: Header, e: Entry): ByteArray? {
            if (e.length !in 1..MAX_TILE_BYTES) return null
            return reader.read(h.tileDataOffset + e.offset, e.length.toInt())?.let { tileBody(it, h.tileCompression) }
        }

        private fun tileBody(raw: ByteArray, compression: Int): ByteArray? = when (compression) {
            COMPRESSION_NONE -> raw
            COMPRESSION_GZIP -> runCatching { GZIPInputStream(raw.inputStream()).use { it.readBytes() } }.getOrNull()
            else -> null
        }

        /** The tiles among [coords] the archive holds, decompressed. Reads that sit within
         *  [GAP_BYTES] of each other in the file are merged into one range of at most [SPAN_BYTES]. */
        fun tiles(z: Int, coords: List<Pair<Int, Int>>): Map<Pair<Int, Int>, ByteArray> = runCatching {
            val h = header ?: return emptyMap()
            if (z < h.minZoom || z > h.maxZoom) return emptyMap()
            val wanted = coords.mapNotNull { c -> entry(h, z, c.first, c.second)?.takeIf { it.length in 1..MAX_TILE_BYTES }?.let { c to it } }
                .sortedBy { it.second.offset }
            val out = HashMap<Pair<Int, Int>, ByteArray>()
            var i = 0
            while (i < wanted.size) {
                val start = wanted[i].second.offset
                var end = start + wanted[i].second.length
                var j = i + 1
                while (j < wanted.size) {
                    val e = wanted[j].second
                    if (e.offset - end > GAP_BYTES || e.offset + e.length - start > SPAN_BYTES) break
                    end = maxOf(end, e.offset + e.length)
                    j++
                }
                val span = reader.read(h.tileDataOffset + start, (end - start).toInt())
                if (span != null) for (k in i until j) {
                    val (c, e) = wanted[k]
                    val at = (e.offset - start).toInt()
                    if (at < 0 || at + e.length > span.size) continue
                    val raw = span.copyOfRange(at, at + e.length.toInt())
                    tileBody(raw, h.tileCompression)?.let { out[c] = it }
                }
                i = j
            }
            out
        }.getOrDefault(emptyMap())

        override fun close() = onClose()

        companion object {
            private const val GAP_BYTES = 16L * 1024
            private const val SPAN_BYTES = 1024L * 1024
            private const val CACHE_BYTES = 16 * 1024 * 1024
            private val pages = LinkedHashMap<String, Directory>(64, 0.75f, true)
            private val pending = HashMap<String, Lazy<Directory?>>()
            private var pageBytes = 0

            internal fun clearDirectories() = synchronized(pages) {
                pages.clear()
                pageBytes = 0
            }

            fun file(file: File): Archive {
                val f = RandomAccessFile(file, "r")
                val reader = RangeReader { offset, length ->
                    runCatching { ByteArray(length).also { f.seek(offset); f.readFully(it) } }.getOrNull()
                }
                return Archive("${file.absolutePath}|${file.length()}|${file.lastModified()}", reader) { runCatching { f.close() } }
            }

            /** An archive served over HTTP (the places archives on the release host), read through
             *  [HttpRangeReader]. */
            fun http(client: okhttp3.OkHttpClient, url: String): Archive = Archive(url, HttpRangeReader(client, url))
        }
    }

    /** The layer names in a Mapbox Vector Tile: repeated Layer (field 3), each with a name
     *  (field 1). Nothing else in the tile is read. */
    fun layerNames(tile: ByteArray): Set<String> {
        val names = HashSet<String>()
        val r = Varints(tile)
        while (r.hasMore()) {
            val key = r.next()
            val field = (key shr 3).toInt()
            when ((key and 7L).toInt()) {
                0 -> r.next()
                1 -> r.skip(8)
                2 -> {
                    val len = r.next().toInt()
                    if (len < 0 || len > tile.size) return names
                    if (field == 3) {
                        val end = r.position() + len
                        // The layer's own fields; only its name (field 1, length-delimited) matters.
                        while (r.position() < end && r.hasMore()) {
                            val k2 = r.next()
                            val f2 = (k2 shr 3).toInt()
                            when ((k2 and 7L).toInt()) {
                                0 -> r.next()
                                1 -> r.skip(8)
                                2 -> {
                                    val l2 = r.next().toInt()
                                    if (f2 == 1 && l2 in 0..256) names.add(r.string(l2)) else r.skip(l2)
                                }
                                5 -> r.skip(4)
                                else -> return names
                            }
                        }
                        r.seek(end)
                    } else r.skip(len)
                }
                5 -> r.skip(4)
                else -> return names
            }
        }
        return names
    }

    data class Entry(val id: Long, val offset: Long, val length: Long, val runLength: Long)

    /** Every tile entry in the archive, leaf directories walked, in id order. The delta applier
     *  needs the whole set to fingerprint an archive; tile lookups use the sparse index instead. */
    fun entries(file: File): List<Entry>? {
        val h = header(file) ?: return null
        return entriesAt(file, h.rootOffset, h.rootLength, h.leafOffset, h.internalCompression)
    }

    /** The same walk against a directory the header does not point at yet. The delta applier uses
     *  it to fingerprint what a patch WOULD produce before it commits the header to it. */
    fun entriesAt(file: File, rootOffset: Long, rootLength: Long, leafOffset: Long, compression: Int): List<Entry>? = runCatching {
        RandomAccessFile(file, "r").use { f ->
            val out = ArrayList<Entry>()
            val stack = ArrayDeque<Pair<Long, Long>>()
            stack.addLast(rootOffset to rootLength)
            var pages = 0
            while (stack.isNotEmpty()) {
                if (pages++ > 8192) return@runCatching null // a malformed archive must not spin forever
                val (off, len) = stack.removeLast()
                if (len !in 1..MAX_DIRECTORY_BYTES) return@runCatching null
                val raw = ByteArray(len.toInt())
                f.seek(off)
                f.readFully(raw)
                val dir = decodeDirectory(raw, compression) ?: return@runCatching null
                dir.walk(0) { id, _, offset, length, run ->
                    if (run == 0L) stack.addLast(leafOffset + offset to length) else out.add(Entry(id, offset, length, run))
                }
            }
            out.sortBy { it.id }
            out
        }
    }.getOrNull()

    private const val MAX_DIRECTORY_BYTES = 64L * 1024 * 1024
    private const val BLOCK = 128

    // A patched region can put several hundred thousand tiles in one directory. Keep the
    // four varint columns and a starting point per block instead of an object for each tile.
    private class Directory(private val bytes: ByteArray, private val n: Int, start: Int) {
        private class Block(val id: Long, val end: Long, val ids: Int, val runs: Int, val lengths: Int, val offsets: Int)
        private val blocks: List<Block>
        val cost get() = bytes.size + blocks.size * 48

        init {
            val ids = Varints(bytes, start)
            fun after(column: Varints) = Varints(bytes, column.position()).apply { repeat(n) { next() } }
            val runs = after(ids)
            val lengths = after(runs)
            val offsets = after(lengths)
            var id = ids.next()
            var end = 0L
            blocks = List((n + BLOCK - 1) / BLOCK) { block ->
                val b = Block(id, end, ids.position(), runs.position(), lengths.position(), offsets.position())
                if ((block + 1) * BLOCK < n) repeat(BLOCK) {
                    id += ids.next()
                    runs.next()
                    val length = lengths.next()
                    end = offset(offsets.next(), end) + length
                }
                b
            }
        }

        // Zero stores a tile immediately after its predecessor. Other offsets are one-based.
        private fun offset(value: Long, end: Long) = if (value == 0L) end else value - 1

        inline fun walk(block: Int, visit: (Long, Long, Long, Long, Long) -> Unit) {
            val b = blocks[block]
            val ids = Varints(bytes, b.ids)
            val runs = Varints(bytes, b.runs)
            val lengths = Varints(bytes, b.lengths)
            val offsets = Varints(bytes, b.offsets)
            var id = b.id
            var end = b.end
            for (i in block * BLOCK until n) {
                val length = lengths.next()
                val at = offset(offsets.next(), end)
                val next = if (i + 1 < n) id + ids.next() else Long.MAX_VALUE
                visit(id, next, at, length, runs.next())
                end = at + length
                id = next
            }
        }

        fun find(want: Long): Entry? {
            val found = blocks.binarySearch { it.id.compareTo(want) }
            val block = if (found >= 0) found else -found - 2
            if (block < 0) return null
            walk(block) { id, next, at, length, run ->
                // A leaf pointer covers every id up to the next entry.
                if (want < next) return if (run == 0L || want - id < run) Entry(id, at, length, run) else null
            }
            return null
        }
    }

    private fun decodeDirectory(raw: ByteArray, compression: Int): Directory? {
        val bytes = when (compression) {
            COMPRESSION_NONE -> raw
            COMPRESSION_GZIP -> {
                // The gzip trailer gives the size. Inflate straight into the final buffer.
                if (raw.size < 18) return null
                val size = java.nio.ByteBuffer.wrap(raw, raw.size - 4, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).int
                if (size !in 1..MAX_DIRECTORY_BYTES) return null
                java.io.DataInputStream(GZIPInputStream(raw.inputStream())).use { input ->
                    ByteArray(size).also {
                        input.readFully(it)
                        if (input.read() != -1) return null
                    }
                }
            }
            else -> return null
        }
        val r = Varints(bytes)
        val n = r.next()
        if (n !in 1..4_000_000L || n * 4 > bytes.size - r.position()) return null
        return Directory(bytes, n.toInt(), r.position())
    }

    internal class Varints(private val b: ByteArray, private var i: Int = 0) {
        fun hasMore() = i < b.size
        fun position() = i
        fun seek(at: Int) { i = at.coerceIn(0, b.size) }
        fun skip(n: Int) { i = (i + n).coerceIn(0, b.size) }
        fun string(n: Int): String {
            val s = String(b, i, n.coerceAtMost(b.size - i))
            skip(n)
            return s
        }
        fun next(): Long {
            var shift = 0
            var value = 0L
            while (i < b.size) {
                val c = b[i++].toInt() and 0xFF
                value = value or ((c and 0x7F).toLong() shl shift)
                if (c and 0x80 == 0) return value
                shift += 7
            }
            return value
        }
    }

    /** The Hilbert-curve id PMTiles orders tiles by. */
    fun tileId(z: Int, x: Int, y: Int): Long {
        var acc = 0L
        for (t in 0 until z) acc += (1L shl t) * (1L shl t)
        var n = 1L shl z
        var xx = x.toLong()
        var yy = y.toLong()
        var d = 0L
        var s = n / 2
        while (s > 0) {
            val rx = if (xx and s > 0L) 1L else 0L
            val ry = if (yy and s > 0L) 1L else 0L
            d += s * s * ((3L * rx) xor ry)
            if (ry == 0L) {
                if (rx == 1L) { xx = s - 1 - xx; yy = s - 1 - yy }
                val t = xx; xx = yy; yy = t
            }
            s /= 2
        }
        return acc + d
    }

    /** Web-mercator tile column and row for a coordinate. */
    fun tileOf(lat: Double, lng: Double, z: Int): Pair<Int, Int> {
        val n = 1 shl z
        val x = ((lng + 180.0) / 360.0 * n).toInt().coerceIn(0, n - 1)
        val latRad = Math.toRadians(lat.coerceIn(-85.05112878, 85.05112878))
        val y = ((1.0 - Math.log(Math.tan(latRad) + 1.0 / Math.cos(latRad)) / Math.PI) / 2.0 * n)
            .toInt().coerceIn(0, n - 1)
        return x to y
    }

    internal fun le64(b: ByteArray, at: Int): Long {
        var v = 0L
        for (i in 7 downTo 0) v = (v shl 8) or (b[at + i].toLong() and 0xFF)
        return v
    }
}
