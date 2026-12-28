package app.vela.core.indoor

import app.vela.core.model.LatLng
import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Floor chips (folding and labels), room fills by use, label points, the stale-mirror check and the near-venue pick. */
class IndoorFloorsTest {
    private val sq = listOf(LatLng(38.5405, -121.7495), LatLng(38.5405, -121.7490), LatLng(38.5410, -121.7490), LatLng(38.5410, -121.7495))
    private fun room() = Room(sq, "Fixture Shop", RoomKind.TENANT)

    private fun level(ref: String, rooms: Int = 1, tag: String? = null) =
        IndoorLevel(ref, ref, rooms = List(rooms) { room() }, tagName = tag)

    private fun venue(levels: List<IndoorLevel>, cc: String? = null) =
        IndoorVenue("w1", "Fixture Hall", sq, levels, emptyList(), null, cc)

    @Test fun fractionalLevelsWithoutRoomsFoldIntoTheNearestFloor() {
        // a Grand Central-like stack: half levels for ramps and landings, one half level that holds rooms
        val v = venue(listOf(level("-1"), level("-0.6", 0), level("-0.5", 3), level("-0.4", 0), level("0"), level("1"), level("1.3", 0), level("1.7", 0)))
        val floors = IndoorFloors.of(v)
        assertEquals(listOf("1", "0", "-0.5", "-1"), floors.map { it.ref })
        assertEquals(setOf("1", "1.3", "1.7"), floors.single { it.ref == "1" }.members)
        assertEquals(setOf("-0.5", "-0.4", "-0.6"), floors.single { it.ref == "-0.5" }.members)
        assertEquals("1", IndoorFloors.floorOf(floors, "1.7"))
        assertEquals("-0.5", IndoorFloors.floorOf(floors, "-0.6"))
        assertNull(IndoorFloors.floorOf(floors, "7"))
        // labels: rounded, basements as B<n>; the kept half level clashes with B1 and shows its exact value
        assertEquals(listOf("1", "0", "-0.5", "B1"), floors.map { it.label })
    }

    @Test fun aVenueOfOnlyEmptyHalfLevelsKeepsThemAll() {
        val v = venue(listOf(level("0.5", 0), level("1.5", 0)))
        assertEquals(listOf("1.5", "0.5"), IndoorFloors.of(v).map { it.ref })
    }

    @Test fun groundIsOneInNorthAmericaAndEastAsia() {
        for (cc in listOf("US", "CA", "JP", "KR")) {
            assertEquals(cc, listOf("2", "1", "B1", "B2"), IndoorFloors.of(venue(listOf(level("-2"), level("-1"), level("0"), level("1")), cc)).map { it.label })
        }
        assertEquals(listOf("1", "0", "B1"), IndoorFloors.of(venue(listOf(level("-1"), level("0"), level("1")), "GB")).map { it.label })
        // no level 0: no shift
        assertEquals(listOf("2", "1"), IndoorFloors.of(venue(listOf(level("1"), level("2")), "US")).map { it.label })
    }

    @Test fun nameTagsWinAndClashesFallBack() {
        val tagged = venue(listOf(level("-1", tag = "LG"), level("0", tag = "G"), level("1")), "GB")
        assertEquals(listOf("1", "G", "LG"), IndoorFloors.of(tagged).map { it.label })
        // two floors tagged alike: the tags go, the numbers stay unique
        val clash = venue(listOf(level("0", tag = "L"), level("1", tag = "L")))
        assertEquals(listOf("1", "0"), IndoorFloors.of(clash).map { it.label })
        assertTrue(IndoorFloors.of(venue(emptyList())).isEmpty())
    }

    @Test fun fillFollowsUse() {
        assertEquals(RoomFill.FOOD, IndoorFill.fromTags(mapOf("amenity" to "restaurant"), RoomKind.TENANT, "food"))
        assertEquals(RoomFill.FOOD, IndoorFill.fromTags(mapOf("shop" to "coffee"), RoomKind.TENANT, "cafe"))
        assertEquals(RoomFill.SHOP, IndoorFill.fromTags(mapOf("shop" to "clothes"), RoomKind.TENANT, "shop"))
        assertEquals(RoomFill.TRANSIT, IndoorFill.fromTags(mapOf("indoor" to "room", "aeroway" to "gate"), RoomKind.TENANT, "shop"))
        assertEquals(RoomFill.TRANSIT, IndoorFill.fromTags(mapOf("indoor" to "area", "railway" to "platform"), RoomKind.COMMON, null))
        assertEquals(RoomFill.COMMON, IndoorFill.fromTags(mapOf("indoor" to "area"), RoomKind.COMMON, null))
        assertEquals(RoomFill.SERVICE, IndoorFill.fromTags(mapOf("amenity" to "restaurant"), RoomKind.SERVICE, "food"))
        assertEquals(RoomFill.ROOM, IndoorFill.fromTags(mapOf("indoor" to "room"), RoomKind.OTHER, null))
        // a room parsed without a fill (older shape) falls back on its kind
        assertEquals(RoomFill.SHOP, IndoorFill.of(Room(sq, "x", RoomKind.TENANT)))
        assertEquals(RoomFill.TOILETS, IndoorFill.of(Room(sq, null, RoomKind.TOILETS)))
        assertEquals(RoomFill.FOOD, IndoorFill.of(Room(sq, "x", RoomKind.TENANT, RoomFill.FOOD)))
    }

