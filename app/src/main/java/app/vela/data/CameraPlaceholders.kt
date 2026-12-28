package app.vela.data

import android.content.Context
import java.io.File

/**
 * Finds an operator's "no picture" placeholder: a still that comes back byte for byte identical from several
 * DIFFERENT cameras of one operator is the operator's own placeholder, not a scene. [observe] is fed each kept frame's
 * content hash; once [MIN_CAMERAS] distinct cameras of a source have produced the same hash, [isPlaceholder] is true
 * and the viewer says "No image right now" instead of showing it. The ledger is kept on disk, so it is learned over
 * sessions, and is bounded (400 entries). Pure counting in [PlaceholderLedger]; [CameraPlaceholders] only adds the file.
 */
internal class PlaceholderLedger(private val minCameras: Int = CameraPlaceholders.MIN_CAMERAS, private val maxEntries: Int = 400) {
    private val seen = LinkedHashMap<String, MutableSet<String>>() // "source\thash" -> camera urls

    /** True when this call changed the ledger. */
    fun observe(source: String, hash: Long, camUrl: String): Boolean {
        val key = source + "\t" + java.lang.Long.toHexString(hash)
        val set = seen.getOrPut(key) { LinkedHashSet() }
        val added = set.size < minCameras + 2 && set.add(camUrl)
        while (seen.size > maxEntries) seen.remove(seen.keys.first())
        return added
    }

    fun isPlaceholder(source: String, hash: Long): Boolean = (seen[source + "\t" + java.lang.Long.toHexString(hash)]?.size ?: 0) >= minCameras

    fun lines(): List<String> = seen.flatMap { (k, v) -> v.map { "$k\t$it" } }

    fun load(lines: List<String>) {
        for (l in lines) {
            val p = l.split('\t')
            if (p.size == 3) runCatching { java.lang.Long.parseUnsignedLong(p[1], 16) }.getOrNull()?.let { observe(p[0], it, p[2]) }
        }
    }
}

internal object CameraPlaceholders {
    const val MIN_CAMERAS = 3
    private val ledger = PlaceholderLedger()
    private var file: File? = null

    @Synchronized
    fun attach(context: Context) {
        if (file != null) return
        val f = File(context.applicationContext.filesDir, "camera_placeholders.tsv")
        file = f
        runCatching { if (f.exists() && f.length() < 256 * 1024) ledger.load(f.readLines()) }
    }

    @Synchronized
    fun observe(source: String, hash: Long, camUrl: String) {
        if (!ledger.observe(source, hash, camUrl)) return
        runCatching { file?.writeText(ledger.lines().joinToString("\n")) }
    }

    @Synchronized
    fun isPlaceholder(source: String, hash: Long): Boolean = ledger.isPlaceholder(source, hash)
}
