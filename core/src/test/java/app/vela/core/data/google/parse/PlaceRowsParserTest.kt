package app.vela.core.data.google.parse

import app.vela.core.data.google.at
import app.vela.core.data.google.str
import app.vela.core.model.CustomerParking
import app.vela.core.model.PlaceRows
import app.vela.core.model.PlaceRowsStore
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Overview's rows, from real place records cut to the slots they are read from. */
class PlaceRowsParserTest {
    private fun node(name: String) = Json.parseToJsonElement(javaClass.getResource("/google/rows/$name.json")!!.readText())
    private fun rows(name: String) = PlaceRowsParser.read(node(name))

    @Test fun `a restaurant has its booking page and no local address`() {
        val r = rows("burger")
        assertEquals("https://fooddiscoveryapp.com/davis/burgers-and-brew", r.tableUrl)
        assertEquals("US", r.country)
        assertNull(r.localAddress)
        assertNull(r.parking) // only the wheelchair spaces are named
    }

    @Test fun `a ramen shop in Tokyo has its address in Japanese`() {
        val r = rows("ichiran")
        assertEquals("JP", r.country)
        assertTrue(r.localAddress!!.startsWith("\u3012150-0041 \u6771\u4eac\u90fd"))
        assertEquals("LGBTQ+ friendly", r.lgbtqFriendly)
        assertNull(r.tableUrl)
    }

    @Test fun `a hotel has the amenities it offers and the hotels near it`() {
        val r = rows("hyatt")
        assertTrue(listOf(21, 10, 22, 2).all { id -> r.amenities.any { it.first == id } })
        assertTrue(r.amenities.none { it.second == "Airport shuttle" }) // named, not offered
        val h = r.similarHotels.first()
        assertEquals("Hilton Garden Inn Davis Downtown", h.name)
        assertEquals("0x808529abe75abc19:0x701b499989ff9715", h.featureId)
        assertEquals(3.5, h.rating!!, 0.0)
        assertEquals(355, h.reviewCount)
        assertEquals("CA$137", h.price)
        assertEquals("Relaxed hotel with dining, a bar & a gym", h.line)
        assertTrue(h.photoUrl!!.endsWith("=w500-h270-k-no"))
    }

    @Test fun `parking of the place itself`() {
        assertEquals(CustomerParking(free = true), rows("sutter").parking)
    }

    @Test fun `a poorer reply takes nothing away`() {
        val node = node("coop")
        val fid = node.at(10).str()!!
        PlaceRowsParser.learn(listOf(JsonArray(listOf(JsonNull, node))), emptyMap())
        PlaceRowsStore.learn(fid, PlaceRows(country = "US"))
        assertEquals("LGBTQ+ friendly", PlaceRowsStore.of(fid.uppercase())?.lgbtqFriendly)
    }
}
