package app.vela.core.tiles

import app.vela.core.data.naming.RoadNameTiles
import java.awt.BasicStroke
import java.awt.Color
import java.awt.image.BufferedImage
import kotlin.math.cos
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Traffic colors read off a picture along the basemap's roads. The pictures are drawn here, over the
 * roads of the Davis tile the street name tests use, the way a traffic picture is drawn: a 3 px line
 * a few pixels beside each road's centerline.
 */
class TrafficSamplerTest {
    private val GREEN = 0xFF11E198.toInt()
    private val YELLOW = 0xFFFACB43.toInt()
    private val RED = 0xFFF04E42.toInt()

    /** A field from a lambda over world pixels. */
    private fun field(f: (Int, Int) -> Int) = ColorField { x, y -> f(x, y) }

    @Test fun classifyPicksNearestAndRejectsFar() {
        assertEquals(TrafficSampler.GREEN, TrafficSampler.classify(GREEN))
        assertEquals(TrafficSampler.YELLOW, TrafficSampler.classify(YELLOW))
        assertEquals(TrafficSampler.RED, TrafficSampler.classify(RED))
        assertEquals(TrafficSampler.NONE, TrafficSampler.classify(0x00FFFFFF)) // transparent
        assertEquals(TrafficSampler.NONE, TrafficSampler.classify(0xFFF5F5F5.toInt())) // map gray
    }

    @Test fun runsMergeConsecutiveColorsAndDropNone() {
        // a straight road x 0..120 at y 50: green to 40, none 40..70, red after
        val road = doubleArrayOf(0.0, 50.0, 120.0, 50.0)
        val f = field { x, y -> if (y !in 48..52) 0 else if (x < 40) 1 else if (x < 70) 0 else 3 }
        val r = TrafficSampler.runs(road, f)
        assertEquals(listOf(1, 3), r.map { it.first })
        assertTrue(r[0].second[0] < 5.0 && r[1].second.let { it[it.size - 2] } > 115.0)
    }

    @Test fun singleSampleSpikeFromACrossStreetIsRemoved() {
        val road = doubleArrayOf(0.0, 50.0, 150.0, 50.0)
        // green road with a one-sample red bleed at x 75..77
        val f = field { x, y -> if (y !in 48..52) 0 else if (x in 75..77) 3 else 1 }
        val r = TrafficSampler.runs(road, f)
        assertEquals(1, r.size)
        assertEquals(1, r[0].first)
    }

    @Test fun junctionEndsTakeTheirNeighborColor() {
        val road = doubleArrayOf(0.0, 50.0, 150.0, 50.0)
        // red cross-street bleed over the first 8 px only
        val f = field { x, y -> if (y !in 48..52) 0 else if (x < 8) 3 else 1 }
        val r = TrafficSampler.runs(road, f)
        assertEquals(listOf(1), r.map { it.first })
    }

    @Test fun twoBandsOfADividedRoadGiveTheWorstColor() {
        val road = doubleArrayOf(0.0, 50.0, 100.0, 50.0)
        val f = field { _, y -> if (y == 48) 1 else if (y == 52) 3 else 0 }
        val r = TrafficSampler.runs(road, f)
        assertEquals(listOf(3), r.map { it.first })
    }

    @Test fun roadsWithoutAnyColorGiveNothing() {
        assertTrue(TrafficSampler.runs(doubleArrayOf(0.0, 0.0, 50.0, 50.0), field { _, _ -> 0 }).isEmpty())
    }

    // ---------- a whole tile: the roads of Davis under a drawn traffic picture ----------

    private val z = 14
    private val tx = 2651
    private val ty = 6288
    private val zw = 15 // the picture's zoom: 512 px to a side of the z14 tile
    private val tile by lazy { javaClass.getResourceAsStream("/tiles/davis-14-2651-6288.pbf")!!.use { it.readBytes() } }

