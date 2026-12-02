package app.vela.core.data.transit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The `rentals` reply: a Lyon fixture captured from the service on 2026-11-04 (three Vélo'v
 *  stations, a car-share station and a scooter station), plus small replies for the dock rules. */
class TransitousBikeShareTest {
    private val lyon = javaClass.getResourceAsStream("/transitous/rentals-lyon.json")!!.bufferedReader().readText()

    private fun station(docks: String, extra: String = "") = """
        {"providerGroups":[],"providers":[],"vehicles":[],"zones":[],"stations":[
          {"id":"7","providerId":"test-bikes","providerGroupId":"test","name":" Covell Park ",
           "lat":38.5617,"lon":-121.7604,"isRenting":true,"isReturning":true,"numVehiclesAvailable":5,
           "formFactors":["BICYCLE"],"vehicleTypesAvailable":{"A":5,"B":0,"C":0},
           "vehicleDocksAvailable":$docks $extra,"bbox":[]}
        ]}
    """.trimIndent()

    @Test fun `only bike stations are kept, with their counts and flags`() {
        val all = Transitous.parseBikeStations(lyon)
        assertNotNull(all)
        assertEquals(listOf("10036", "1001", "2039"), all!!.map { it.key.substringAfter('/') })
        val full = all[0]
        assertEquals("fr-stations-velov-de-la-metropole-de-lyon-disponibilites-temps-reel/10036", full.key)
        assertEquals("STALINGRAD", full.name)
        assertEquals("Boulevard Stalingrad/angle rue Charlie Chaplin", full.address)
        assertEquals(45.77435, full.lat, 1e-9)
        assertEquals(4.859157, full.lon, 1e-9)
        assertEquals(18, full.bikes)
        assertTrue(full.renting && full.returning)
        assertEquals("an empty station is still listed", 0, all[1].bikes)
        assertFalse("a station out of service rents nothing", all[2].renting)
        assertFalse(all[2].returning)
    }

    @Test fun `a feed with no dock counts leaves the docks unknown`() {
        // Vélo'v sends no per-type dock counts and the public instance no numDocksAvailable.
        assertTrue(Transitous.parseBikeStations(lyon)!!.all { it.docks == null })
        assertNull(Transitous.parseBikeStations(station("{}"))!!.single().docks)
    }

    @Test fun `one dock count repeated under each vehicle type is the largest, not the sum`() {
        val s = Transitous.parseBikeStations(station("""{"A":4,"B":4,"C":4}"""))!!.single()
        assertEquals(4, s.docks)
        assertEquals("Covell Park", s.name)
        assertNull("no address in the reply", s.address)
    }

    @Test fun `the station's own free-dock total wins when the reply has it`() {
        val s = Transitous.parseBikeStations(station("""{"A":4,"B":4,"C":4}""", ""","numDocksAvailable":9"""))!!.single()
        assertEquals(9, s.docks)
    }

    private fun one(formFactors: String, bikes: Int, docks: String) = """
        {"stations":[{"id":"9","providerId":"test-op","name":"Spot","lat":38.5449,"lon":-121.7405,
          "isRenting":true,"isReturning":true,"numVehiclesAvailable":$bikes,"formFactors":$formFactors,
          "vehicleTypesAvailable":{},"vehicleDocksAvailable":$docks,"bbox":[]}]}
    """.trimIndent()

    @org.junit.Before fun forget() = Transitous.clearBikeShareOperators()

    @Test fun `a whole service area is not a station, and scooters at a station do not drop it`() {
        // Thousands of bikes at one point: a service area.
        assertTrue(Transitous.parseBikeStations(one("""["BICYCLE"]""", 5887, "{}"))!!.isEmpty())
        assertEquals(1, Transitous.parseBikeStations(one("""["BICYCLE"]""", 60, "{}"))!!.size)
        // A station-based system whose stations also take scooters, with no dock count (Velospot).
        assertEquals(1, Transitous.parseBikeStations(one("""["BICYCLE","SCOOTER_STANDING"]""", 2, "{}"))!!.size)
    }

    /** [n] stations of one operator on a line north from the Davis fixture, [spacingM] apart. */
    private fun row(provider: String, n: Int, spacingM: Double, startId: Int = 0) = (0 until n).joinToString(",") { i ->
        """{"id":"${startId + i}","providerId":"$provider","providerGroupId":"$provider","name":"S$i",
          "lat":${38.5449 + i * spacingM / 111_320.0},"lon":-121.7405,"isRenting":true,"isReturning":true,
          "numVehiclesAvailable":1,"formFactors":["BICYCLE"],"vehicleTypesAvailable":{},"vehicleDocksAvailable":{},"bbox":[]}"""
    }

    @Test fun `parking spots packed closer than stations ever are left out, by operator`() {
        val reply = """{"stations":[${row("spots", 30, 25.0)},${row("docks", 12, 150.0, 100)}]}"""
        val got = Transitous.parseBikeStations(reply)!!
        assertEquals(setOf("docks"), got.map { it.key.substringBefore('/') }.toSet())
        assertEquals(12, got.size)
    }

    @Test fun `the verdict on an operator holds in a view too small to judge`() {
        Transitous.parseBikeStations("""{"stations":[${row("spots", 30, 25.0)}]}""")
        assertTrue("three of its spots, after thirty were judged", Transitous.parseBikeStations("""{"stations":[${row("spots", 3, 25.0)}]}""")!!.isEmpty())
        assertEquals("three of an unjudged operator's stations are kept", 3, Transitous.parseBikeStations("""{"stations":[${row("new", 3, 25.0)}]}""")!!.size)
    }

    @Test fun `an operator whose feed says its bikes may be left anywhere is left out`() {
        Transitous.learnLeftAnywhere("anywhere", true)
        Transitous.learnLeftAnywhere("stations", false)
        val reply = """{"stations":[${row("anywhere", 4, 500.0)},${row("stations", 4, 500.0, 100)}]}"""
        assertEquals(setOf("stations"), Transitous.parseBikeStations(reply)!!.map { it.key.substringBefore('/') }.toSet())
    }

    @Test fun `the remote skip list drops an operator by id or group`() {
        try {
            Transitous.bikeShareSkip = setOf("Docks")
            assertTrue(Transitous.parseBikeStations("""{"stations":[${row("docks", 4, 500.0)}]}""")!!.isEmpty())
        } finally {
            Transitous.bikeShareSkip = emptySet()
        }
    }

    @Test fun `a changed reply is a failure, not an empty map`() {
        assertNull(Transitous.parseBikeStations("""{"error":"moved"}"""))
        assertNull(Transitous.parseBikeStations("not json"))
        assertEquals(emptyList<Transitous.BikeStation>(), Transitous.parseBikeStations("""{"stations":[]}"""))
    }
}
