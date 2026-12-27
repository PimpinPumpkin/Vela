package app.vela.core.search

import app.vela.core.config.Calibration
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrailingTownTest {
    private val davis = LatLng(38.5449, -121.7405)
    private val sacramento = LatLng(38.5816, -121.4944)
    private val sf = LatLng(37.7749, -122.4194)
    private val london = LatLng(51.5074, -0.1278)
    private var n = 0

    private fun p(name: String, address: String, at: LatLng) = Place(id = "p${n++}", name = name, location = at, address = address)

    /** Page one of "starbucks san francisco" over a Davis window, as Google answered it on
     *  2026-12-11: the Davis branches first, then San Francisco's. */
    private val starbucksPage =
        List(5) { p(if (it % 2 == 0) "Starbucks" else "Starbucks Coffee Company", "${100 + it} Covell Blvd, Davis, CA 95618", davis) } +
            List(15) { p(if (it % 3 == 0) "Starbucks" else "Starbucks Coffee Company", "${400 + it} Bay St, San Francisco, CA 94133", sf) }

    @Test fun `a town after a chain is the town of its results`() {
        val s = TrailingTown.split("starbucks san francisco", starbucksPage)!!
        assertEquals("starbucks", s.what)
        assertEquals("san francisco", s.town)
        assertEquals(15, s.hits.size)
        assertTrue(s.hits.all { it.location == sf })
        // Looked up as the addresses write it, region added.
        assertEquals("San Francisco, CA", s.lookup)
    }

    @Test fun `a chain and words no result places is asked about`() {
        // Page one of "starbucks san francisco" over Davis on 2026-12-27: no branch there.
        val here = starbucksPage.take(5)
        assertNull(TrailingTown.split("starbucks san francisco", here))
        assertTrue(TrailingTown.mayFollowChain("starbucks san francisco", here))
        assertTrue(TrailingTown.mayFollowChain("burger king fresno", List(3) { p("Burger King", "${it} G St, Davis, CA 95616", davis) }))
        // The autocomplete's one branch says what the words are.
        val row = listOf(p("Starbucks", "Van Ness Avenue, San Francisco, CA", sf))
        assertEquals("starbucks", TrailingTown.split("starbucks san francisco", row)!!.what)
        // Words that ask about the chain, the bare name, a kind of place and a named place are not.
        for (q in listOf("starbucks", "starbucks open now", "starbucks coffee", "starbucks near san francisco", "coffee san francisco", "starbucks near the old town hall", "starbucks old town city hall")) {
            assertFalse(q, TrailingTown.mayFollowChain(q, here))
        }
    }

    @Test fun `a town after a kind of place`() {
        val page = listOf(
            p("Pizza Supreme Being", "1325 14th St, Sacramento, CA 95814", sacramento),
            p("Woodstock's Pizza", "238 G St, Davis, CA 95616", davis),
            p("Uncle Vito's Slice of NY", "1501 16th St, Sacramento, CA 95814", sacramento),
        )
        val s = TrailingTown.split("Pizza Sacramento", page)!!
        assertEquals("Pizza", s.what)
        assertEquals("Sacramento", s.town)
        assertEquals(2, s.hits.size)
        assertEquals("Sacramento, CA", s.lookup)
    }

    @Test fun `a town abroad, its postal code beside it`() {
        val page = listOf(p("Pret A Manger", "Great Russell St, London WC1B 3DG, United Kingdom", london))
        assertEquals("london", TrailingTown.split("pret london", page)?.town)
        assertEquals("London, United Kingdom", TrailingTown.split("pret london", page)?.lookup)
    }

    @Test fun `the end of a business's name is not a town`() {
        val inTown = listOf(davis, sacramento, sf)
        fun page(name: String) = inTown.mapIndexed { i, at -> p(name, "${10 + i} Main St, ${listOf("Davis", "Sacramento", "San Francisco")[i]}, CA", at) }
        assertNull(TrailingTown.split("burger king", page("Burger King")))
        assertNull(TrailingTown.split("pizza hut", page("Pizza Hut")))
        assertNull(TrailingTown.split("california pizza kitchen", page("California Pizza Kitchen")))
        assertNull(TrailingTown.split("san francisco soup company", page("San Francisco Soup Company")))
        // A town at the front is the name's, and the last word is no town.
        assertNull(TrailingTown.split("new york pizza", page("New York Pizza")))
    }

    @Test fun `a business named after the town it stands in carries the town in its name`() {
        // "uc davis" from Sacramento: the campus is in Davis, and every result is named for it.
        val page = listOf(
            p("UC Davis Medical Center", "2315 Stockton Blvd, Sacramento, CA 95817", sacramento),
            p("University of California, Davis", "1 Shields Ave, Davis, CA 95616", davis),
            p("UC Davis Health", "4860 Y St, Sacramento, CA 95817", sacramento),
        )
        assertNull(TrailingTown.split("uc davis", page))
        // A chain named for a town, every branch in it.
        val pizzaLondon = List(4) { p("Pizza London", "${it + 1} Oxford St, London W1D 1BS, United Kingdom", london) }
        assertNull(TrailingTown.split("pizza london", pizzaLondon))
    }

    @Test fun `a few names that carry the town do not stop it`() {
        val page = starbucksPage.take(18) + p("Starbucks San Francisco Reserve", "1 Market St, San Francisco, CA 94105", sf) +
            p("San Francisco Coffee", "2 Market St, San Francisco, CA 94105", sf)
        assertEquals("san francisco", TrailingTown.split("starbucks san francisco", page)?.town)
        // At the share dial, they do.
        assertNull(TrailingTown.split("starbucks san francisco", page, TrailingTown.MAX_WORDS, 0.1, 1))
    }

    @Test fun `only the whole town counts, and only after a word`() {
        assertNull(TrailingTown.split("starbucks francisco", starbucksPage))
        assertNull(TrailingTown.split("san francisco", starbucksPage))
        assertNull(TrailingTown.split("starbucks", starbucksPage))
        assertNull(TrailingTown.split("starbucks san francisco", emptyList()))
    }

    @Test fun `a place named with near or in, and an address, are left to their own rules`() {
        assertNull(TrailingTown.split("starbucks near san francisco", starbucksPage))
        assertNull(TrailingTown.split("starbucks in san francisco", starbucksPage))
        val house = listOf(p("1451 W Covell Blvd", "1451 W Covell Blvd, Davis, CA 95616", davis))
        assertNull(TrailingTown.split("1451 w covell blvd davis", house))
    }

    @Test fun `a region's code is not a town`() {
        assertNull(TrailingTown.split("starbucks ca", starbucksPage))
    }

    @Test fun `the words and hits dials`() {
        // One word at most: "san francisco" is two.
        assertNull(TrailingTown.split("starbucks san francisco", starbucksPage, 1, TrailingTown.NAME_SHARE, 1))
        // Sixteen results there needed: only fifteen are.
        assertNull(TrailingTown.split("starbucks san francisco", starbucksPage, 3, TrailingTown.NAME_SHARE, 16))
        assertEquals("san francisco", TrailingTown.split("starbucks san francisco", starbucksPage, 3, TrailingTown.NAME_SHARE, 15)?.town)
    }

    @Test fun `the town of an address`() {
        assertEquals(listOf("san", "francisco"), TrailingTown.townOf("499 Bay St, San Francisco, CA 94133"))
        assertEquals(listOf("london"), TrailingTown.townOf("Great Russell St, London WC1B 3DG, United Kingdom"))
        assertEquals(listOf("sacramento"), TrailingTown.townOf("Challenge Way, Sacramento, CA"))
        assertNull(TrailingTown.townOf("California"))
        assertNull(TrailingTown.townOf(null))
        assertEquals("Davis, CA", TrailingTown.townLine("1649 Research Blvd, Davis, CA 95618"))
        assertEquals("London, United Kingdom", TrailingTown.townLine("Great Russell St, London WC1B 3DG, United Kingdom"))
        assertEquals("Sacramento, CA", TrailingTown.townLine("Challenge Way, Sacramento, CA"))
        assertNull(TrailingTown.townLine("California"))
    }

    @Test fun `dials read from the remote settings and clamp`() {
        val c = Calibration.DEFAULT.copy(tuning = mapOf("trailingTown" to 0.0, "trailingTownWords" to 9.0, "trailingTownNameShare" to -1.0, "trailingTownHits" to 0.0, "trailingTownHereKm" to 500.0, "trailingTownKm" to 1.0))
        assertFalse(TrailingTown.on(c))
        assertEquals(4, TrailingTown.maxWords(c))
        assertEquals(0.0, TrailingTown.nameShare(c), 0.0)
        assertEquals(1, TrailingTown.minHits(c))
        assertEquals(50.0, TrailingTown.hereKm(c), 0.0)
        assertEquals(5.0, TrailingTown.townKm(c), 0.0)
        assertTrue(TrailingTown.on(Calibration.DEFAULT))
        // A share of 0 reads every trailing word as part of a name.
        assertNull(TrailingTown.split("starbucks san francisco", starbucksPage, 3, 0.0, 1))
    }
}
