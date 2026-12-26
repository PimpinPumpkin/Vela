package app.vela.core.data.camera

import java.io.InputStream
import java.util.zip.GZIPInputStream

/** One browse row: a country, a first-level region or a city that holds traffic cameras. */
data class CameraPlace(
    /** 'c' country, 'r' region, 't' city. */
    val level: Char,
    /** Country ISO-2 code, region code (`US-TX`), or city id (`g<geonamesId>`). */
    val id: String,
    /** The id of the place this one sits under ("" for a country; a city without a known region sits under its country). */
    val parent: String,
    val name: String,
    val lat: Double,
    val lng: Double,
    /** Map zoom that shows the place's pins. */
    val zoom: Float,
    val live: Int,
    val still: Int,
    /** [TrafficCamera.index] of one live camera in the place (for a thumbnail), -1 when it has none. */
    val repCamera: Int,
) {
    val total: Int get() = live + still
}

/**
 * The places of the browse list, `assets/cameras/camera_places.bin`: a gzip of tab-separated text built by `tools/cameras/build_index.py`.
 * `#vela-camindex<TAB>1<TAB>count<TAB>YYYYMMDD`, then `level id parent name lat lng zoom live still rep` per row. Rows sit in
 * browse order (countries by camera count, then each country's regions and cities by camera count).
 */
class CameraPlaceIndex private constructor(val version: Int, val places: List<CameraPlace>) {
    private val byParent: Map<String, List<CameraPlace>> by lazy { places.groupBy { it.parent } }
    private val byId: Map<String, CameraPlace> by lazy { places.associateBy { it.id } }

    fun countries(): List<CameraPlace> = places.filter { it.level == 'c' }
    fun children(id: String): List<CameraPlace> = byParent[id].orEmpty()
    fun place(id: String): CameraPlace? = byId[id]

    companion object {
        const val MAX_BYTES = 4 * 1024 * 1024

        fun parse(gz: InputStream, maxBytes: Int = MAX_BYTES): CameraPlaceIndex? {
            val bytes = GZIPInputStream(gz).use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(32 * 1024)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > maxBytes) return null
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
            return parseText(String(bytes, Charsets.UTF_8))
        }

        internal fun parseText(text: String): CameraPlaceIndex? {
            val lines = text.split('\n')
            val head = lines.firstOrNull()?.split('\t') ?: return null
            if (head.size < 4 || head[0] != "#vela-camindex" || head[1] != "1") return null
            val version = head[3].toIntOrNull() ?: return null
            val out = ArrayList<CameraPlace>()
            for (i in 1 until lines.size) {
                val f = lines[i].split('\t')
                if (f.size < 10 || f[0].length != 1 || f[0][0] !in "crt") continue
                val lat = f[4].toDoubleOrNull() ?: continue
                val lng = f[5].toDoubleOrNull() ?: continue
                if (lat !in -90.0..90.0 || lng !in -180.0..180.0) continue
                out.add(
                    CameraPlace(
                        level = f[0][0], id = f[1], parent = f[2], name = f[3], lat = lat, lng = lng,
                        zoom = (f[6].toFloatOrNull() ?: 8f).coerceIn(1f, 18f),
                        live = f[7].toIntOrNull() ?: 0, still = f[8].toIntOrNull() ?: 0, repCamera = f[9].toIntOrNull() ?: -1,
                    ),
                )
            }
            return if (out.isEmpty()) null else CameraPlaceIndex(version, out)
        }
    }
}
