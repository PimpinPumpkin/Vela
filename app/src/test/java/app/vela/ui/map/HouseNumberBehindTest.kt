package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Test

/** A tapped house number where the number is written behind the street. */
class HouseNumberBehindTest {
    private val at = LatLng(52.5170, 13.3889)
    private fun pin(number: String, street: String, tail: String, tile: String? = null) = HouseNumberPin.of(
        Place(id = "addr:$number", name = number, location = at), number,
        Place(id = "pin:1", name = street, location = at, address = "$street, $tail"), tile,
    )

    @Test fun `the tapped number takes the place of the neighbor's`() {
        val p = pin("77", "Unter den Linden 79", "10117 Berlin, Germany")
        assertEquals("Unter den Linden 77", p.name)
        assertEquals("Unter den Linden 77, 10117 Berlin, Germany", p.address)
    }

    @Test fun `the map's own road wins over a neighbor around the corner`() {
        val p = pin("5", "Friedrichstra\u00dfe 90", "10117 Berlin", tile = "Dorotheenstra\u00dfe")
        assertEquals("Dorotheenstra\u00dfe 5", p.name)
        assertEquals("Dorotheenstra\u00dfe 5, 10117 Berlin", p.address)
    }

    @Test fun `a number in front stays in front`() =
        assertEquals("1020 F St", pin("1020", "1040 F St", "Davis, CA 95616").name)
}
