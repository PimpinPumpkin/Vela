package app.vela.ui.map

import app.vela.core.gtiles.GAreaJson
import app.vela.core.gtiles.GAreaKind
import app.vela.core.gtiles.GTileKey
import app.vela.core.gtiles.GTileRequest
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which of Google's tiles a view asks for and draws ([GoogleAreasPlan]), their colors ([AreaInk]) and their place in the stack. */
class GoogleAreasPlanTest {
    /** A 411 x 917 dp phone looking at one place. */
    private fun view(zoom: Double, x: Double = 0.1618, y: Double = 0.3838): GoogleAreasPlan.Box {
        val s = 512 * 2.0.pow(zoom)
        return GoogleAreasPlan.Box(x - 205 / s, y - 458 / s, x + 205 / s, y + 458 / s)
    }
    private fun plan(zoom: Double, moving: Boolean = false) = GoogleAreasPlan.plan(zoom, view(zoom), moving)!!

    @Test fun `tiles are Google's own zoom, and carry buildings from where the map shows them`() {
        assertEquals(listOf(null, 3, 5, 9, 10, 14, 16, 17, 17, 18, 19, 19), listOf(1.9, 2.0, 4.6, 8.9, 9.0, 13.5, 15.9, 16.0, 16.9, 17.0, 18.0, 20.0).map { GoogleAreasPlan.tileZoom(it) })
    }

    @Test fun `one request holds the view first and stays within the limit`() {
        for (z in 0..100) {
            val p = plan(9 + z / 10.0)
            val ask = p.ask { false }
            assertTrue(ask.size <= GTileRequest.MAX_TILES)
            assertEquals(ask.size, ask.toSet().size)
            assertTrue(p.must.view.size <= 40)
            assertEquals(p.must.view.toSet(), ask.take(p.must.view.size).toSet())
            assertTrue(p.must.wide.containsAll(p.must.view))
            assertTrue(p.ask { it in ask }.none { it in ask })
        }
    }

    @Test fun `the close level comes along before it is needed, the coarse one behind it`() {
        assertEquals(16, plan(15.1).must.z); assertEquals(17, plan(15.1).close!!.z)
        val street = plan(17.2)
        assertEquals(18, street.must.z); assertEquals(15, street.far!!.z)
        // A pinch out to 14 still ends on the coarse ground.
        assertTrue(street.far!!.wide.containsAll(GoogleAreasPlan.cover(view(14.01), 15)))
    }

    @Test fun `the dots come from the next finer tiles, where Google shows dots`() {
        assertEquals(listOf(null, 17, 18, 19, null), listOf(13.5, 15.1, 16.0, 17.2, 18.0).map { plan(it).dots.firstOrNull()?.z })
        assertTrue(plan(17.0, moving = true).dots.isEmpty())
        for (z in listOf(15.1, 16.0, 17.2)) assertEquals(GoogleAreasPlan.cover(view(z), plan(z).must.z + 1), plan(z).dots)
    }

    @Test fun `a drive asks for coarse ground only`() {
        val p = plan(17.0, moving = true)
        assertEquals(15, p.must.z); assertNull(p.close); assertTrue(p.next.isEmpty()); assertTrue(p.ask { false }.size <= 12)
    }

    @Test fun `a level is gone before its border is on the screen`() {
        for (z in listOf(3.2, 4.6, 7.5, 9.5, 12.0, 15.0, 16.1, 16.5, 18.0)) {
            val l = plan(z).must
            val (from, full) = GoogleAreasPlan.fade(l)
            assertTrue(full > from)
            assertTrue(l.wide.containsAll(GoogleAreasPlan.cover(view(maxOf(from.toDouble(), z - 1) + 0.01), l.z)))
        }
        assertEquals(MapGround.BUILDINGS_FROM, GoogleAreasPlan.fade(plan(16.1).must).first, 0f)
    }