    /** The picture over the tile: each road drawn [beside] px off its centerline in the color
     *  [color] gives for its rank and the pixels gone along it. */
    private fun picture(beside: Double, color: (rank: Int, along: Double) -> Int): ColorField {
        val pad = 32
        val img = BufferedImage(512 + 2 * pad, 512 + 2 * pad, BufferedImage.TYPE_INT_ARGB)
        val g = img.createGraphics()
        g.stroke = BasicStroke(3f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND)
        for (l in TrafficChains.join(TrafficRoads.lines(tile, z, tx, ty)!!).sortedByDescending { it.rank }) {
            var along = 0.0
            for (i in 0 until l.xy.size / 2 - 1) {
                val x0 = l.xy[2 * i] * 512; val y0 = l.xy[2 * i + 1] * 512
                val dx = l.xy[2 * i + 2] * 512 - x0; val dy = l.xy[2 * i + 3] * 512 - y0
                val len = hypot(dx, dy)
                if (len < 1e-6) continue
                val ox = -dy / len * beside + pad; val oy = dx / len * beside + pad
                var d = 0.0
                while (d < len) { // in short pieces, so a color can change inside a long segment
                    val e = minOf(d + 4.0, len)
                    g.color = Color(color(l.rank, along + d), true)
                    g.draw(java.awt.geom.Line2D.Double(x0 + dx * d / len + ox, y0 + dy * d / len + oy, x0 + dx * e / len + ox, y0 + dy * e / len + oy))
                    d = e
                }
                along += len
            }
        }
        g.dispose()
        return ColorField { wx, wy ->
            val x = wx - tx * 512 + pad; val y = wy - ty * 512 + pad
            if (x !in 0 until img.width || y !in 0 until img.height) 0 else TrafficSampler.classify(img.getRGB(x, y))
        }
    }

    private fun meters(ll: DoubleArray): Double {
        var m = 0.0
        for (i in 1 until ll.size / 2) {
            val dx = (ll[2 * i] - ll[2 * i - 2]) * 111_320.0 * cos(Math.toRadians(ll[2 * i + 1]))
            val dy = (ll[2 * i + 1] - ll[2 * i - 1]) * 110_540.0
            m += hypot(dx, dy)
        }
        return m
    }

    private fun km(runs: List<TrafficRun>) = runs.sumOf { meters(it.lngLat) } / 1000.0

    private fun read(f: ColorField, whole: Boolean = true) = TrafficSampler.segments(
        tile, z, tx, ty, zw, TrafficRoads.TERTIARY, f, minRunM = TrafficSmooth.minRunMeters(14.0),
        chain = whole, reachM = if (whole) TrafficSampler.REACH_M else 0.0,
    )!!

    @Test fun theTilesRoadsComeWithoutRampsAndSmallStreets() {
        val all = TrafficRoads.lines(tile, z, tx, ty)!!
        assertTrue(all.any { it.rank == TrafficRoads.MOTORWAY } && all.any { it.rank == TrafficRoads.TERTIARY })
        assertTrue(TrafficRoads.lines(tile, z, tx, ty, TrafficRoads.PRIMARY)!!.all { it.rank <= TrafficRoads.PRIMARY })
        assertTrue("the tile and its buffer", all.all { l -> l.xy.all { it in -0.1..1.1 } })
        val roads = RoadNameTiles.decodeRoads(tile, z, tx, ty)
        assertTrue(roads.any { it.ramp && it.cls == "motorway" })
        assertEquals(roads.count { TrafficRoads.rank(it.cls) >= 0 && !it.ramp }, all.size)
        assertNull(TrafficRoads.lines(byteArrayOf(0x1a, 0x7f, 1), z, tx, ty))
    }

    @Test fun aJammedFreewayColorsTheFreewayAndNotItsNeighbors() {
        val runs = read(picture(beside = 5.0) { rank, _ -> if (rank == TrafficRoads.MOTORWAY) RED else GREEN })
        val (freeway, streets) = runs.partition { it.rank == TrafficRoads.MOTORWAY }
        val red = km(freeway.filter { it.color == TrafficSampler.RED }) / km(freeway)
        val green = km(streets.filter { it.color == TrafficSampler.GREEN }) / km(streets)
        println("TrafficSampler freeway red ${"%.2f".format(red)}, streets green ${"%.2f".format(green)}")
        assertTrue("the freeway is red: $red", red > 0.9)
        assertTrue("the streets stay green: $green", green > 0.85)
    }

