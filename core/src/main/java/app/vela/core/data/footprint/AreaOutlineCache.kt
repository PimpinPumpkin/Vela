package app.vela.core.data.footprint

import app.vela.core.model.LatLng
import java.io.File
import java.util.Locale

/**
 * The drawn outline of an opened country, region or city, kept on the device so a second open of the same area draws at once and a slow
 * or failed boundary server costs nothing (SPEC 6.4, The open place). One small text file per area: a header line and one ring per line. Reads and writes
 * never throw: any doubt is no cache. [dir] is set once at startup (null in tests that do not use it).
 */
object AreaOutlineCache {
    @Volatile var dir: File? = null
    internal const val TTL_MS = 30L * 24 * 3600 * 1000
    internal const val MAX_FILES = 60
    private const val HEADER = "vela-outline-1"

    /** The cache key of the area [name] near [at]: its name without accents and punctuation, the point on a 0.1 degree grid, the area family. */
    fun keyOf(name: String, at: LatLng, hint: AreaHint): String {
        val n = PlaceFootprint.normName(name).filter { it.isLetterOrDigit() }.take(48)
        fun g(v: Double) = Math.round(v * 10.0).toString()
        return "$n-${g(at.lat)}_${g(at.lng)}-${hint.name.lowercase()}"
    }

    /** [fp] as the file text (rings with five decimals, about one meter). */
    fun encode(fp: Footprint): String = buildString {
        append(HEADER).append('|').append(fp.m2.toLong()).append('|').append(fp.tiles).append('|').append(fp.source.replace('|', '/')).append('\n')
        for (ring in fp.lines) {
            ring.forEachIndexed { i, p ->
                if (i > 0) append(' ')
                append(String.format(Locale.US, "%.5f,%.5f", p.lat, p.lng))
            }
            append('\n')
        }
    }

    /** The outline in [text], or null when it is not a file [encode] wrote or holds no ring of three points. */
    fun decode(text: String): Footprint? {
        val lines = text.lines()
        val head = lines.firstOrNull()?.split('|') ?: return null
        if (head.size < 4 || head[0] != HEADER) return null
        val m2 = head[1].toDoubleOrNull() ?: return null
        val tiles = head[2].toIntOrNull() ?: 0
        val rings = ArrayList<List<LatLng>>()
        for (l in lines.drop(1)) {
            if (l.isBlank()) continue
            val ring = l.split(' ').mapNotNull { pt ->
                val c = pt.split(',')
                val la = c.getOrNull(0)?.toDoubleOrNull(); val ln = c.getOrNull(1)?.toDoubleOrNull()
                if (c.size == 2 && la != null && ln != null && la in -90.0..90.0 && ln in -540.0..540.0) LatLng(la, ln) else null
            }
            if (ring.size >= 3) rings += ring
        }
        if (rings.isEmpty()) return null
        return Footprint(HighlightKind.AREA_DASHED, emptyList(), rings, m2, 0.0, tiles, head[3])
    }

    /** Clear history: the files are named by the places opened. */
    fun clear() { runCatching { dir?.listFiles()?.forEach { it.delete() } } }

    fun load(key: String, now: Long = System.currentTimeMillis()): Footprint? = runCatching {
        val f = File(dir ?: return null, "$key.txt")
        if (!f.isFile || now - f.lastModified() > TTL_MS) return null
        decode(f.readText())
    }.getOrNull()

    fun save(key: String, fp: Footprint) {
        runCatching {
            val d = dir ?: return
            d.mkdirs()
            File(d, "$key.txt").writeText(encode(fp))
            val all = d.listFiles()?.filter { it.isFile }?.sortedBy { it.lastModified() } ?: return
            all.take((all.size - MAX_FILES).coerceAtLeast(0)).forEach { it.delete() }
        }
    }
}
