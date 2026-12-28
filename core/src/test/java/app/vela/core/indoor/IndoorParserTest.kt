package app.vela.core.indoor

import app.vela.core.model.LatLng
import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Parses the trimmed, anonymized fixture `indoor/venue_davis.json`: an Overpass `out geom` reply shaped from
 * a real two-storey mall's tag mix (invented names, relocated to Davis, polygons synthesized), with a nested
 * kiosk building at the center, a neighboring parkade, level-less elements, furniture and an element
 * outside the ring.
 */
class IndoorParserTest {
    private val at = LatLng(38.5444384, -121.7402785) // inside the venue AND the nested kiosk

    private fun fixtureText(): String =
        javaClass.classLoader!!.getResourceAsStream("indoor/venue_davis.json")!!.use { String(it.readBytes(), Charsets.UTF_8) }

    private fun parse(text: String = fixtureText(), p: LatLng = at, cc: String? = "US"): IndoorVenue? =
        IndoorParser.parse(ByteArrayInputStream(text.toByteArray()), p.lat, p.lng, cc)

    private val venue: IndoorVenue by lazy { parse()!! }

    @Test fun picksTheMallNotTheNestedKiosk() {
        assertEquals("w900001", venue.id)
        assertEquals("Fixture Galleria", venue.name)
        assertEquals(4, venue.outline.size) // open ring, closing point not repeated
        assertTrue(IndoorGeo.contains(venue.outline, at))
    }

    @Test fun levelsAreOrderedAndNamed() {
        assertEquals(listOf("-1", "0", "1"), venue.levels.map { it.ref })
        // level_name L1 / L2 on the fixture's levels 0 / 1 normalize to 1 / 2; the untagged basement keeps -1
        assertEquals(listOf("-1", "1", "2"), venue.levels.map { it.displayName })
        assertEquals("0", venue.defaultLevelRef)
        assertEquals("US", venue.countryCode)
    }

    @Test fun withoutLevelNameTagsTheUsRuleShiftsAndOtherCountriesDoNot() {
        val noTags = fixtureText().replace("\"level_name\"", "\"x_name\"")
        assertEquals(listOf("-1", "1", "2"), parse(noTags, cc = "US")!!.levels.map { it.displayName })
        assertEquals(listOf("-1", "0", "1"), parse(noTags, cc = "FR")!!.levels.map { it.displayName })
        assertEquals(listOf("-1", "0", "1"), parse(noTags, cc = null)!!.levels.map { it.displayName })
    }

    @Test fun entrancesSitOnTheOutlineWithOutwardBearings() {
        val e = venue.entrances
        assertEquals(9, e.size) // 3 shop doors inside and the staircase are not building entrances
        assertEquals(
            mapOf(EntranceKind.MAIN to 2, EntranceKind.SECONDARY to 3, EntranceKind.SERVICE to 2, EntranceKind.EMERGENCY to 2),
            e.groupingBy { it.kind }.eachCount(),
        )
        assertEquals(EntranceKind.MAIN, e.first().kind) // main doors sort first
        for (en in e) assertTrue("${en.kind} not on the wall", IndoorGeo.nearestEdge(venue.outline, en.point).first < 1.0)
        fun bearingNear(b: Double, want: Double) = Math.abs(((b - want + 540.0) % 360.0) - 180.0) < 2.0
        // the first main door is on the north wall, the second on the east wall
        val mains = e.filter { it.kind == EntranceKind.MAIN }
        assertTrue(mains.any { bearingNear(it.bearing, 0.0) })
        assertTrue(mains.any { bearingNear(it.bearing, 90.0) })
        // the service door on the west wall faces west, the one on the south wall faces south
        val service = e.filter { it.kind == EntranceKind.SERVICE }
        assertTrue(service.any { bearingNear(it.bearing, 270.0) })
        assertTrue(service.any { bearingNear(it.bearing, 180.0) })
        assertTrue(e.all { it.level != null })
    }

    @Test fun roomsLandOnTheirOwnLevelAndMultiLevelRoomsOnEach() {
        val l0 = venue.level("0")!!; val l1 = venue.level("1")!!; val lm1 = venue.level("-1")!!
        assertTrue(l0.rooms.count { it.kind == RoomKind.TENANT } >= 10)
        assertTrue(l1.rooms.count { it.kind == RoomKind.TENANT } >= 10)
        assertEquals(4, lm1.rooms.size)
        // an `indoor=area` with level "0;1" is on both floors
        for (l in listOf(l0, l1)) {
            val a = l.rooms.firstOrNull { it.name == "Fixture Atrium" }
            assertNotNull(a)
            assertEquals(RoomKind.COMMON, a!!.kind)
        }
        assertNull(lm1.rooms.firstOrNull { it.name == "Fixture Atrium" })
        // storage and vacant units draw as plain fills, unlabeled
        assertTrue(l0.rooms.any { it.kind == RoomKind.SERVICE && it.name == null })
        assertTrue(l1.rooms.any { it.kind == RoomKind.SERVICE && it.name == null })
        // polygons are open rings
        assertTrue(l0.rooms.all { it.polygon.size == 4 })
    }

