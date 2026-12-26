package app.vela.core.tiles

import app.vela.core.data.google.PolylineCodec
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.tan

/**
 * Hong Kong's official road speeds (Transport Department, new every two minutes) as a traffic picture. The feed names its 4,539 road pieces by number only; their
 * shapes come from the department's road network file (124 MB), baked into `hk_speed_roads.txt` by `scripts/build-hk-speed-roads.py`: "number M|U line",
 * M = a numbered route.
 */
object HongKongSpeeds {
    const val URL = "https://resource.data.one.gov.hk/td/traffic-detectors/irnAvgSpeed-all.xml"
    private const val MAX_AGE_MS = 15 * 60_000L
    private val PIECE = Regex("<segment_id>(\\d+)</segment_id>\\s*<speed>([\\d.]+)</speed>\\s*<valid>Y")
    private val TIME = Regex("<date>([\\d-]+)</date>\\s*<time>([\\d:]+)</time>")

    private class Road(val id: String, val major: Boolean, val x: DoubleArray, val y: DoubleArray)

    private val roads: List<Road> by lazy {
        HongKongSpeeds::class.java.getResourceAsStream("/app/vela/core/tiles/hk_speed_roads.txt")?.bufferedReader()?.useLines { lines ->
            lines.mapNotNull { l ->
                val (id, kind, line) = l.split(' ', limit = 3).takeIf { it.size == 3 } ?: return@mapNotNull null
                val p = PolylineCodec.decode(line)
                Road(id, kind == "M", DoubleArray(p.size) { (p[it].lng + 180) / 360 }, DoubleArray(p.size) { val r = Math.toRadians(p[it].lat); (1 - ln(tan(r) + 1 / cos(r)) / PI) / 2 })
            }.toList()
        }.orEmpty()
    }

    /** Web tile [x], [y] at [z] touches Hong Kong (113.82 to 114.35 east, 22.15 to 22.56 north). */
    fun covers(z: Int, x: Int, y: Int): Boolean = (1 shl z).let { n -> z >= 9 && (x + 1.0) / n > 0.816166 && x.toDouble() / n < 0.817639 && (y + 1.0) / n > 0.435648 && y.toDouble() / n < 0.436880 }

    /** Speed in km/h by road piece; null for a cut, foreign or old reply. */
    fun speeds(xml: String, nowMs: Long): Map<String, Double>? {
        val (day, time) = TIME.find(xml)?.destructured ?: return null
        val at = runCatching { LocalDateTime.parse("${day}T$time").atZone(ZoneId.of("Asia/Hong_Kong")).toInstant().toEpochMilli() }.getOrNull() ?: return null
        if (nowMs - at !in -300_000L..MAX_AGE_MS || "</segment_speed_list>" !in xml) return null
        return PIECE.findAll(xml).mapNotNull { m -> m.groupValues[2].toDoubleOrNull()?.takeIf { it <= 150 }?.let { m.groupValues[1] to it } }.toMap().ifEmpty { null }
    }

    /** Below 25 km/h a numbered route is jammed and below 50 slow; a town road below 15 and 25. */
    private fun level(kmh: Double, major: Boolean): Int = if (kmh < (if (major) 25 else 15)) TrafficSampler.RED else if (kmh < (if (major) 50 else 25)) TrafficSampler.YELLOW else TrafficSampler.GREEN

    /** The 256 px traffic picture of a web tile, one class a pixel; the worse color wins where two roads meet. */
    fun paint(z: Int, x: Int, y: Int, speeds: Map<String, Double>): ByteArray {
        val out = ByteArray(256 * 256); val world = 256.0 * (1 shl z)
        for (r in roads) {
            val c = level(speeds[r.id] ?: continue, r.major).toByte()
            for (i in 1 until r.x.size) {
                val ax = r.x[i - 1] * world - x * 256; val ay = r.y[i - 1] * world - y * 256; val bx = r.x[i] * world - x * 256; val by = r.y[i] * world - y * 256
                if (max(ax, bx) < -2 || minOf(ax, bx) > 258 || max(ay, by) < -2 || minOf(ay, by) > 258) continue
                val n = max(1, max(abs(bx - ax), abs(by - ay)).toInt() + 1)
                for (k in 0..n) {
                    val px = (ax + (bx - ax) * k / n).toInt(); val py = (ay + (by - ay) * k / n).toInt()
                    for (qy in py - 1..py + 1) for (qx in px - 1..px + 1) if (qx in 0..255 && qy in 0..255 && out[qy * 256 + qx] < c) out[qy * 256 + qx] = c
                }
            }
        }
        return out
    }
}
