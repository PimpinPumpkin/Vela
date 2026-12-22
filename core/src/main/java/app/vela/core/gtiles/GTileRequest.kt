package app.vela.core.gtiles

import app.vela.core.config.Calibration
import java.io.ByteArrayOutputStream
import java.util.Base64

/**
 * The request for Google's vector tiles: one address names any number of tiles, of any zooms (100 came back in one reply, 196 were refused as too long an
 * address). No account, key or cookie. It carries the [format] number Google's own page uses today; a retired number gets 410, and a number lives two or
 * three weeks (805 answered on Dec 2 2026 and was dead by Dec 22, when 806 and 807 answered).
 */
object GTileRequest {
    /** Tiles in one request at most. */
    const val MAX_TILES = 96

    /** The last number known when this was built. The dial `googleTileFormat` can move it for everyone. */
    const val BUILT_IN = 807

    /** The number to ask with; [learn] replaces it from the Maps page the app loads at start. */
    @Volatile var format: Int = BUILT_IN
        private set
    /** The app keeps the number across starts with this. */
    @Volatile var onLearned: ((Int) -> Unit)? = null

    private val IN_PAGE = Regex("""\["/maps/vt"\],(\d{3,5}),""")

    /** The format number in the source of google.com/maps, or null. */
    fun formatIn(page: String): Int? = IN_PAGE.find(page)?.groupValues?.get(1)?.toIntOrNull()

    /** Takes the number out of a loaded Maps page; true when it is a new one. A page without it changes nothing. */
    fun learn(page: String): Boolean {
        val n = formatIn(page) ?: return false
        if (n == format) return false
        format = n
        onLearned?.invoke(n)
        return true
    }

    /** Puts back the number a former start learned, or the one the remote settings name. Numbers only grow, so an older one is ignored. */
    fun restore(n: Int) { if (n > format) format = n }

    private class Writer {
        val out = ByteArrayOutputStream()
        fun varint(n0: Long) {
            var n = n0
            while (true) {
                val b = (n and 0x7f).toInt(); n = n ushr 7
                if (n != 0L) out.write(b or 0x80) else { out.write(b); return }
            }
        }
        fun int(num: Int, v: Long) { varint(num.toLong() shl 3); varint(v) }
        fun bytes(num: Int, v: ByteArray) { varint((num.toLong() shl 3) or 2); varint(v.size.toLong()); out.write(v) }
        fun fixed32(num: Int, v: ByteArray) { varint((num.toLong() shl 3) or 5); out.write(v) }
        fun msg(num: Int, build: Writer.() -> Unit) = bytes(num, Writer().apply(build).out.toByteArray())
        fun text(num: Int, s: String) = bytes(num, s.toByteArray(Charsets.UTF_8))
    }

    private val CAPS = intArrayOf(1, 2, 6, 7, 8, 17, 26, 28, 32, 39, 41, 43, 45, 50, 54, 60, 67, 89)
    private val CAP_VALUES = mapOf(1 to 12L, 2 to 2L, 6 to 0L, 7 to 1L, 8 to 2L, 17 to 1L, 28 to 6L)

    /** The address that asks for [tiles] with names in [language] and borders as [country] sees them (two letters each, lower case). [template]: the
     *  remote settings' `mapTilesUrl`, its {BPB} the request in Base64. */
    fun url(
        tiles: List<GTileKey>, language: String, country: String, format: Int = this.format, template: String = Calibration.DEFAULT_MAP_TILES,
    ): String {
        val w = Writer()
        for (t in tiles) w.msg(1) {
            msg(1) { int(1, t.z.toLong()); int(2, t.x.toLong()); int(3, t.y.toLong()) }
            bytes(25, ByteArray(0))
        }
        w.msg(2) { int(1, 0); int(3, 999999); msg(4) { text(1, "ndlcc") } }
        w.msg(3) {
            msg(2) { fixed32(12, byteArrayOf(0, 0, 0, 0x6e)) }
            text(2, language); text(3, country); int(5, 1105)
            msg(12) { int(1, 68); msg(2) { text(1, "set"); text(2, "Roadmap") }; int(5, 1); int(6, 1) }
            int(20, 1)
        }
        w.int(4, 1)
        w.msg(5) { fixed32(5, byteArrayOf(0, 0, 0x80.toByte(), 0x3f)) }
        w.msg(6) {
            for (c in CAPS) when (c) {
                26 -> msg(26) { int(1, 1); int(4, 1) }
                67 -> msg(67) { int(1, 1); int(2, 1) }
                else -> int(c, CAP_VALUES[c] ?: 1L)
            }
        }
        w.msg(20) { int(3, 1); int(6, 1); int(15, 1) }
        w.int(28, format.toLong()); w.int(32, 1)
        return template.replace("{BPB}", Base64.getUrlEncoder().withoutPadding().encodeToString(w.out.toByteArray()))
    }
}
