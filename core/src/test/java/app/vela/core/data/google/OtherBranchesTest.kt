package app.vela.core.data.google

import app.vela.core.data.google.parse.SearchParser
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OtherBranchesTest {
    private val focus = Place(id = "g:1", name = "Acme Curry", location = LatLng(38.5449, -121.7405), featureId = "0x1:0x1")
    private fun p(name: String, lat: Double, lng: Double, fid: String) = Place(id = "g:$fid", name = name, location = LatLng(lat, lng), featureId = fid)

    @Test fun `same-name entries in People also search for become results`() {
        val also = listOf(
            p("Acme Curry", 38.5600, -121.7600, "0x2:0x2"),
            p("Acme Curry Restaurant & Banquet Hall", 38.5300, -121.7000, "0x3:0x3"),
            p("Some Other Indian Place", 38.5500, -121.7500, "0x4:0x4"),
            p("Acme Curry", 38.5449, -121.7405, "0x1:0x1"), // the focused one itself
        )
        val got = SearchParser.otherBranches("acme curry", also, focus)
        assertEquals(listOf("Acme Curry", "Acme Curry Restaurant & Banquet Hall"), got.map { it.name })
    }

    @Test fun `a short or unrelated query adds nothing`() {
        val also = listOf(p("Acme Curry", 38.56, -121.76, "0x2:0x2"))
        assertEquals(0, SearchParser.otherBranches("ac", also, focus).size)
        assertEquals(0, SearchParser.otherBranches("pizza", listOf(p("Other Grill", 38.56, -121.76, "0x4:0x4")), focus).size)
    }

    private fun node(name: String, lat: Double, lng: Double, extra: String = ""): String {
        val cells = MutableList(100) { "null" }
        // A business carries its category ([13][0]); without one the reply reads as an area.
        cells[9] = "[null,null,$lat,$lng]"; cells[11] = "\"$name\""; cells[13] = "[\"Indian restaurant\"]"
        if (extra.isNotEmpty()) cells[99] = extra
        return cells.joinToString(",", "[", "]")
    }
    private fun root(focus: String) = Json.parseToJsonElement("[[null,[[" + List(14) { "null" }.joinToString(",") + ",$focus]]]]")

    @Test fun `a focused reply reads the branches out of its related block`() {
        val related = "[[[\"People also search for\",[[\"0x2:0x2\",${node("Acme Curry", 38.56, -121.76)}],[\"0x3:0x3\",${node("Other Place", 38.55, -121.75)}]]]]]"
        val r = SearchParser.parse("acme curry", root(node("Acme Curry", 38.5449, -121.7405, related)))
        assertEquals(2, r.places.size)
        assertFalse(r.strippedFocus)
    }

    @Test fun `a focused reply says so and names its focus`() {
        val r = SearchParser.parse("acme curry", root(node("Acme Curry", 38.5449, -121.7405)))
        assertTrue(r.focusedSingle)
        assertEquals("Acme Curry", r.focus?.name)
        assertTrue(r.strippedFocus)
    }

    @Test fun `branch names are matched both ways and unrelated places are not`() {
        val focus = Place(id = "g:1", name = "Mikuni", location = LatLng(38.5449, -121.7405))
        fun named(n: String) = Place(id = "x", name = n, location = LatLng(38.6, -121.5))
        assertTrue(SearchParser.isBranch("mikuni japanese restaurant", focus, named("Mikuni")))
        assertTrue(SearchParser.isBranch("acme curry", focus, named("Acme Curry Restaurant & Banquet Hall")))
        assertFalse(SearchParser.isBranch("mikuni japanese restaurant", focus, named("Yuchan Shokudo")))
        assertFalse(SearchParser.isBranch("mikuni japanese restaurant", focus, named("Sushi")))
    }

    @Test fun `the same branch from two sources is one row and keeps its address`() {
        val bare = Place(id = "a", name = "Acme Curry", location = LatLng(38.5600, -121.7600), featureId = "0x0:0x9")
        val full = Place(id = "b", name = "Acme Curry", location = LatLng(38.56002, -121.76001), featureId = "0x5:0x9", address = "1 Main St")
        val other = Place(id = "c", name = "Acme Curry", location = LatLng(38.50, -121.70), address = "9 Elm St")
        val got = SearchParser.mergeBranches(listOf(focus, bare, full, other))
        assertEquals(listOf("g:1", "b", "c"), got.map { it.id })
    }

    // Issue #1030: Google can focus a branch far from the searched window.
    private val davis = LatLng(38.5449, -121.7405)
    private val sacramento = LatLng(38.5816, -121.4944)   // about 22 km from Davis
    private val sanFrancisco = LatLng(37.7749, -122.4194) // about 105 km from Davis
    private val losAngeles = LatLng(34.0522, -118.2437)   // about 580 km from Davis
    private val branchSpan = 30_000.0

    @Test fun `branches are asked around a focus inside the searched window`() {
        assertEquals(sacramento, SearchParser.branchCenter(sacramento, davis, 60_000.0, branchSpan))
    }

    @Test fun `branches are asked around the user when the focus is far away`() {
        assertEquals(davis, SearchParser.branchCenter(losAngeles, davis, 20_000.0, branchSpan))
        assertEquals(davis, SearchParser.branchCenter(sanFrancisco, davis, null, branchSpan))
    }

    @Test fun `a small view still counts a focus within half the branch window as inside`() {
        val near = LatLng(38.6349, -121.7405) // 10 km north of Davis
        assertEquals(near, SearchParser.branchCenter(near, davis, 5_000.0, branchSpan))
        assertEquals(near, SearchParser.branchCenter(near, davis, null, branchSpan))
    }

    @Test fun `the branch list puts near branches before a far focus`() {
        val far = Place(id = "la", name = "Acme Curry", location = losAngeles, distanceMeters = 0.0)
        val sac = Place(id = "sac", name = "Acme Curry", location = sacramento, distanceMeters = 0.0)
        val home = Place(id = "davis", name = "Acme Curry", location = davis)
        val got = SearchParser.rankNearest(listOf(far, sac, home), davis)
        assertEquals(listOf("davis", "sac", "la"), got.map { it.id })
        assertTrue(got.last().distanceMeters!! > 500_000.0)
    }

    @Test fun `branches at one spot rank by reviews`() {
        val small = Place(id = "small", name = "Acme Curry Express", location = davis, reviewCount = 4)
        val big = Place(id = "big", name = "Acme Curry", location = LatLng(38.5450, -121.7405), reviewCount = 900)
        assertEquals(listOf("big", "small"), SearchParser.rankNearest(listOf(small, big), davis).map { it.id })
    }

    @Test fun `a far focus with no near branch is kept`() {
        val far = Place(id = "la", name = "Acme Curry", location = losAngeles)
        assertEquals(listOf("la"), SearchParser.rankNearest(listOf(far), davis).map { it.id })
    }

    @Test fun `a city answer keeps its related block out of the results`() {
        val related = "[[[\"People also search for\",[[\"0x2:0x2\",${node("Acme Bakery", 38.56, -121.76)}]]]]]"
        val cells = MutableList(100) { "null" }
        cells[9] = "[null,null,38.5449,-121.7405]"; cells[11] = "\"Acme\""; cells[39] = "\"California\""; cells[99] = related
        val r = SearchParser.parse("acme", root(cells.joinToString(",", "[", "]")))
        assertEquals(listOf("Acme"), r.places.map { it.name })
    }

    @Test fun `Google's pick leads unless a branch of its exact name is near the user`() {
        val reach = SearchParser.searchReach(20_000.0, branchSpan)
        val far = Place(id = "bos", name = "Acme Oyster", location = losAngeles, featureId = "0x9:0x9")
        val local = Place(id = "atl", name = "Acme Oyster Bar & Grill", location = davis)
        val ranked = SearchParser.rankNearest(listOf(far, local), davis)
        assertFalse(SearchParser.hasBranchNear(far, ranked, davis, reach))
        assertEquals(listOf("bos", "atl"), SearchParser.focusFirst(far, ranked).map { it.id })
        // A chain's branch 10 km from the user is near; a second entry of the same name beside the
        // far focus (a landmark listed twice) is not.
        assertTrue(SearchParser.hasBranchNear(far, listOf(local, Place(id = "n", name = "Acme Oyster", location = LatLng(38.6349, -121.7405)), far), davis, reach))
        val twin = Place(id = "twin", name = "ACME OYSTER", location = LatLng(34.0600, -118.2437))
        assertFalse(SearchParser.hasBranchNear(far, listOf(twin, far), davis, reach))
    }
}
