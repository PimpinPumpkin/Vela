package app.vela.core.util

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneOffset

/** Wall clock to instant across a clock change, in a zone west of UTC (review sweep 11-29). */
class PlaceZoneDstTest {
    private val newYork = Json.parseToJsonElement(
        """["America/New_York",["EST","Eastern Standard Time","EDT","Eastern Daylight Time"],-300,[498198,0,501391,60,507102,0]]""",
    )
    private fun utc(y: Int, mo: Int, d: Int, h: Int, mi: Int) = LocalDateTime.of(y, mo, d, h, mi).toEpochSecond(ZoneOffset.UTC)

    @Test fun repeatedHourTakesTheLaterInstant() {
        val z = PlaceZone.fromBlock(newYork)!!
        // 2027-11-07: clocks go back at 06:00 UTC, so 01:30 happens at 05:30 UTC (EDT) and again at 06:30 UTC (EST).
        assertEquals(utc(2027, 11, 7, 6, 30), z.epochSec(LocalDateTime.of(2027, 11, 7, 1, 30)))
    }

    @Test fun skippedHourReadsAfterTheJump() {
        val z = PlaceZone.fromBlock(newYork)!!
        // 2027-03-14: clocks jump from 02:00 to 03:00 at 07:00 UTC; 02:30 does not exist and reads as 03:30 EDT = 07:30 UTC.
        assertEquals(utc(2027, 3, 14, 7, 30), z.epochSec(LocalDateTime.of(2027, 3, 14, 2, 30)))
    }

    @Test fun ordinaryTimesStayExactOnEitherSide() {
        val z = PlaceZone.fromBlock(newYork)!!
        assertEquals(utc(2027, 3, 14, 6, 59), z.epochSec(LocalDateTime.of(2027, 3, 14, 1, 59)))
        assertEquals(utc(2027, 3, 14, 7, 0), z.epochSec(LocalDateTime.of(2027, 3, 14, 3, 0)))
        assertEquals(utc(2027, 1, 10, 17, 0), z.epochSec(LocalDateTime.of(2027, 1, 10, 12, 0)))
    }

    @Test fun aRulesBlockWithANonArrayStepListIsRefused() {
        assertEquals(null, PlaceZone.fromBlock(Json.parseToJsonElement("""["Europe/London",[],0,"x"]""")))
        assertNotNull(PlaceZone.fromBlock(Json.parseToJsonElement("""["Europe/London",[],0,null]""")))
    }
}
