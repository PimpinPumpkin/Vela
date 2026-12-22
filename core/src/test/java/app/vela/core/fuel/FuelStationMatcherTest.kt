package app.vela.core.fuel

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.destinationPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FuelStationMatcherTest {
    private val stations = GasBuddyParser.parse(fuelFixture("gb_davis.json"))!!
    private fun st(id: String) = stations.first { it.id == id }

    private fun place(name: String, at: LatLng, address: String? = null) = Place("g:$name", name, at, address = address)

    private fun fake(id: String, name: String, at: LatLng?, address: String? = null) =
        FuelStation(id, name, name, address, at, "US", emptyList())

    @Test fun `hit by name and street with Google's point a few meters off`() {
        val shell = st("12052")
        val p = place("Shell", shell.location!!.destinationPoint(25.0, 90.0), "1010 Olive Dr, Davis, CA 95616")
        assertEquals("12052", FuelStationMatcher.match(p, stations)?.id)
    }

    @Test fun `hit by name and distance when the place has no address`() {
        val shell = st("12053")
        val p = place("Shell", shell.location!!.destinationPoint(30.0, 0.0))
        assertEquals("12053", FuelStationMatcher.match(p, stations)?.id)
    }

    @Test fun `neighbors on one street are told apart by name`() {
        val valero = st("21404")
        val p = place("Valero", valero.location!!, "1935 Anderson Rd, Davis, CA 95616")
        assertEquals("21404", FuelStationMatcher.match(p, stations)?.id)
    }

    @Test fun `generic words in Google's name are ignored`() {
        val arco = st("19605")
        val p = place("ARCO Gas Station", arco.location!!, "705 Russell Blvd, Davis, CA 95616")
        assertEquals("19605", FuelStationMatcher.match(p, stations)?.id)
    }

    @Test fun `too far is no match even when the street number agrees`() {
        val shell = st("12052")
        val p = place("Shell", shell.location!!.destinationPoint(150.0, 180.0), "1010 Olive Dr, Davis, CA 95616")
        assertNull(FuelStationMatcher.match(p, stations))
    }

    @Test fun `just over the cap is out and just under is in`() {
        val s = listOf(fake("a", "Shell", LatLng(38.5, -121.7)))
        assertEquals("a", FuelStationMatcher.match(place("Shell", LatLng(38.5, -121.7).destinationPoint(70.0, 0.0)), s)?.id)
        assertNull(FuelStationMatcher.match(place("Shell", LatLng(38.5, -121.7).destinationPoint(90.0, 0.0)), s))
    }

    @Test fun `a different brand at the same spot is not a match`() {
        val shell = st("12053")
        val p = place("Chevron", shell.location!!, "1944 Anderson Rd, Davis, CA 95616")
        assertNull(FuelStationMatcher.match(p, stations))
    }

    @Test fun `two same-name stations close together without an address are ambiguous`() {
        val at = LatLng(38.5, -121.7)
        val s = listOf(
            fake("a", "Shell", at.destinationPoint(30.0, 0.0)),
            fake("b", "Shell", at.destinationPoint(35.0, 180.0)),
        )
        assertNull(FuelStationMatcher.match(place("Shell", at), s))
    }

    @Test fun `the street number breaks a tie that distance alone cannot`() {
        val at = LatLng(38.5, -121.7)
        val s = listOf(
            fake("a", "Shell", at.destinationPoint(30.0, 0.0), "10 Main St, Exampleton"),
            fake("b", "Shell", at.destinationPoint(35.0, 180.0), "12 Main St, Exampleton"),
        )
        assertEquals("b", FuelStationMatcher.match(place("Shell", at, "12 Main St, Exampleton, CA"), s)?.id)
    }

    @Test fun `a station without coordinates needs the street to match`() {
        val s = listOf(fake("a", "Shell", null, "10 Main St, Exampleton"))
        assertNull(FuelStationMatcher.match(place("Shell", LatLng(38.5, -121.7)), s))
        assertEquals("a", FuelStationMatcher.match(place("Shell", LatLng(38.5, -121.7), "10 Main Street, Exampleton"), s)?.id)
    }

    @Test fun `no stations is no match`() {
        assertNull(FuelStationMatcher.match(place("Shell", LatLng(38.5, -121.7)), emptyList()))
    }
}
