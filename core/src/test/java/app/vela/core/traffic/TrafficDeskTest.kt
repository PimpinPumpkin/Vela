package app.vela.core.traffic

import java.awt.BasicStroke
import java.awt.Color
import java.awt.RenderingHints
import java.awt.geom.Path2D
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * A desk tool: draws what [TrafficLines] makes of real tiles beside the pictures they came from.
 * `-DvelaTraffic=<folder>` holds a folder per tile named `<name>-<z>-<x>-<y>` with `roads.pbf` (the
 * map's tile at zoom 14 or below) and the four traffic pictures a level down, `00 10 01 11.png`.
 */
class TrafficDeskTest {
    @Test fun draw() {
        val dir = System.getProperty("velaTraffic")?.takeIf { it.isNotBlank() }
        assumeTrue(dir != null)
        File(dir!!).listFiles { f -> File(f, "11.png").exists() }!!.sorted().forEach { d ->
            val (z, x, y) = d.name.split('-').drop(1).map { it.toInt() }
            val pics = List(4) { ImageIO.read(File(d, "${it and 1}${it shr 1}.png")) }
            val s = pics[0].width
            val argb = IntArray(4 * s * s)
            pics.forEachIndexed { i, p -> p.getRGB(0, 0, s, s, argb, (i shr 1) * s * 2 * s + (i and 1) * s, 2 * s) }
            val raw = File(d, "roads.pbf").readBytes()
            var ms = 0L; var pieces = emptyList<TrafficLines.Piece>(); var roads = emptyList<TrafficLines.Road>()
            repeat(8) {
                val t = System.nanoTime()
                roads = TrafficLines.roads(raw, z, x, y, minOf(z, 14), 2 * s)
                val pic = TrafficPicture(2 * s); val row = IntArray(2 * s)
                for (r in 0 until 2 * s) { argb.copyInto(row, 0, r * 2 * s, (r + 1) * 2 * s); pic.put(row, 0, r, 2 * s) }
                pieces = TrafficLines.match(roads, pic, z, y)
                ms = (System.nanoTime() - t) / 1_000_000
            }
            val bytes = TrafficLines.write(pieces, 2 * s).bytes()
            println("DESK ${d.name}: roads ${roads.size}, pieces ${pieces.size}, ${bytes.size} bytes, $ms ms")
            val out = BufferedImage(4 * s + 8, 2 * s, BufferedImage.TYPE_INT_RGB)
            val g = out.createGraphics()
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.color = Color(240, 240, 243); g.fillRect(0, 0, out.width, out.height)
            fun path(px: FloatArray, py: FloatArray, dx: Float) = Path2D.Float().apply {
                moveTo(px[0] + dx, py[0]); for (i in 1 until px.size) lineTo(px[i] + dx, py[i])
            }
            for (at in listOf(0f, 2f * s + 8)) {
                g.setClip(at.toInt(), 0, 2 * s, 2 * s)
                g.color = Color(196, 202, 214); g.stroke = BasicStroke(1.4f)
                roads.forEach { g.draw(path(it.x, it.y, at)) }
            }
            g.setClip(0, 0, 2 * s, 2 * s)
            pics.forEachIndexed { i, p -> g.drawImage(p, (i and 1) * s, (i shr 1) * s, null) }
            g.setClip(2 * s + 8, 0, 2 * s, 2 * s)
            val colors = listOf(Color.BLACK, Color(22, 200, 140), Color(255, 190, 40), Color(243, 77, 65), Color(150, 30, 30))
            pieces.sortedByDescending { it.rank }.forEach { q ->
                g.color = colors[q.level]
                val w = if (q.rank <= 1) 6f else 3.5f
                g.stroke = BasicStroke(w, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND)
                val off = q.side * (if (q.oneWay) w * 0.4f else w * 0.65f)
                val px = FloatArray(q.x.size); val py = FloatArray(q.x.size)
                for (i in px.indices) {
                    val a = maxOf(0, i - 1); val b = minOf(px.size - 1, i + 1)
                    val l = Math.hypot((q.x[b] - q.x[a]).toDouble(), (q.y[b] - q.y[a]).toDouble()).toFloat().coerceAtLeast(1e-3f)
                    px[i] = q.x[i] - (q.y[b] - q.y[a]) / l * off; py[i] = q.y[i] + (q.x[b] - q.x[a]) / l * off
                }
                g.draw(path(px, py, 2f * s + 8))
            }
            g.dispose()
            ImageIO.write(out, "png", File(dir, "${d.name}.png"))
        }
    }
}