    @Test fun corridorsKeepTheirShapeAndLevelLessOnesDefaultToGround() {
        assertEquals(2, venue.level("-1")!!.corridors.size)
        val l0 = venue.level("0")!!
        assertTrue(l0.corridors.any { !it.closed && it.path.size == 2 }) // highway=corridor line
        assertTrue(venue.level("1")!!.corridors.any { it.closed })
    }

    @Test fun connectorsFollowRepeatOnAndKind() {
        val l0 = venue.level("0")!!; val l1 = venue.level("1")!!
        for (l in listOf(l0, l1)) {
            assertTrue("elevator on ${l.ref}", l.connectors.any { it.kind == ConnectorKind.ELEVATOR })
        }
        assertTrue(l1.connectors.any { it.kind == ConnectorKind.ESCALATOR }) // highway=steps + conveying
        assertTrue(l0.connectors.any { it.kind == ConnectorKind.STAIRS }) // steps with a level and no conveying
        // toilets: a level-0 node, and a level-1 room that is also a TOILETS room
        assertTrue(l0.connectors.any { it.kind == ConnectorKind.TOILETS })
        assertTrue(l1.connectors.any { it.kind == ConnectorKind.TOILETS })
        assertTrue(l1.rooms.any { it.kind == RoomKind.TOILETS })
    }

    @Test fun tenantPoisComeFromTaggedNodesAndNamedRooms() {
        val l1 = venue.level("1")!!
        // the node and the room both say "Fixture Pizza Kitchen": one label, from the tagged node
        val pizza = l1.pois.filter { it.name == "Fixture Pizza Kitchen" }
        assertEquals(1, pizza.size)
        assertEquals("food", pizza[0].category)
        assertTrue(pizza[0].osmId.startsWith("n"))
        // named indoor=room ways without a shop tag still become labels, in the shop group by default
        assertTrue(venue.level("0")!!.pois.any { it.osmId.startsWith("w") && it.category == "shop" })
        // categories are PoiIcons group keys
        for (l in venue.levels) for (p in l.pois) assertTrue(p.category, p.category in IndoorPoiCategory.GROUPS)
        assertTrue(venue.levels.flatMap { it.pois }.any { it.category == "food" })
        assertTrue(venue.levels.flatMap { it.pois }.any { it.category == "cafe" })
        assertTrue(venue.levels.flatMap { it.pois }.any { it.category == "civic" }) // a bank
    }

    @Test fun elementsWithoutALevelTagAreAssumedOnLevelZero() {
        val assumed = venue.levels.flatMap { it.pois }.filter { it.levelAssumed }
        assertEquals(3, assumed.size)
        assertTrue(assumed.all { it.level == "0" })
        assertTrue(venue.level("0")!!.pois.containsAll(assumed))
    }

    @Test fun furnitureStorageAndOutsideElementsProduceNoPois() {
        val all = venue.levels.flatMap { it.pois }
        assertTrue(all.none { it.name == "Fixture Outside Shop" })
        assertTrue(all.none { it.name == "Storage" })
        assertTrue(all.all { it.name.isNotBlank() })
        assertFalse(venue.level("0")!!.pois.any { it.osmId == "n910008" }) // the bench
    }

    @Test fun poiPointsAreInsideTheOutline() {
        for (l in venue.levels) for (p in l.pois) assertTrue(IndoorGeo.contains(venue.outline, p.point))
    }

    @Test fun noVenueOutsideEveryBuilding() {
        assertNull(parse(p = LatLng(38.60, -121.60)))
    }

    @Test fun aBuildingWithNothingIndoorsIsNotAVenue() {
        // the point is in a plain building; the only mapped shop is outside it
        val ring = "${pt(38.50, -121.70)},${pt(38.50, -121.69)},${pt(38.51, -121.69)},${pt(38.51, -121.70)},${pt(38.50, -121.70)}"
        val bld = """{"type":"way","id":1,"tags":{"building":"yes"},"geometry":[$ring]}"""
        val shop = """{"type":"node","id":2,"lat":38.52,"lon":-121.695,"tags":{"shop":"books","name":"Fixture Books"}}"""
        assertNull(parse("""{"elements":[$bld,$shop]}""", LatLng(38.505, -121.695)))
    }

    // ---- relation-shaped buildings --------------------------------------------------------------

    private fun pt(lat: Double, lon: Double) = "{\"lat\":$lat,\"lon\":$lon}"