    /** The basemap cuts a road into one way per block, most of them shorter than any smoothing
     *  length, and a fixed probe misses a line drawn beside the centerline. */
    @Test fun wholeRoadsReadAsLongRunsAndLoseNoRoad() {
        val f = picture(beside = 5.0) { _, along -> listOf(GREEN, YELLOW, GREEN, RED)[(along / 130).toInt() % 4] } // 130 px is about 480 m
        val before = read(f, whole = false)
        val after = read(f)
        val road = km(TrafficRoads.lines(tile, z, tx, ty)!!.map { l ->
            TrafficRun(1, l.rank, DoubleArray(l.xy.size) {
                val n = (1 shl z).toDouble()
                if (it % 2 == 0) (tx + l.xy[it]) / n * 360.0 - 180.0
                else Math.toDegrees(kotlin.math.atan(kotlin.math.sinh(Math.PI * (1.0 - 2.0 * (ty + l.xy[it]) / n))))
            })
        })
        println("TrafficSampler road ${"%.1f".format(road)} km; way by way ${before.size} runs on ${"%.1f".format(km(before))} km; whole roads ${after.size} runs on ${"%.1f".format(km(after))} km")
        assertTrue("color on ${km(after)} of $road km", km(after) > road * 0.9)
        assertTrue("runs per km ${before.size / km(before)} -> ${after.size / km(after)}", after.size / km(after) < before.size / km(before) * 0.6)
    }

    private fun line(rank: Int, vararg p: Double) = TrafficRoads.Line(rank, p)

    @Test fun waysOfOneStraightRoadJoinAndACrossStreetStaysApart() {
        val a = line(3, 0.1, 0.5, 0.3, 0.5)
        val b = line(3, 0.3, 0.5, 0.6, 0.5)
        val cross = line(3, 0.3, 0.2, 0.3, 0.5)
        val cross2 = line(3, 0.3, 0.5, 0.3, 0.8)
        val out = TrafficChains.join(listOf(a, cross, b, cross2))
        assertEquals(2, out.size)
        val xs = out.map { l -> (0 until l.xy.size / 2).map { l.xy[2 * it] } }
        assertTrue(xs.any { it.minOrNull() == 0.1 && it.maxOrNull() == 0.6 })
    }

    @Test fun differentRanksAndSharpTurnsDoNotJoin() {
        assertEquals(2, TrafficChains.join(listOf(line(2, 0.1, 0.5, 0.3, 0.5), line(3, 0.3, 0.5, 0.6, 0.5))).size)
        assertEquals(2, TrafficChains.join(listOf(line(2, 0.1, 0.5, 0.3, 0.5), line(2, 0.3, 0.5, 0.4, 0.8))).size)
    }

    @Test fun aRingOfWaysDoesNotLoopForever() {
        val ring = listOf(line(2, 0.2, 0.2, 0.8, 0.2), line(2, 0.8, 0.2, 0.8, 0.8), line(2, 0.8, 0.8, 0.2, 0.8), line(2, 0.2, 0.8, 0.2, 0.2))
        assertTrue(TrafficChains.join(ring).isNotEmpty())
    }

    @Test fun theProbeFindsALineSixPixelsOffTheCenterline() {
        val road = doubleArrayOf(0.0, 50.0, 200.0, 50.0)
        val f = ColorField { _, y -> if (y in 55..57) 3 else 0 }
        assertTrue(TrafficSampler.runs(road, f).isEmpty())
        val r = TrafficSampler.runs(road, f, offset = 8.0, nearest = true)
        assertEquals(listOf(3), r.map { it.first })
    }

    @Test fun aJamOfSeveralHundredMetersSurvives() {
        // 1.2 km straight road at about 4 m a pixel (zoom 15), red from 400 to 800 m, a one-sample yellow blip inside the green
        val road = doubleArrayOf(0.0, 50.0, 300.0, 50.0)
        val f = ColorField { x, y -> if (y !in 49..51) 0 else if (x in 100..200) 3 else if (x in 40..42) 2 else 1 }
        val r = TrafficSampler.runs(road, f, step = 3.0, offset = 8.0, stepM = 12.0, minRunM = 60.0, nearest = true, fullHold = true)
        assertEquals(listOf(1, 3, 1), r.map { it.first })
    }
}
