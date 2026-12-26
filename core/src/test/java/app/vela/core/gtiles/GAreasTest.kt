package app.vela.core.gtiles

import app.vela.core.gtiles.TileWriter.Companion.box
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** [GAreaKind] and [GAreaJson] on tiles the test writes itself, over Davis. */
class GAreasTest {
    private val writer = TileWriter(17, 21208, 50309, extent = 4096)
        .full(0, 543)
        .area(0, 3060, rings = listOf(box(0, 0, 900, 900), box(300, 300, 500, 500, hole = true)))
        .area(3406, 3407, rings = listOf(box(1000, 1000, 1200, 1100)))
        .area(3406, 3407, 3408, rings = listOf(box(4000, 1000, 4150, 1100)))
        .area(3406, 3407, 3429, rings = listOf(box(10, 10, 4000, 4000))) // a station level under the streets
        .area(3508, 3520, rings = listOf(box(0, 2000, 4096, 2100))) // a road surface
        .area(0, 99999, rings = listOf(box(5, 5, 50, 50))) // a number nobody knows
        .line(0, 557, paths = listOf(intArrayOf(0, 3000, 4096, 3100)))
        .line(0, 1, paths = listOf(intArrayOf(0, 0, 9, 9)))

    private fun features(p: GAreaJson.Pack) = Json.parseToJsonElement(GAreaJson.collection(listOf(p))).jsonObject.getValue("features").jsonArray.map { it.jsonObject }
    private fun kind(f: Map<String, kotlinx.serialization.json.JsonElement>) = f.getValue("properties").jsonObject.getValue("c").jsonPrimitive.content
    private fun shape(f: Map<String, kotlinx.serialization.json.JsonElement>): JsonArray = f.getValue("geometry").jsonObject.getValue("coordinates").jsonArray

    @Test fun `each known kind is one feature in painting order, the rest is left out`() {
        val p = checkNotNull(GAreaJson.pack(writer.tile()))
        assertEquals(listOf("BASE", "PARK", "HOME", "SHOP", "EDGE_HOME", "EDGE_SHOP", "STREAM"), features(p).map(::kind))
        assertEquals(setOf("BASE", "PARK", "HOME", "SHOP", "EDGE_HOME", "EDGE_SHOP", "STREAM"), p.kinds)
        assertEquals("the park keeps its hole", 2, shape(features(p)[1]).size)
    }

    @Test fun `the base covers exactly the tile`() {
        val ring = shape(features(checkNotNull(GAreaJson.pack(writer.tile())))[0]).single().jsonArray.map { p -> p.jsonArray.map { it.jsonPrimitive.double } }
        assertEquals(5, ring.size); assertEquals(ring.first(), ring.last())
        val lng = 21208 / 131072.0 * 360 - 180
        assertEquals(lng, ring[0][0], 1e-6); assertEquals(lng + 360 / 131072.0, ring[1][0], 2e-6)
        assertEquals(38.54, ring[0][1], 0.02); assertTrue("north first", ring[0][1] > ring[2][1])
    }

    @Test fun `a house cut by the tile border has no outline there`() {
        assertEquals(listOf(8), GAreaJson.edges(intArrayOf(60, 10, 100, 10, 100, 40, 60, 40), 100).map { it.size }) // three sides stay
        assertEquals(10, GAreaJson.edges(intArrayOf(10, 10, 20, 10, 20, 20, 10, 20), 100).single().size)
        assertTrue(GAreaJson.edges(intArrayOf(0, 0, 100, 0, 100, 100, 0, 100), 100).isEmpty())
    }

    @Test fun `a tile without Google's own ground type is not understood`() {
        assertNotNull(GAreaJson.pack(TileWriter(15, 5302, 12577).full(0, 543).tile()))
        assertNull(GAreaJson.pack(TileWriter(15, 5302, 12577).area(0, 3060, rings = listOf(box(0, 0, 9, 9))).tile()))
    }

    @Test fun `a close tile without buildings leaves the map's own to be seen`() {
        val bare = checkNotNull(GAreaJson.pack(TileWriter(17, 21208, 50309, extent = 4096).full(0, 543).area(0, 3060, rings = listOf(box(0, 0, 900, 900))).tile()))
        assertFalse(bare.solid)
        assertEquals("only what lies on the ground", setOf("PARK"), bare.kinds)
        assertTrue(checkNotNull(GAreaJson.pack(writer.tile())).solid)
        assertTrue("a far tile never has any and always covers", checkNotNull(GAreaJson.pack(TileWriter(15, 5302, 12577).full(0, 543).tile())).solid)
        val none = GAreaJson.collection(listOf(GAreaJson.Pack("", emptySet())))
        assertEquals(0, Json.parseToJsonElement(none).jsonObject.getValue("features").jsonArray.size)
    }