    @Test fun multipolygonBuildingIsStitchedFromItsOuterWays() {
        val a = pt(38.50, -121.70); val b = pt(38.50, -121.69); val c = pt(38.51, -121.69); val d = pt(38.51, -121.70)
        val rel = """{"type":"relation","id":77,"tags":{"building":"retail","shop":"mall","name":"Fixture Court"},
            "members":[
              {"type":"way","role":"outer","geometry":[$a,$b,$c]},
              {"type":"way","role":"outer","geometry":[$a,$d,$c]}
            ]}"""
        val room = """{"type":"way","id":5,"tags":{"indoor":"room","level":"0","name":"Fixture Shoes"},
            "geometry":[${pt(38.504, -121.696)},${pt(38.504, -121.695)},${pt(38.505, -121.695)},${pt(38.505, -121.696)},${pt(38.504, -121.696)}]}"""
        val v = parse("""{"elements":[$rel,$room]}""", LatLng(38.505, -121.695 - 0.002))!!
        assertEquals("r77", v.id)
        assertEquals(4, v.outline.size)
        assertEquals(1, v.level("0")!!.rooms.size)
        assertEquals("Fixture Shoes", v.level("0")!!.pois.single().name)
    }

    @Test fun levelRangesAndFractionsBuildTheirOwnLevels() {
        val ring = "${pt(38.50, -121.70)},${pt(38.50, -121.69)},${pt(38.51, -121.69)},${pt(38.51, -121.70)},${pt(38.50, -121.70)}"
        val bld = """{"type":"way","id":1,"tags":{"building":"yes","shop":"mall"},"geometry":[$ring]}"""
        val stairs = """{"type":"way","id":2,"tags":{"highway":"steps","level":"0-2"},"geometry":[${pt(38.505, -121.695)},${pt(38.5051, -121.695)}]}"""
        val mezz = """{"type":"node","id":3,"lat":38.505,"lon":-121.6951,"tags":{"shop":"books","name":"Fixture Books","level":"1.5"}}"""
        val v = parse("""{"elements":[$bld,$stairs,$mezz]}""", LatLng(38.505, -121.695), cc = "US")!!
        assertEquals(listOf("0", "1", "1.5", "2"), v.levels.map { it.ref })
        assertEquals(listOf("1", "2", "2.5", "3"), v.levels.map { it.displayName })
        assertEquals("Fixture Books", v.level("1.5")!!.pois.single().name)
        assertTrue(listOf("0", "1", "2").all { r -> v.level(r)!!.connectors.single().kind == ConnectorKind.STAIRS })
    }

    @Test fun footprintAndEntrancesAloneStillMakeAVenue() {
        val ring = "${pt(38.50, -121.70)},${pt(38.50, -121.69)},${pt(38.51, -121.69)},${pt(38.51, -121.70)},${pt(38.50, -121.70)}"
        val bld = """{"type":"way","id":1,"tags":{"building":"retail","name":"Fixture Hall"},"geometry":[$ring]}"""
        val door = """{"type":"node","id":9,"lat":38.51,"lon":-121.695,"tags":{"entrance":"main"}}"""
        val v = parse("""{"elements":[$bld,$door]}""", LatLng(38.505, -121.695))!!
        assertTrue(v.levels.isEmpty())
        assertEquals(1, v.entrances.size)
        assertEquals(0.0, v.entrances[0].bearing, 2.0) // north wall
        assertNull(v.defaultLevelRef)
        // the same building with no door: nothing to show, not a venue
        assertNull(parse("""{"elements":[$bld]}""", LatLng(38.505, -121.695)))
    }

    @Test fun aGiantPolygonIsNotAVenue() {
        val ring = "${pt(38.0, -122.0)},${pt(38.0, -121.0)},${pt(39.0, -121.0)},${pt(39.0, -122.0)},${pt(38.0, -122.0)}"
        val bld = """{"type":"way","id":1,"tags":{"building":"yes"},"geometry":[$ring]}"""
        val door = """{"type":"node","id":9,"lat":39.0,"lon":-121.5,"tags":{"entrance":"main"}}"""
        assertNull(parse("""{"elements":[$bld,$door]}""", LatLng(38.5, -121.5)))
    }

    @Test fun categoryMappingCoversTagsAndNames() {
        fun c(vararg kv: Pair<String, String>, name: String? = null) = IndoorPoiCategory.of(mapOf(*kv), name)
        assertEquals("food", c("amenity" to "fast_food"))
        assertEquals("cafe", c("amenity" to "cafe"))
        assertEquals("health", c("amenity" to "pharmacy"))
        assertEquals("civic", c("amenity" to "bank"))
        assertEquals("food", c("shop" to "bakery"))
        assertEquals("shop", c("shop" to "clothes"))
        assertEquals("food", c("amenity" to "restaurant", "shop" to "mall")) // amenity first
        assertEquals("cafe", c(name = "Bean Espresso Bar"))
        assertEquals("food", c(name = "Fixture Noodle House"))
        assertEquals("health", c(name = "Fixture Dental"))
        assertEquals("shop", c(name = "Fixture Outfitters"))
        assertTrue(IndoorPoiCategory.isNoiseAmenity("bench"))
        assertFalse(IndoorPoiCategory.isNoiseAmenity("restaurant"))
        assertTrue(IndoorPoiCategory.isVacant(mapOf("shop" to "vacant")))
        assertTrue(IndoorPoiCategory.isVacant(mapOf("disused:shop" to "clothes")))
    }
}