    @Test fun `what is hidden stays hidden only while the level fills the screen`() {
        val lat = 38.54; val lng = -121.74
        fun screen(zoom: Double, bearing: Double = 0.0, east: Double = 0.0) = GoogleAreasPlan.screen(lat, lng + east, zoom, bearing, 411.0, 917.0)
        val s = screen(17.0)
        assertEquals("a twentieth to spare", 411 * 1.1 / 512 / 2.0.pow(17), s.x1 - s.x0, 1e-12)
        assertEquals("on its side", s.y1 - s.y0, screen(17.0, bearing = 90.0).let { it.x1 - it.x0 }, 1e-12)
        val l = GoogleAreasPlan.plan(17.0, s, false)!!.must
        val box = GoogleAreasPlan.solid(l.wide.toSet())!!
        assertTrue(box.contains(s)); assertTrue(box.contains(screen(17.0, bearing = 30.0)))
        assertFalse("a screen further", box.contains(screen(17.0, east = 3 * 360 / 2.0.pow(17))))
        assertNull("a tile is missing", GoogleAreasPlan.solid(l.wide.drop(1).toSet()))
    }

    @Test fun `every kind has a color in every look, and shared ones are the map's own`() {
        val kinds = GAreaKind.entries.map { it.name } + listOf(GAreaJson.BASE, GAreaJson.STREAM, GAreaJson.EDGE + "HOME", GAreaJson.EDGE + "SHOP")
        for (k in kinds) for (dark in listOf(true, false)) {
            val looks = listOf(AreaInk.browse(k, dark), AreaInk.drive(k, dark), AreaInk.flat(k, "#000001", "#000002", "#000003", "#000004"))
            looks.forEach { s -> assertTrue(k, s.isNotEmpty() && s.all { it.second.matches(Regex("#[0-9A-Fa-f]{6}")) } && s.map { it.first } == s.map { it.first }.sorted()) }
        }
        assertEquals(listOf(0f to DarkGround.LAND), AreaInk.browse(GAreaJson.BASE, true)); assertEquals(listOf(0f to LightGround.LAND), AreaInk.browse(GAreaJson.BASE, false))
        assertEquals(AreaInk.drive(GAreaJson.BASE, true), AreaInk.drive("BUSINESS", true)) // a drive has one ground
    }

    @Test fun `the ground lies under the roads, the houses over the tunnels, the far level lowest`() {
        val ids = arrayListOf("background", "park", "water", "tunnel_minor", "road_minor", "bridge_street", "building", "building-3d", "poi_r1")
        fun stack() = MapLayerOrder.ListStack(ids.map { MapLayerOrder.info(it, it.startsWith("poi")) })
        fun add(level: String) {
            val at = MapLayerOrder.googleGround(stack(), close = level == "close")!!
            ids.add(ids.indexOf(at.streets), "vela-garea-$level-house")
            for (g in listOf("base", "green")) ids.add(ids.indexOf(at.ground), "vela-garea-$level-$g")
        }
        add("close"); add("far")
        assertEquals(listOf("background", "park", "water", "vela-garea-far-base", "vela-garea-far-green", "vela-garea-close-base", "vela-garea-close-green", "tunnel_minor"), ids.take(8))
        assertTrue(MapLayerOrder.check(ids).let { it.unknown.isEmpty() && it.misorders.isEmpty() })
        // Moved down, the map's own footprints stand between the two levels, and a far level that comes later goes under them.
        ids.removeAll { it.startsWith("vela-garea-far") }; ids.remove("building"); ids.add(ids.indexOf("vela-garea-close-base"), "building")
        add("far")
        assertEquals(listOf("vela-garea-far-green", "building", "vela-garea-close-base"), ids.subList(4, 7))
        assertTrue(MapLayerOrder.check(ids).let { it.unknown.isEmpty() && it.misorders.isEmpty() })
        assertNull(MapLayerOrder.googleGround(MapLayerOrder.ListStack(listOf(MapLayerOrder.info("highway_minor", false))), close = true))
    }
}
