package app.vela.ui.map

import app.vela.core.indoor.IndoorLevel
import app.vela.core.indoor.IndoorPoi
import app.vela.core.indoor.IndoorVenue
import app.vela.core.indoor.Room
import app.vela.core.indoor.RoomFill
import app.vela.core.indoor.RoomKind
import app.vela.core.model.LatLng
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The filled floor plan: fills by use, folded technical levels, room labels, draw order, selector labels. */
class IndoorPlanStyleTest {
    private val ring = listOf(LatLng(38.5400, -121.7500), LatLng(38.5400, -121.7480), LatLng(38.5420, -121.7480), LatLng(38.5420, -121.7500))
    private val small = listOf(LatLng(38.5405, -121.7495), LatLng(38.5405, -121.7490), LatLng(38.5410, -121.7490), LatLng(38.5410, -121.7495))
    private val big = listOf(LatLng(38.5402, -121.7498), LatLng(38.5402, -121.7484), LatLng(38.5418, -121.7484), LatLng(38.5418, -121.7498))

    private fun props(json: String): List<JSONObject> {
        val f = JSONObject(json).getJSONArray("features")
        return (0 until f.length()).map { f.getJSONObject(it).getJSONObject("properties") }
    }

    @Test fun everyUseHasItsOwnFillInBothThemes() {
        for (dark in listOf(false, true)) {
            val fills = RoomFill.values().map { IndoorLayer.fillFor(it, openingFloor = true, dark = dark) }
            assertEquals("dark=$dark $fills", fills.size, fills.toSet().size)
            val p = if (dark) IndoorLayer.DARK else IndoorLayer.LIGHT
            // walls, floor and corridors are three different colors, and no room fill is the bare floor
            assertEquals(3, setOf(p.wall, p.ground, p.corridor).size)
            assertFalse(p.ground in fills)
        }
        assertEquals("#404968", IndoorLayer.fillFor(RoomFill.SHOP, true, dark = true))
        assertEquals("#3d4663", IndoorLayer.fillFor(RoomFill.SHOP, false, dark = true))
        assertEquals("#dfe6f3", IndoorLayer.fillFor(RoomFill.SHOP, true, dark = false))
        assertEquals("#fbe3cc", IndoorLayer.fillFor(RoomFill.FOOD, true, dark = false))
        assertEquals("#d3ecee", IndoorLayer.fillFor(RoomFill.TRANSIT, false, dark = false))
        assertEquals("#9aa0a6", IndoorLayer.LIGHT.wall)
    }

    @Test fun lightRoomsStandOffTheFloor() {
        // the old light set drew white rooms on a near-white floor with a 0.7 px #dadce0 edge; every fill now
        // differs from the floor by a visible step and the wall is darker than any fill
        fun lum(h: String) = (0..2).sumOf { h.substring(1 + 2 * it, 3 + 2 * it).toInt(16) }
        val p = IndoorLayer.LIGHT
        for (f in RoomFill.values()) {
            val c = IndoorLayer.fillFor(f, true, false)
            assertTrue("$f $c", lum(c) < lum(p.ground) || f == RoomFill.COMMON)
            assertTrue("$f wall", lum(p.wall) < lum(c) - 60)
        }
        assertTrue(lum(p.corridor) > lum(p.ground))
    }

    private fun venue() = IndoorVenue(
        id = "w1", name = "Fixture Station", outline = ring,
        levels = listOf(
            IndoorLevel("-1", "-1", rooms = listOf(Room(big, "Fixture Concourse", RoomKind.COMMON), Room(small, "4", RoomKind.COMMON, RoomFill.TRANSIT))),
            IndoorLevel("-0.6", "-0.6", pois = listOf(IndoorPoi(LatLng(38.5407, -121.7492), "Fixture Kiosk", "shop", "-0.6", "n9"))),
            IndoorLevel("0", "0", rooms = listOf(Room(small, "Fixture Deli", RoomKind.TENANT, RoomFill.FOOD), Room(big, null, RoomKind.COMMON))),
        ),
        entrances = emptyList(), defaultLevelRef = "0", countryCode = "US",
    )

    @Test fun halfLevelsDrawWithTheirFloorAndTenantsCarryTheFloorName() {
        val p = props(IndoorLayer.geoJson(venue(), dark = false))
        assertEquals(setOf("0", "-1"), p.filter { it.getString("kind") == "slab" }.map { it.getString("level") }.toSet())
        val kiosk = p.single { it.getString("kind") == "poi" }
        assertEquals("-1", kiosk.getString("level")) // -0.6 holds no room: folded into the nearest floor, -1
        assertEquals("B1", kiosk.getString("lv"))
        val ui = IndoorUi(venue(), "0", shown = true)
        assertEquals(listOf("1", "B1"), ui.floors.map { it.label })
        assertEquals("0", IndoorUi.defaultLevel(venue()))
    }

    @Test fun commonAreasAndPlatformsAreLabeledShopsAreNot() {
        val p = props(IndoorLayer.geoJson(venue(), dark = false))
        val labels = p.filter { it.getString("kind") == "rlabel" }
        assertEquals(setOf("Fixture Concourse", "4"), labels.map { it.getString("name") }.toSet())
        assertEquals(IndoorLayer.LIGHT.transitInk, labels.single { it.getString("name") == "4" }.getString("ink"))
        assertTrue(IndoorLayer.roomLabeled(Room(small, "Hall", RoomKind.COMMON)))
        assertFalse(IndoorLayer.roomLabeled(Room(small, "Fixture Deli", RoomKind.TENANT)))
        assertFalse(IndoorLayer.roomLabeled(Room(small, null, RoomKind.COMMON)))
    }

    @Test fun largerFillsDrawFirstSoRoomsSitOnTheirConcourse() {
        val rooms = props(IndoorLayer.geoJson(venue(), dark = false)).filter { it.getString("kind") == "room" && it.getString("level") == "0" }
        assertEquals(listOf(IndoorLayer.LIGHT.common, IndoorLayer.LIGHT.food), rooms.map { it.getString("c") })
        assertNotEquals(rooms[0].getString("c"), rooms[1].getString("c"))
    }

    @Test fun theCameraOverTracksBesideTheVenueStillCounts() {
        val v = venue()
        // 60 m east of the outline: inside the lookup's 80 m reach
        assertTrue(IndoorLayer.near(v, LatLng(38.5410, -121.7480 + 60.0 / 87_120.0)))
        assertFalse(IndoorLayer.near(v, LatLng(38.5410, -121.7480 + 300.0 / 87_120.0)))
    }
}
