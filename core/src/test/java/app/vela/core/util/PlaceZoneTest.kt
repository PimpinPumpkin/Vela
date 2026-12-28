package app.vela.core.util

import app.vela.core.data.google.parse.SearchParser
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneOffset

/** A place's own clock: Google's zone id and rules block, the stale-phone-rules case, the nearest-place fallback. */
class PlaceZoneTest {
    @Before fun fresh() = PlaceZones.clear()
    @After fun clean() = PlaceZones.clear()

    private fun ms(y: Int, mo: Int, d: Int, h: Int, mi: Int = 0) = LocalDateTime.of(y, mo, d, h, mi).toEpochSecond(ZoneOffset.UTC) * 1000L
    private fun block(json: String) = PlaceZone.fromBlock(Json.parseToJsonElement(json))!!

    // Google's rules for a zone with daylight time: the last transition behind the reply (2026-10-25 01:00 UTC, hour 498025), then the next ones.
    private val london = """["Europe/London",["GMT","Greenwich Mean Time","BST","British Summer Time"],0,[498025,0,501721,60,506929,0]]"""
    private val newYork = """["America/New_York",["EST","Eastern Standard Time","EDT","Eastern Daylight Time"],-300,[498198,0,501391,60,507102,0]]"""

    @Test fun rulesBlockGivesStandardAndDaylightOffsets() {
        val z = block(london)
        assertEquals(0, z.offsetSec(ms(2026, 11, 28, 12) / 1000))
        assertEquals(3600, z.offsetSec(ms(2027, 7, 1, 12) / 1000))
        val ny = block(newYork)
        assertEquals(-5 * 3600, ny.offsetSec(ms(2026, 12, 1, 0) / 1000))
        assertEquals(-4 * 3600, ny.offsetSec(ms(2027, 6, 1, 0) / 1000))
    }

    @Test fun localClockIsThePlacesNotThePhones() {
        val z = block(london)
        assertEquals(LocalDateTime.of(2026, 11, 28, 12, 30), z.localDateTime(ms(2026, 11, 28, 12, 30)))
        assertEquals(LocalDateTime.of(2027, 7, 1, 13, 5), z.localDateTime(ms(2027, 7, 1, 12, 5)))
        val tokyo = block("""["Asia/Tokyo",["JST","Japan Standard Time","JST","Japan Standard Time"],540,[164537,0]]""")
        assertEquals(LocalDateTime.of(2026, 11, 29, 6, 0), tokyo.localDateTime(ms(2026, 11, 28, 21, 0)))
    }

    @Test fun googlesRulesBeatAStalePhoneTable() {
        // A phone whose zone data still says UTC+0 for this id after a law change: the reply says UTC+1 for good from hour 498000.
        val law = block("""["Europe/London",["XST","Test Time","XST","Test Time"],60,[498000,0]]""")
        assertEquals(3600, law.offsetSec(ms(2026, 11, 28, 12) / 1000))
        // Before the first listed transition the phone's own table for the id answers.
        assertEquals(0, law.offsetSec(ms(2026, 1, 15, 12) / 1000))
    }

    @Test fun epochSecInvertsLocalDateTime() {
        val z = block(newYork)
        val local = LocalDateTime.of(2027, 6, 1, 9, 30)
        assertEquals(local, z.localDateTime(z.epochSec(local) * 1000L))
        assertEquals(ms(2027, 6, 1, 13, 30) / 1000, z.epochSec(local))
    }

    @Test fun badBlocksAreRefused() {
        assertNull(PlaceZone.fromBlock(Json.parseToJsonElement("""["Europe/London",[],0,[498025]]""")))
        assertNull(PlaceZone.fromBlock(Json.parseToJsonElement("""["Europe/London",[],99999,[]]""")))
        assertNull(PlaceZone.fromBlock(Json.parseToJsonElement("""["Europe/London",[],0,[500,0,400,60]]""")))
        assertNull(PlaceZone.fromBlock(Json.parseToJsonElement("""[null,[],0,[]]""")))
    }

    private fun place(fid: String?, lat: Double, lng: Double) = Place(id = "t:$lat", name = "P", location = LatLng(lat, lng), featureId = fid)

    private fun listReply(vararg rows: Triple<String, Pair<Double, Double>, String>): String {
        val entries = rows.joinToString(",") { (fid, ll, zone) ->
            val node = MutableList(40) { "null" }
            node[9] = "[null,null,${ll.first},${ll.second}]"
            node[10] = "\"$fid\""
            node[11] = "\"Place $fid\""
            node[30] = "\"$zone\""
            "[null,${node.joinToString(",", "[", "]")}]"
        }
        val root = MutableList(70) { "null" }
        root[64] = "[$entries]"
        return root.joinToString(",", "[", "]")
    }

    @Test fun searchReplyTeachesEachPlacesZone() {
        val root = Json.parseToJsonElement(listReply(
            Triple("0x1:0xa", 38.5449 to -121.7405, "America/Los_Angeles"),
            Triple("0x2:0xb", 51.5194 to -0.1270, "Europe/London"),
        ))
        assertEquals(2, SearchParser.parse("q", root).places.size)
        assertEquals("America/Los_Angeles", PlaceZones.zoneFor("0x1:0xa", 0.0, 0.0)?.id)
        assertEquals("Europe/London", PlaceZones.zoneFor("0X2:0XB", 0.0, 0.0)?.id) // feature ids compare without case
        assertNull(PlaceZones.zoneFor("0x9:0xz", 10.0, 10.0))
    }

    @Test fun aPlaceWithoutAnIdTakesTheNearbyZoneAndNothingFarOff() {
        PlaceZones.learn("0x1:0xa", 38.5449, -121.7405, "America/Los_Angeles")
        assertEquals("America/Los_Angeles", PlaceZones.zoneFor(place(null, 38.60, -121.80))?.id) // about 8 km away
        assertNull(PlaceZones.zoneFor(place(null, 40.7, -74.0))) // another coast: unknown, the phone clock stays
    }

    @Test fun focusedReplyRulesApplyToEveryPlaceOfThatZone() {
        PlaceZones.learn("0x2:0xb", 51.5194, -0.1270, "Europe/London")
        PlaceZones.learn("0x3:0xc", 51.50, -0.12, "Europe/London")
        PlaceZones.learnRules(block("""["Europe/London",["XST","Test Time","XST","Test Time"],60,[498000,0]]"""))
        val z = PlaceZones.zoneFor(place("0x3:0xc", 51.50, -0.12))!!
        assertEquals(LocalDateTime.of(2026, 11, 28, 13, 0), z.localDateTime(ms(2026, 11, 28, 12)))
    }

    @Test fun localDateTimeIsNullWhenUnknownAndLocalNowFallsBackToPhone() {
        val p = place("0x5:0xe", 1.0, 1.0)
        assertNull(PlaceZones.localDateTime(p))
        assertNotNull(PlaceZones.localNow(p))
    }
}