    /** A hole that ends at the tile's border leaves the ring running out and back along it: nothing wide, and smoothed it was a line across the meadow. */
    @Test fun `a thread along the tile border is taken out`() {
        val rings = listOf(box(0, 0, 1024, 1024), box(0, 300, 500, 600, hole = true))
        val out = GAreaJson.unthread(rings, 1024)
        val ring = out.single().single()
        val n = ring.size / 2
        for (i in 0 until n) {
            val j = (i + 1) % n
            val alongLeft = ring[2 * i] == 0 && ring[2 * j] == 0
            assertFalse("no side left across the hole's mouth", alongLeft && minOf(ring[2 * i + 1], ring[2 * j + 1]) < 600 && maxOf(ring[2 * i + 1], ring[2 * j + 1]) > 300)
        }
        assertEquals("the same ground", 2L * (1024 * 1024 - 500 * 300), kotlin.math.abs(GTileDecoder.ringArea(ring)))
    }

    @Test fun `a shape on the tile border reaches a little past it`() {
        assertEquals(listOf(-16, -16, 4112, -16, 4112, 500, -16, 500), GAreaJson.spread(intArrayOf(0, 0, 4096, 0, 4096, 500, 0, 500), 4096).toList())
        assertEquals(listOf(5, 5, 9, 5, 9, 9), GAreaJson.spread(intArrayOf(5, 5, 9, 5, 9, 9), 4096).toList())
    }

    @Test fun `a border is what Google's type says`() {
        assertEquals(GAreaJson.BORDER, GAreaJson.border(intArrayOf(0, 1782, 1807))); assertEquals(GAreaJson.BORDER_OPEN, GAreaJson.border(intArrayOf(0, 1782, 1807, 1808)))
        assertEquals(GAreaJson.PROVINCE, GAreaJson.border(intArrayOf(0, 1782, 1792))); assertEquals(GAreaJson.PROVINCE_LONG, GAreaJson.border(intArrayOf(0, 1782, 1792, 1798)))
        assertEquals(GAreaJson.WARD, GAreaJson.border(intArrayOf(0, 1782, 1811))); assertNull(GAreaJson.border(intArrayOf(0, 1025)))
        val t = TileWriter(10, 100, 200).full(0, 543).line(0, 1782, 1807, paths = listOf(intArrayOf(0, 0, 1024, 1024)))
        assertTrue(GAreaJson.BORDER in checkNotNull(GAreaJson.pack(t.tile())).kinds)
    }

    @Test fun `dry ground in a nature park lies over the park and under a smaller one`() {
        val park = intArrayOf(0, 3060, 3081); val dry = intArrayOf(0, 19, 28, 39); val small = intArrayOf(0, 3060, 3073)
        assertEquals(GAreaKind.BARE, GAreaKind.of(dry)); assertEquals(GAreaKind.THICK, GAreaKind.of(intArrayOf(0, 16, 40)))
        fun at(t: IntArray) = GAreaJson.rank(checkNotNull(GAreaKind.of(t)), t)
        assertTrue(at(park) < at(dry)); assertTrue(at(dry) < at(small)); assertTrue(at(intArrayOf(0, 19, 28)) < at(park))
    }

    @Test fun `a small tile without a house brings its ground where it is not all town`() {
        val yard = TileWriter(18, 42416, 100618, extent = 4096).full(0, 543).area(0, 3060, rings = listOf(box(0, 0, 900, 900))).tile()
        assertTrue(checkNotNull(GAreaJson.pack(yard)).solid)
        val town = TileWriter(18, 42416, 100618, extent = 4096).full(0, 543).full(0, 581, 899).tile()
        assertFalse(checkNotNull(GAreaJson.pack(town)).solid)
    }

