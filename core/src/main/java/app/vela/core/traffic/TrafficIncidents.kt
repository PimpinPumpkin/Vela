package app.vela.core.traffic

import app.vela.core.util.MvtWriter

/**
 * Closures, roadworks and crashes on a tile, from the list Google's own web map reads for its
 * traffic icons. The reply is a JavaScript literal (its keys have no quotes), so it is read by its
 * parts: each feature has its place in `a` and its kind and caption in the text of `c`.
 */
object TrafficIncidents {
    const val LAYER = "incidents"
    const val KIND = "kind"
    const val CLOSED = 1
    const val CRASH = 2
    const val WORKS = 3
    const val OTHER = 4

    /** [x], [y]: the place on a world 1 wide, west to east and north to south. */
    data class Incident(val kind: Int, val x: Double, val y: Double)

    private const val WORLD = 2147483648.0 // 2^31 units around the world
    private val PLACE = Regex("""\ba:\[-?\d+,-?\d+,(\d+),(\d+)""")
    private val KIND_OF = Regex("""incident_type:(\d+)""")
    private val CAPTION = Regex("""caption_text:\\"(.*?)\\"""")

    fun parse(reply: String): List<Incident> {
        val at = PLACE.findAll(reply).toList()
        return at.mapIndexedNotNull { i, m ->
            val about = reply.substring(m.range.last, at.getOrNull(i + 1)?.range?.first ?: reply.length)
            val type = KIND_OF.find(about)?.groupValues?.get(1)?.toIntOrNull() ?: return@mapIndexedNotNull null
            // The request asks for English, so the caption can tell the kinds the number does not.
            val caption = CAPTION.find(about)?.groupValues?.get(1)?.lowercase().orEmpty()
            val kind = when {
                type == 1 -> CLOSED
                type == 3 -> WORKS
                "crash" in caption || "accident" in caption || "collision" in caption -> CRASH
                else -> OTHER
            }
            Incident(kind, m.groupValues[1].toDouble() / WORLD, m.groupValues[2].toDouble() / WORLD)
        }.distinct()
    }

    /** Puts the ones inside tile [z]/[x]/[y] on it. */
    fun write(all: List<Incident>, z: Int, x: Int, y: Int, to: MvtWriter) {
        val n = (1 shl z).toDouble()
        for (i in all) {
            val px = ((i.x * n - x) * MvtWriter.EXTENT).toInt()
            val py = ((i.y * n - y) * MvtWriter.EXTENT).toInt()
            if (px in 0 until MvtWriter.EXTENT && py in 0 until MvtWriter.EXTENT) to.point(LAYER, px, py, mapOf(KIND to i.kind))
        }
    }
}
