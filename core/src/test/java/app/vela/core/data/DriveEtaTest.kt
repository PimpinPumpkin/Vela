package app.vela.core.data

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DriveEtaTest {
    private val davis = LatLng(38.5449, -121.7405)
    private val sacramento = LatLng(38.5816, -121.4944)

    @Test fun aFewStepsKeepTheAnswerAndABlockOrTwoDoNot() {
        val key = DriveEta.key("a", LatLng(38.54490, -121.74050))
        assertEquals(key, DriveEta.key("a", LatLng(38.54495, -121.74055)))
        assertNotEquals(key, DriveEta.key("a", LatLng(38.5489, -121.7405)))
        assertNotEquals(key, DriveEta.key("b", LatLng(38.54490, -121.74050)))
        assertNull(DriveEta.kept(key))
        DriveEta.keep(key, 1_200.0)
        assertEquals(1_200.0, DriveEta.kept(key)!!, 0.0)
    }

    @Test fun onlyADriveThatCanBeOneIsAskedForAndShown() {
        assertTrue(DriveEta.worthAsking(davis, sacramento))
        assertFalse(DriveEta.worthAsking(davis, LatLng(38.5450, -121.7405)))
        assertFalse(DriveEta.worthAsking(davis, LatLng(35.68, 139.76)))
        assertEquals(1_300.0, DriveEta.accepted(davis, sacramento, 1_300.0), 0.0)
        assertEquals(DriveEta.NO_ROAD, DriveEta.accepted(davis, sacramento, 60.0), 0.0)
        assertEquals(DriveEta.NO_ROAD, DriveEta.accepted(davis, sacramento, 0.0), 0.0)
    }

    @Test fun aWalkHasItsOwnAnswerAndIsAskedForOnlyInReach() {
        assertNotEquals(DriveEta.key("a", davis), DriveEta.key("a", davis, onFoot = true))
        assertTrue(DriveEta.worthAsking(davis, sacramento, onFoot = true))
        assertFalse(DriveEta.worthAsking(davis, LatLng(37.7793, -122.4193), onFoot = true))
        assertTrue(DriveEta.worthAsking(davis, LatLng(37.7793, -122.4193)))
    }

    @Test fun minutesAreWholeAndMissingWhereThereIsNoTime() {
        assertEquals(1, DriveEta.minutes(10.0))
        assertEquals(22, DriveEta.minutes(1_300.0))
        for (none in listOf(null, DriveEta.NO_ROAD, DriveEta.DAY_S)) assertNull(DriveEta.minutes(none))
    }

    @Test fun theRoutersReplyIsATimeOrNoRoadOrNothing() {
        assertEquals(1_285.4, DriveEta.parse(200, """{"code":"Ok","routes":[{"duration":1285.4,"distance":25104.0}]}""")!!, 0.0)
        assertEquals(DriveEta.NO_ROAD, DriveEta.parse(400, """{"code":"NoRoute","message":"Impossible route"}""")!!, 0.0)
        assertNull(DriveEta.parse(400, """{"code":"InvalidQuery"}"""))
        assertNull(DriveEta.parse(502, "<html>Bad gateway</html>"))
        assertNull(DriveEta.parse(200, """{"code":"Ok","routes":[]}"""))
    }
}