    @Test fun `a water's name runs along its course, and Japan's railways are told by their own numbers`() {
        val t = TileWriter(13, 1325, 3144, extent = 4096).full(0, 543)
            .line(0, 581, 1024, 1028, 1029, 1031, paths = listOf(intArrayOf(0, 100, 4096, 100)))
            .name(path = intArrayOf(0, 2000, 4096, 2100), first = listOf("Putah \"Creek\"" to 19550))
        val p = checkNotNull(GAreaJson.pack(t.tile()))
        assertTrue(GAreaJson.RAIL_JP in p.kinds && GAreaJson.WATER_NAME in p.kinds)
        assertEquals("Putah \"Creek\"", features(p).single { kind(it) == GAreaJson.WATER_NAME }.getValue("properties").jsonObject.getValue("n").jsonPrimitive.content)
        assertEquals(GAreaJson.RAIL, GAreaJson.way(intArrayOf(0, 1024, 1025))); assertNull(GAreaJson.way(intArrayOf(0, 1024, 1025, 1028)))
        assertEquals(GAreaJson.FERRY, GAreaJson.way(intArrayOf(0, 978))); assertEquals(GAreaJson.TRAIL, GAreaJson.way(intArrayOf(0, 957, 961)))
    }

    @Test fun `a close tile's streets come by level, a tunnel not at all, and lines alone keep the map's own`() {
        val t = TileWriter(17, 21208, 50309, extent = 4096).full(0, 543)
            .area(0, 3508, 3545, rings = listOf(box(0, 100, 4096, 300)))
            .area(0, 3508, 3545, rings = listOf(box(0, 900, 4096, 1100)), level = 1)
            .area(0, 3508, 3545, rings = listOf(box(0, 1900, 4096, 2100)), level = -1)
            .area(0, 3508, 3580, rings = listOf(box(10, 110, 40, 290)))
        val p = checkNotNull(GAreaJson.pack(t.tile()))
        assertTrue(p.kinds.containsAll(listOf("ROAD", "BAR", "v0", "v1")))
        assertEquals(2, features(p).count { kind(it) == "ROAD" })
        val lines = TileWriter(17, 21208, 50309, extent = 4096).full(0, 543).line(0, 908, paths = listOf(intArrayOf(0, 0, 4096, 4096)))
        assertTrue(GStreets.LINED in checkNotNull(GAreaJson.pack(lines.tile())).kinds)
    }

    @Test fun `a house of a Japanese city center stays, a station level goes`() {
        assertEquals(GAreaKind.HOME, GAreaKind.of(intArrayOf(3406, 3407, 3427)))
        assertNull(GAreaKind.of(intArrayOf(3406, 3407, 3429)))
    }

    @Test fun `far out each land cover is a kind of its own`() {
        fun of(z: Int, vararg t: Int) = GAreaKind.of(t, z)
        assertEquals(GAreaKind.FOREST, of(6, 0, 19, 22)); assertEquals(GAreaKind.SAND, of(6, 0, 19, 28)); assertEquals(GAreaKind.THICK, of(6, 0, 19, 22, 38))
        assertEquals("from tile zoom 12 it is wood again", GAreaKind.WOOD, of(13, 0, 19, 22))
    }

    @Test fun `hill shading comes far out only, cut at the tile's border`() {
        assertEquals(GAreaKind.SHADE, GAreaKind.of(intArrayOf(0, 49, 52), 6)); assertNull(GAreaKind.of(intArrayOf(0, 49, 52), 14))
        assertEquals("still shaded at 12 and 13", GAreaKind.SHADE, GAreaKind.of(intArrayOf(0, 49, 52), 13))
        assertNull("a reservation from tile zoom 6 up", GAreaKind.of(intArrayOf(1783), 5)); assertEquals(GAreaKind.ZONE, GAreaKind.of(intArrayOf(1783), 6))
        assertTrue(GAreaKind.SHADE.veil && GAreaKind.ZONE.veil && !GAreaKind.WATER.veil)
        val e = 4096
        assertEquals(listOf(0, 0, 500, 0, 500, 400, 0, 400).sorted(), GAreaJson.clip(intArrayOf(-10, -10, 500, -10, 500, 400, -10, 400), e).toList().sorted())
        assertEquals(0, GAreaJson.clip(intArrayOf(-30, 5, -3, 5, -3, 50), e).size)
    }

    @Test fun `the finest known number of a chain decides`() {
        fun of(vararg t: Int) = GAreaKind.of(t)
        assertEquals(GAreaKind.BUSINESS, of(0, 581, 899, 903)); assertEquals(GAreaKind.TOWN, of(0, 581, 899))
        assertEquals(GAreaKind.PITCH, of(0, 3060, 3074)); assertEquals(GAreaKind.PARK, of(0, 3060)); assertEquals(GAreaKind.AIRPORT, of(3056, 3223, 3224))
        assertEquals(GAreaKind.PARK, of(3508, 3527)); assertNull(of(3508)); assertNull(of())
    }
}
