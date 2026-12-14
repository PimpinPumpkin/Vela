package app.vela.core.search

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.destinationPoint
import org.junit.Assert.assertEquals
import org.junit.Test

class OpenSearchMergeTest {
    private val munich = LatLng(48.1374, 11.5755)
    private val berlin = LatLng(52.5200, 13.4050)
    private fun near(m: Double, bearing: Double = 90.0) = munich.destinationPoint(m, bearing)
    private fun p(id: String, name: String, at: LatLng, category: String? = null, phone: String? = null) =
        Place(id = id, name = name, location = at, category = category, phone = phone)

    /** Photon's answer for "Berlin" from Munich: the city first, then a street of the same word nearby. */
    private val photonBerlin = listOf(
        p("photon:62422", "Berlin", berlin, "City"),
        p("photon:2", "Berliner Straße", near(9_000.0)),
        p("photon:3", "Berlin", LatLng(44.4687, -71.1851), "Town"),
    )

    /** Vela's own places for "Berlin" around Munich: names and addresses that hold the word. */
    private val ownBerlin = listOf(
        p("overture:a", "Air Berlin Technik", near(1_200.0), "Airport"),
        p("overture:b", "Bäckerei am Berliner Platz", near(3_000.0), "Bakery"),
    )

    @Test fun `the city Photon ranks first leads Vela's partial matches near the view`() {
        val out = OpenSearchMerge.close("Berlin", photonBerlin, ownBerlin, nameLeads = true)
        assertEquals(listOf("photon:62422", "photon:3", "overture:a", "overture:b", "photon:2"), out.map { it.id })
    }

    @Test fun `with the dial off Vela's own places lead as before`() {
        val out = OpenSearchMerge.close("Berlin", photonBerlin, ownBerlin, nameLeads = false)
        assertEquals(listOf("overture:a", "overture:b", "photon:62422", "photon:2", "photon:3"), out.map { it.id })
    }

    @Test fun `Photon's first hit leads even when it is not named as typed`() {
        val photon = listOf(p("photon:hbf", "München Hauptbahnhof", near(500.0), "Station"), p("photon:x", "Hauptbahnhof Nord", near(800.0)))
        val own = listOf(p("overture:a", "Bistro am Hauptbahnhof", near(300.0)))
        val out = OpenSearchMerge.close("München Hbf", photon, own, nameLeads = true)
        assertEquals(listOf("photon:hbf", "overture:a", "photon:x"), out.map { it.id })
    }

    @Test fun `a lead Vela also has takes Vela's row in Photon's place`() {
        val photon = listOf(p("photon:1", "REWE", near(400.0)), p("photon:2", "REWE", near(2_000.0, 0.0)), p("photon:3", "Rewe Getränkemarkt", near(900.0)))
        val own = listOf(
            p("overture:far", "Rewe", near(2_030.0, 0.0), "Supermarket", phone = "+49 89 1"),
            p("overture:other", "REWE To Go", near(100.0)),
            p("overture:near", "REWE", near(420.0), "Supermarket", phone = "+49 89 2"),
        )
        val out = OpenSearchMerge.close("rewe", photon, own, nameLeads = true)
        assertEquals(listOf("overture:near", "overture:far", "overture:other", "photon:3"), out.map { it.id })
    }

    @Test fun `Vela's own places named as typed come before its partial matches`() {
        val photon = listOf(p("photon:1", "Metzgerei Huber", LatLng(47.9, 12.1)))
        val own = listOf(p("overture:a", "Huber Elektro", near(200.0)), p("overture:b", "Metzgerei Huber", near(1_500.0)))
        val out = OpenSearchMerge.close("metzgerei huber", photon, own, nameLeads = true)
        assertEquals(listOf("photon:1", "overture:b", "overture:a"), out.map { it.id })
    }

    @Test fun `an open row that is one of Vela's own is shown once`() {
        val photon = listOf(p("photon:1", "Café Luitpold", near(700.0)), p("photon:2", "Luitpoldpark", near(3_000.0)), p("photon:3", "Cafe Luitpold", near(50_000.0)))
        val own = listOf(p("overture:a", "Cafe Luitpold", near(720.0)), p("overture:b", "Luitpoldpark", near(3_050.0)))
        val out = OpenSearchMerge.close("cafe luitpold", photon, own, nameLeads = true)
        assertEquals(listOf("overture:a", "photon:3", "overture:b"), out.map { it.id })
    }

    @Test fun `no open answer leaves Vela's own places`() {
        assertEquals(listOf("overture:a", "overture:b"), OpenSearchMerge.close("Berlin", emptyList(), ownBerlin, nameLeads = true).map { it.id })
        assertEquals(listOf("photon:62422", "photon:3", "photon:2"), OpenSearchMerge.close("Berlin", photonBerlin, emptyList(), nameLeads = true).map { it.id })
    }
}