    @Test fun labelPointSitsInsideAUShapedRoom() {
        // a U open to the north: the centroid falls in the notch
        val u = listOf(LatLng(0.0, 0.0), LatLng(0.0, 0.003), LatLng(0.003, 0.003), LatLng(0.003, 0.002), LatLng(0.001, 0.002),
            LatLng(0.001, 0.001), LatLng(0.003, 0.001), LatLng(0.003, 0.0))
        val p = IndoorShapes.labelPoint(u)
        assertTrue("$p", IndoorGeo.contains(u, p))
        assertEquals(IndoorGeo.centroid(sq), IndoorShapes.labelPoint(sq)) // convex: the centroid
        assertEquals(0.0, IndoorShapes.distanceM(sq, LatLng(38.5407, -121.7492)), 0.0)
    }

    @Test fun aMonthsOldAreaDatabaseCannotSayNoVenue() {
        val now = java.time.Instant.parse("2026-12-04T12:00:00Z").toEpochMilli()
        assertTrue(IndoorReplyCheck.isStale("2026-05-31T22:37:44Z", now))
        assertFalse(IndoorReplyCheck.isStale("2026-12-04T10:10:22Z", now))
        assertFalse(IndoorReplyCheck.isStale(null, now))
        assertFalse(IndoorReplyCheck.isStale("not a date", now))
    }

    // ---- parser ------------------------------------------------------------------------------------

    private fun pt(lat: Double, lon: Double) = "{\"lat\":$lat,\"lon\":$lon}"
    private fun ring(s: Double, w: Double, n: Double, e: Double) = "${pt(s, w)},${pt(s, e)},${pt(n, e)},${pt(n, w)},${pt(s, w)}"
    private fun parse(text: String, p: LatLng, cc: String? = null) =
        IndoorParser.parse(ByteArrayInputStream(text.toByteArray()), p.lat, p.lng, cc)

    @Test fun overRoofedTracksTheNearbyVenueWithTheMostContentStandsIn() {
        // the point is on tracks between a small station building (30 m west) and a mall (50 m east)
        val at = LatLng(38.5000, -121.7000)
        val station = """{"type":"way","id":1,"tags":{"building":"train_station"},"geometry":[${ring(38.4995, -121.7010, 38.5005, -121.70035)}]}"""
        val mall = """{"type":"way","id":2,"tags":{"building":"retail","shop":"mall","name":"Fixture Arcade"},"geometry":[${ring(38.4995, -121.69943, 38.5005, -121.6985)}]}"""
        val shops = (0 until 3).joinToString(",") { i ->
            """{"type":"node","id":${10 + i},"lat":38.5001,"lon":${-121.6990 + i * 0.0001},"tags":{"shop":"books","name":"Fixture Books $i","level":"-1"}}"""
        }
        val stair = """{"type":"node","id":20,"lat":38.5,"lon":-121.7008,"tags":{"highway":"elevator","level":"0;1"}}"""
        val v = parse("""{"elements":[$station,$mall,$shops,$stair]}""", at)
        assertNotNull(v)
        assertEquals("w2", v!!.id)
        assertEquals(3, v.level("-1")!!.pois.size)
        // too far: nothing
        assertNull(parse("""{"elements":[$station,$mall,$shops]}""", LatLng(38.5030, -121.7000)))
        // a plain building nearby never stands in
        val plain = """{"type":"way","id":3,"tags":{"building":"yes"},"geometry":[${ring(38.4995, -121.69943, 38.5005, -121.6985)}]}"""
        assertNull(parse("""{"elements":[$plain,$shops]}""", at))
    }

    @Test fun platformsInfoDesksAndFloorNamesAreRead() {
        val bld = """{"type":"way","id":1,"tags":{"building":"train_station","name":"Fixture Station"},"geometry":[${ring(38.50, -121.70, 38.51, -121.69)}]}"""
        val platform = """{"type":"way","id":2,"tags":{"railway":"platform","public_transport":"platform","ref":"3","level":"-1","level:ref":"B1"},
            "geometry":[${ring(38.504, -121.696, 38.505, -121.694)}]}"""
        val food = """{"type":"way","id":3,"tags":{"indoor":"room","amenity":"restaurant","name":"Fixture Noodles","level":"0"},
            "geometry":[${ring(38.506, -121.696, 38.507, -121.695)}]}"""
        val info = """{"type":"node","id":4,"lat":38.505,"lon":-121.695,"tags":{"tourism":"information","information":"office","level":"0"}}"""
        val v = parse("""{"elements":[$bld,$platform,$food,$info]}""", LatLng(38.505, -121.695), "JP")!!
        val p = v.level("-1")!!.rooms.single()
        assertEquals(RoomFill.TRANSIT, p.fill)
        assertEquals("3", p.name)
        assertEquals(RoomKind.COMMON, p.kind)
        assertEquals("B1", v.level("-1")!!.tagName)
        assertEquals(RoomFill.FOOD, v.level("0")!!.rooms.single().fill)
        assertTrue(v.level("0")!!.connectors.any { it.kind == ConnectorKind.INFO })
        assertEquals(listOf("1", "B1"), IndoorFloors.of(v).map { it.label })
    }
}
