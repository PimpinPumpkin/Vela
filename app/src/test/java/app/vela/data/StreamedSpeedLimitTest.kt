package app.vela.data

import app.vela.core.model.LatLng
import app.vela.core.util.MvtLines
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Which road's limit is the one under the car. */
class StreamedSpeedLimitTest {
    private val lat = 48.2
    private val lng = 11.62
    private fun m(north: Double, east: Double) = LatLng(lat + north / 111_320.0, lng + east / (111_320.0 * Math.cos(Math.toRadians(lat))))
    private fun northSouth(limit: String, east: Double = 0.0) = MvtLines.Line(mapOf("maxspeed" to limit), listOf(m(-100.0, east), m(100.0, east)))
    private fun eastWest(limit: String, north: Double = 0.0) = MvtLines.Line(mapOf("maxspeed" to limit), listOf(m(north, 100.0), m(north, -100.0)))
    private fun at(lines: List<MvtLines.Line>, course: Double?, maxOff: Double = StreamedSpeedLimit.COURSE_DEG) =
        StreamedSpeedLimit.nearest(lines, lat, lng, course, maxOff)

    @Test fun aRoadWithNoLimitIsNotGivenTheBridgesNumber() {
        val lines = listOf(northSouth("none", 1.0), eastWest("60", 5.0))
        val road = at(lines, null)
        assertNotNull(road)
        assertNull(road!!.kmh)
        assertNull(at(lines, 0.0)!!.kmh)
    }

    @Test fun aCrossStreetIsNoAnswerOnAnUntaggedRoad() {
        assertNull(at(listOf(eastWest("35 mph")), 0.0))
        assertNull(at(listOf(eastWest("35 mph")), 180.0))
    }

    @Test fun theRoadBeingDrivenAnswersEitherWay() {
        for (course in listOf(0.0, 180.0, 359.0, 40.0, 220.0)) {
            assertEquals(50.0, at(listOf(eastWest("30"), northSouth("50", 3.0)), course)!!.kmh!!, 0.01)
        }
    }

    @Test fun withNoCourseTheNearestRoadAnswers() {
        assertEquals(30.0, at(listOf(eastWest("30"), northSouth("50", 3.0)), null)!!.kmh!!, 0.01)
    }

    @Test fun nothingWithinReachIsNoAnswer() {
        assertNull(at(listOf(northSouth("50", 25.0)), 0.0))
    }
}
