package app.vela.core.placedata

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.PlaceAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** Reserve / Order partners and the menu page out of the Apple and Bing replies Vela already fetches (synthetic Davis fixtures). */
class MenuPartnerLinksTest {
    private val apple = AppleMapsPlaces.parse(Fixtures.text("apple_menu_davis.json"))
    private val doordash = "https://www.doordash.com/store/davis-test-kitchen-1"
    private val opentable = "https://www.opentable.com/restaurant/profile/12345"

    @Test fun `a restaurant gives its order and reservation partners and the menu page`() {
        val k = apple.first { it.name == "Davis Test Kitchen" }
        assertEquals(listOf(PartnerLink(4, doordash), PartnerLink(1, opentable)), k.partnerLinks)
        assertEquals("https://www.yelp.com/menu/davis-test-kitchen-davis?utm_source=apple", k.menuUrl)
    }

    @Test fun `a shop's Order and Services buttons are not restaurant links`() {
        val m = apple.first { it.name == "Davis Test Market" }
        assertEquals(emptyList<PartnerLink>(), m.partnerLinks)
        assertNull(m.menuUrl)
        assertEquals(emptyList<PartnerLink>(), apple.first { it.name == "Davis Test Cafe" }.partnerLinks)
    }

    @Test fun `Bing's Menu and Book buttons are read from the card`() {
        val b = BingPlaceCard.parse(Fixtures.text("bing_menu_davis.html")).single()
        assertEquals("https://www.yelp.com/menu/davis-test-kitchen-davis?adjust_creative=microsoft&utm_source=microsoft", b.menuUrl)
        assertEquals(listOf(PartnerLink(1, "https://www.opentable.com/davis-test-kitchen")), b.partnerLinks)
    }

    @Test fun `partner names come from the host`() {
        assertEquals("DoorDash", PartnerNames.of(doordash))
        assertEquals("Uber Eats", PartnerNames.of("https://www.ubereats.com/ca/store/x"))
        assertEquals("OpenTable", PartnerNames.of(opentable))
        assertEquals("SevenRooms", PartnerNames.of("https://www.sevenrooms.com/explore/x"))
        assertEquals("Toast", PartnerNames.of("https://order.toasttab.com/online/x"))
        assertNull(PartnerNames.of("https://example.com/menu"))
    }

    private fun place(actions: List<PlaceAction> = emptyList(), actionUrl: String? = null, menuUrl: String? = null) =
        Place("p", "Davis Test Kitchen", LatLng(38.5445, -121.7405), actions = actions, actionLabel = actionUrl?.let { "Reserve a table" }, actionUrl = actionUrl, menuUrl = menuUrl)

    private val google = listOf(
        PlaceAction(1, "Reserve a table", "Reserve", "https://www.google.com/maps/reserve/x"),
        PlaceAction(4, "Order online", "Order", "https://www.google.com/searchviewer/42"),
    )
    private val links = listOf(PartnerLink(4, doordash), PartnerLink(1, opentable))

    @Test fun `Google's buttons keep their link and learn the partner`() {
        val p = PlaceFallbackMerge.withPartners(place(google), links)
        assertEquals(listOf("OpenTable", "DoorDash"), p.actions.map { it.provider })
        assertEquals(listOf(opentable, doordash), p.actions.map { it.directUrl })
        assertEquals(google.map { it.url }, p.actions.map { it.url })
    }

    @Test fun `a place Google lists no buttons for gets none from the partners`() {
        // Otherwise a gas station gets an Order online button. Reserve and Order come only from Google's own actions.
        val p = PlaceFallbackMerge.withPartners(place(), links)
        assertEquals(emptyList<PlaceAction>(), p.actions)
    }

    @Test fun `a partner of a kind Google lists no button for adds nothing to the buttons Google has`() {
        val reserveOnly = listOf(google[0])
        val p = PlaceFallbackMerge.withPartners(place(reserveOnly), links)
        assertEquals(listOf(1), p.actions.map { it.kind })
        assertEquals(listOf("OpenTable"), p.actions.map { it.provider })
    }

    @Test fun `the old single action link is not shadowed and running twice changes nothing`() {
        val old = place(actionUrl = "https://www.google.com/maps/reserve/x")
        assertSame(old, PlaceFallbackMerge.withPartners(old, links))
        val once = PlaceFallbackMerge.withPartners(place(google), links)
        assertSame(once, PlaceFallbackMerge.withPartners(once, links))
    }

    @Test fun `the merge fills the menu page only where Google gave none`() {
        val fb = FallbackMerge.merge(Accepted(apple.first { it.name == "Davis Test Kitchen" }, 0.9), null)
        assertEquals("https://www.yelp.com/menu/davis-test-kitchen-davis?utm_source=apple", PlaceFallbackMerge.apply(place(), fb, 0L).menuUrl)
        assertEquals("https://example.com/menu", PlaceFallbackMerge.apply(place(menuUrl = "https://example.com/menu"), fb, 0L).menuUrl)
        assertEquals(0, PlaceFallbackMerge.apply(place(), fb, 0L).actions.size)
    }
}
