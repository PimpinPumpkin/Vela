package app.vela.ui.map

import app.vela.core.data.PaintedRoads
import app.vela.core.model.LatLng
import app.vela.ui.StreetPaint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The street paint on the map: the setting and its dial, the widths it is cut to, the drive's squares, and when a source is uploaded again. */
class StreetPaintTest {
    private val davis = LatLng(38.5449, -121.7405)
    private fun at(east: Double, north: Double) = LatLng(davis.lat + north / 110_540.0, davis.lng + east / (111_320.0 * Math.cos(Math.toRadians(davis.lat))))

    @Test fun theBrowseMapHasPaintWithTheSettingOnAndADriveHasItsOwn() {
        assertEquals(2, StreetPaint.source(tune = null, settingOn = true, navMode = false))
        assertEquals(0, StreetPaint.source(tune = null, settingOn = true, navMode = true))
        assertEquals(0, StreetPaint.source(tune = null, settingOn = false, navMode = false))
        assertEquals(1, StreetPaint.source(tune = 1, settingOn = false, navMode = true)) // the developer dial wins
    }

    /** The paint is cut to the widths the map draws its roads at. */
    @Test fun thePaintKnowsTheMapsRoadWidths() {
        val cls = mapOf(
            "motorway" to "motorway", "motorway_link" to "motorway_link", "trunk" to "trunk_primary", "primary" to "trunk_primary", "primary_link" to "link",
            "secondary" to "secondary_tertiary", "tertiary" to "secondary_tertiary", "residential" to "minor", "unclassified" to "minor", "service" to "service_track",
        )
        for ((highway, c) in cls) for (oneway in listOf(false, true)) {
            val drawn = RoadWidths.ONEWAY_WIDTH_M[c]?.takeIf { oneway } ?: RoadWidths.WIDTH_M.getValue(c)
            assertEquals("$highway oneway=$oneway", drawn, PaintedRoads.basemapWidth40M(mapOf("highway" to highway), oneway), 1e-9)
        }
    }

    @Test fun aDrivesNextSquareIsReadBeforeTheViewReachesTheEdge() {
        val box = DrivePaint.boxAround(at(DrivePaint.LEAD_M, 0.0))
        assertTrue(DrivePaint.holds(box, at(0.0, 0.0), at(DrivePaint.NEED_M, 0.0)))
        assertFalse(DrivePaint.holds(box, at(950.0, 0.0), at(1650.0, 0.0)))
        val (soon, later) = DrivePaint.ahead { at(it, 0.0) }
        assertEquals(1, soon.size)
        assertTrue(later.isNotEmpty() && later.all { it[1] > soon[0][1] })
        val north = DrivePaint.boxAround(LatLng(65.0, 10.0))
        assertTrue(DrivePaint.holds(north, LatLng(65.0, 10.0 - 600.0 / (111_320.0 * Math.cos(Math.toRadians(65.0)))), LatLng(65.0, 10.0)))
    }

    @Test fun theDrivesPaintIsUploadedAgainOnlyWhenItChanged() {
        fun marks() = listOf(PaintedRoads.Mark(PaintedRoads.Kind.LANE, listOf(davis, at(0.0, 100.0))))
        val g = DriveUploadGate(); val m = marks()
        assertFalse(g.unchanged(m, "drive|false"))
        g.note(m, "drive|false")
        assertTrue(g.unchanged(m, "drive|false"))
        assertFalse(g.unchanged(marks(), "drive|false")) // equal, but a new list
        assertFalse(g.unchanged(m, "drive|true")) // the other theme
        g.reset(); assertFalse(g.unchanged(m, "drive|false"))
    }

    @Test fun theStreetTilesOfTheRoadAheadComeNearestFirstAndEndAfter3Km() {
        val tiles = DrivePaint.streetTiles { at(it, 0.0) }
        assertEquals(tiles.size, tiles.toSet().size)
        assertTrue("${tiles.size}", tiles.size in 10..40 && tiles.all { it.z == 17 })
        val first = tiles.first()
        assertEquals((GoogleAreasPlan.worldX(davis.lng) * (1 shl 17)).toInt(), first.x)
        assertTrue(tiles.last().x > first.x + 8)
    }
}
