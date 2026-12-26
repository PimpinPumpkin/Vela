package app.vela.core.data.naming

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RoadNameTilesTest {
    private fun fixture(): ByteArray =
        javaClass.getResourceAsStream("/tiles/davis-14-2651-6288.pbf")!!.use { it.readBytes() }

    @Test fun decodesTheStreetNamesOfARealTile() {
        val lines = RoadNameTiles.decode(fixture(), 14, 2651, 6288)
        val names = lines.map { it.name }.toSet()
        for (n in listOf("2nd Street", "3rd Street", "B Street", "Richards Boulevard")) assertTrue("missing $n", n in names)
        // Every point lands inside the tile (Davis downtown), a few meters of buffer allowed.
        for (l in lines) for (p in l.points) {
            assertTrue(p.lat in 38.52..38.57)
            assertTrue(p.lng in -121.77..-121.72)
        }
    }

    @Test fun theLinkRoadsOfAnInterchangeComeMarked() {
        // The I 80 ramps at Richards Boulevard are in this tile, with no name.
        val links = RoadNameTiles.decode(fixture(), 14, 2651, 6288).filter { it.link }
        assertTrue(links.any { it.cls == "motorway" })
        assertTrue(links.all { it.name.isEmpty() && !it.bridge })
    }

    @Test fun aRouteNumberTakesItsSystemFromTheTile() {
        // I 80 in this tile: ref "80", network "us-interstate", route_1_network "US:I".
        val i80 = RoadNameTiles.decode(fixture(), 14, 2651, 6288).filter { it.cls == "motorway" && it.ref?.endsWith("80") == true }
        assertTrue(i80.isNotEmpty())
        assertTrue(i80.all { it.ref == "I 80" })
        assertEquals("US 50", RoadNameTiles.tileRef("50", "us-highway", "US:US"))
        assertEquals("CA 99", RoadNameTiles.tileRef("99", "us-state", "US:CA"))
        assertEquals("SR 16", RoadNameTiles.tileRef("16", "us-state", null))
        assertEquals("ON 401", RoadNameTiles.tileRef("401", "ca-provincial-arterial", "CA:ON"))
        // Letters already there, a county road, an exit number with no network: as they are.
        assertEquals("I 80 Business", RoadNameTiles.tileRef("I 80 Business", "road", "US:I:Business:Loop"))
        assertEquals("CR J8", RoadNameTiles.tileRef("CR J8", "road", "US:CA:CR"))
        assertEquals("72A", RoadNameTiles.tileRef("72A", null, null))
    }

    @Test fun thirdStreetRunsEastWest() {
        val third = RoadNameTiles.decode(fixture(), 14, 2651, 6288).filter { it.name == "3rd Street" }.flatMap { it.points }
        val latSpan = third.maxOf { it.lat } - third.minOf { it.lat }
        val lngSpan = third.maxOf { it.lng } - third.minOf { it.lng }
        assertTrue(lngSpan > latSpan * 2)
    }

    @Test fun aFlyoverIsMarkedAsABridge() {
        val bytes = javaClass.getResourceAsStream("/tiles/dhaka-14-12307-7079.pbf")!!.use { it.readBytes() }
        val lines = RoadNameTiles.decode(bytes, 14, 12307, 7079)
        // Khilgaon Flyover, the deck over the street the #478 walk takes. (The Moghbazar flyover's
        // touchdown stub at ground level is rightly not a bridge.)
        val flyover = lines.filter { it.name == "খিলগাও ফ্লাইওভার" }
        assertTrue(flyover.isNotEmpty())
        assertTrue(flyover.all { it.bridge })
        assertTrue(lines.any { !it.bridge })
    }

    @Test fun aRoutePastItsDeadlineReadsOnlyTheTilesInHand() = kotlinx.coroutines.runBlocking {
        val before = RoadNameTiles.fetch
        var fetched = 0
        try {
            RoadNameTiles.clearCache()
            RoadNameTiles.fetch = { _, _, _ -> fetched++; fixture() }
            // 3rd Street well inside tile 2651/6288, so the line touches that tile alone.
            val line = listOf(LatLng(38.5449, -121.7400), LatLng(38.5449, -121.7390))
            assertEquals(null, RoadNameTiles.linesAlong(line, fetchMissing = false))
            assertEquals("nothing is requested", 0, fetched)
            assertTrue(RoadNameTiles.linesAlong(line)!!.isNotEmpty())
            assertEquals(1, fetched)
            assertTrue(RoadNameTiles.linesAlong(line, fetchMissing = false)!!.isNotEmpty())
            assertEquals("and the tile read before is used", 1, fetched)
        } finally {
            RoadNameTiles.fetch = before
            RoadNameTiles.clearCache()
        }
    }

    @Test fun theRoadsInHandComeBackWhenATileIsMissing() = kotlinx.coroutines.runBlocking {
        val before = RoadNameTiles.fetch
        try {
            RoadNameTiles.clearCache()
            RoadNameTiles.fetch = { _, x, _ -> if (x == 2651) fixture() else null }
            val inside = listOf(LatLng(38.5449, -121.7400), LatLng(38.5449, -121.7390))
            assertTrue(RoadNameTiles.roadsAlong(inside)!!.isNotEmpty())
            val across = listOf(LatLng(38.5449, -121.7320), LatLng(38.5449, -121.7250)) // tiles 2651 and 2652
            assertEquals("a tile that cannot be fetched is a failed read", null, RoadNameTiles.roadsAlong(across))
            assertTrue("from what is in hand, the roads of the tile read before", RoadNameTiles.roadsAlong(across, fetchMissing = false)!!.isNotEmpty())
        } finally {
            RoadNameTiles.fetch = before
            RoadNameTiles.clearCache()
        }
    }

    @Test fun theTracksComeOnTheirOwnAndNeverAmongTheRoads() {
        val tracks = RoadNameTiles.decodeRoads(fixture(), 14, 2651, 6288, setOf("rail"))
        assertTrue(tracks.isNotEmpty() && tracks.all { it.cls == "rail" })
        assertTrue(RoadNameTiles.decodeRoads(fixture(), 14, 2651, 6288).none { it.cls == "rail" })
    }

    @Test fun aLineCrossingATileEdgeAsksForBothTiles() {
        // West to east across the x = 2651/2652 boundary at z14 (lng -121.7285).
        val tiles = RoadNameTiles.tilesAlong(listOf(LatLng(38.5449, -121.7320), LatLng(38.5449, -121.7250)))
        assertTrue(2651 to 6288 in tiles)
        assertTrue(2652 to 6288 in tiles)
        assertEquals(tiles.size, tiles.toSet().size)
    }

    @Test fun theStreetNamesNearAPointComeFromTheTilesAroundIt() = kotlinx.coroutines.runBlocking {
        val before = RoadNameTiles.fetch
        val asked = mutableListOf<Pair<Int, Int>>()
        try {
            RoadNameTiles.clearCache()
            RoadNameTiles.fetch = { _, x, y -> synchronized(asked) { asked += x to y }; if (x == 2651 && y == 6288) fixture() else null }
            // Downtown Davis, in the fixture tile. Tiles that cannot be read are left out.
            val names = RoadNameTiles.namesNear(LatLng(38.5449, -121.7405), 500.0)
            assertTrue("3rd Street" in names && "B Street" in names)
            assertTrue("never more than the 3 by 3 around the center", asked.size <= RoadNameTiles.NAMES_NEAR_TILES)
            // A street outside the box is not a candidate.
            val tight = RoadNameTiles.namesNear(LatLng(38.5449, -121.7405), 40.0)
            assertTrue(tight.size < names.size)
        } finally {
            RoadNameTiles.fetch = before
            RoadNameTiles.clearCache()
        }
    }
}
