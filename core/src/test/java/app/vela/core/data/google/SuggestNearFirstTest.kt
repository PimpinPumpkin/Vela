package app.vela.core.data.google

import app.vela.core.config.Calibration
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SuggestNearFirstTest {
    private val davis = LatLng(38.5449, -121.7405)
    private val sacramento = LatLng(38.5816, -121.4944)
    private val sf = LatLng(37.7749, -122.4194)
    private val dc = LatLng(38.9072, -77.0369)
    private val radius = SuggestNearFirst.radiusM(20_000.0, Calibration.DEFAULT)

    private fun p(id: String, name: String, at: LatLng, address: String? = null) = Place(id = id, name = name, location = at, address = address)

    private fun order(query: String, rows: List<Place>, at: LatLng = davis) =
        SuggestNearFirst.order(query, rows, at, radius, Calibration.DEFAULT).map { it.id }

    @Test fun `a chain's branch near the view leads the ones Google filled from far away`() {
        // "olive garden" over Davis, which has none: three rows from around the requesting address,
        // then Sacramento's (2026-12-11).
        val rows = listOf(
            p("far1", "Olive Garden Italian Restaurant", dc),
            p("far2", "Olive Garden Italian Restaurant", dc),
            p("far3", "Olive Garden Italian Restaurant", dc),
            p("sac", "Olive Garden Italian Restaurant", sacramento, "Challenge Way, Sacramento, CA"),
        )
        assertEquals(listOf("sac", "far1", "far2", "far3"), order("olive garden", rows))
    }

    @Test fun `the near go by distance, the far keep Google's order, and other names keep their slots`() {
        val rows = listOf(
            p("far1", "Starbucks", dc),
            p("other", "Starry Night Cafe", dc),
            p("near2", "Starbucks", sacramento),
            p("far2", "Starbucks", sf),
            p("near1", "Starbucks Coffee Company", davis),
        )
        assertEquals(listOf("near1", "other", "near2", "far1", "far2"), order("starbucks", rows))
    }

    @Test fun `the branch down the street leads the next town's`() {
        // "starbucks" and "bank of america" from midtown Sacramento (2026-12-27).
        val midtown = LatLng(38.5718, -121.4795)
        val starbucks = listOf(
            p("davis22", "Starbucks", LatLng(38.5500, -121.7330), "Research Blvd, Davis, CA"),
            p("davis19", "Starbucks Coffee Company", LatLng(38.5550, -121.6950), "Mace Boulevard, Davis, CA"),
            p("l", "Starbucks", LatLng(38.5745, -121.4960), "L Street, Sacramento, CA"),
            p("n", "Starbucks Coffee Company", LatLng(38.5725, -121.4880), "N Street, Sacramento, CA"),
        )
        assertEquals(listOf("n", "l", "davis19", "davis22"), order("starbucks", starbucks, at = midtown))
        // A bare name leads three rows that carry a longer one: the same chain, as it is what was typed.
        val bank = listOf(
            p("davis", "Bank of America (with Drive-thru ATM)", davis, "E Street, Davis, CA"),
            p("ten", "Bank of America Financial Center", LatLng(38.6370, -121.5000), "Del Paso Road, Sacramento, CA"),
            p("one", "Bank of America Financial Center", LatLng(38.5650, -121.4700), "Alhambra Boulevard, Sacramento, CA"),
        )
        assertEquals(listOf("one", "ten", "davis"), order("bank of america", bank, at = midtown))
    }

    @Test fun `a branch named for its town is the chain's`() {
        val midtown = LatLng(38.5718, -121.4795)
        val rows = listOf(
            p("davis", "McDonalds South Davis", LatLng(38.5450, -121.7150), "Chiles Road, Davis, CA"),
            p("k", "McDonald's", LatLng(38.5780, -121.4850), "K Street, Sacramento, CA"),
            p("r", "McDonald's", LatLng(38.5950, -121.4950), "Richards Boulevard, Sacramento, CA"),
        )
        assertEquals(listOf("k", "r", "davis"), order("mcdonalds", rows, at = midtown))
        // A town that is not the row's own, and a name with other words, stay where they are.
        val other = listOf(p("x", "McDonald's Davis Theater", LatLng(38.5450, -121.7150), "Main Street, Davis, CA"),
            p("y", "McDonald's Fresno", LatLng(38.5450, -121.7150), "Chiles Road, Davis, CA")) + rows.drop(1)
        assertEquals(listOf("x", "y", "k", "r"), order("mcdonalds", other, at = midtown))
    }

    @Test fun `rows on one site keep Google's order`() {
        val rows = listOf(
            p("far", "CVS", LatLng(38.5620, -121.7665), "West Covell Boulevard, Davis, CA"),
            p("store", "CVS", LatLng(38.5610, -121.7300), "East Covell Boulevard, Davis, CA"),
            p("pharmacy", "CVS Pharmacy", LatLng(38.5609, -121.7302), "East Covell Boulevard, Davis, CA"),
        )
        assertEquals(listOf("store", "pharmacy", "far"), order("cvs", rows))
    }

    @Test fun `a town keeps its place among places of its name`() {
        val rows = listOf(
            p("town", "Davis", sacramento, "CA"),
            p("b", "Davis", LatLng(38.5600, -121.6000), "Mace Boulevard, Davis, CA"),
            p("a", "Davis", davis, "G Street, Davis, CA"),
        )
        assertEquals(listOf("town", "a", "b"), order("davis", rows))
    }

    @Test fun `a far place typed by name stays ahead of a nearer one that shares a word`() {
        val rows = listOf(p("city", "San Francisco", sf, "CA, USA"), p("bakery", "San Francisco Bakery", davis, "G St, Davis, CA"))
        assertEquals(listOf("city", "bakery"), order("san francisco", rows))
        // Two listings of the far name do not pull in a street or a square named for it.
        val plaza = listOf(p("far1", "Starbucks", dc), p("far2", "Starbucks", dc), p("plaza", "Starbucks Plaza", davis))
        assertEquals(listOf("far1", "far2", "plaza"), order("starbucks", plaza))
    }

    @Test fun `a place the query names keeps Google's order`() {
        // Typed from San Francisco: the Davis rows are the ones asked for.
        val rows = listOf(
            p("davis1", "Starbucks", davis, "Research Blvd, Davis, CA"),
            p("davis2", "Starbucks", davis, "Mace Blvd, Davis, CA"),
            p("sf", "Starbucks", sf, "Bay St, San Francisco, CA"),
        )
        assertEquals(listOf("davis1", "davis2", "sf"), order("starbucks davis", rows, at = sf))
        assertEquals(listOf("davis1", "davis2", "sf"), order("starbucks near davis", rows, at = sf))
        // The same rows for the chain alone: the San Francisco branch leads.
        assertEquals(listOf("sf", "davis1", "davis2"), order("starbucks", rows, at = sf))
    }

    @Test fun `nothing moves when every row is far`() {
        val far = listOf(p("a", "Paris", dc), p("b", "Paris", sf))
        assertEquals(listOf("a", "b"), order("paris", far))
    }

    @Test fun `the nearest dial off keeps Google's order among the near`() {
        val near = listOf(p("a", "Olive Garden", sacramento), p("b", "Olive Garden", davis))
        assertEquals(listOf("b", "a"), order("olive garden", near))
        val off = Calibration.DEFAULT.copy(tuning = mapOf("suggestNearest" to 0.0))
        assertEquals(listOf("a", "b"), SuggestNearFirst.order("olive garden", near, davis, radius, off).map { it.id })
        val mixed = listOf(p("far", "Olive Garden", dc)) + near
        assertEquals(listOf("a", "b", "far"), SuggestNearFirst.order("olive garden", mixed, davis, radius, off).map { it.id })
    }

    @Test fun `near is the radius dial, or the window when it is taller`() {
        assertEquals(80_000.0, SuggestNearFirst.radiusM(20_000.0, Calibration.DEFAULT), 0.0)
        assertEquals(300_000.0, SuggestNearFirst.radiusM(300_000.0, Calibration.DEFAULT), 0.0)
        val c = Calibration.DEFAULT.copy(tuning = mapOf("suggestNearKm" to 5.0, "suggestNearSpans" to 9.0))
        assertEquals(10_000.0, SuggestNearFirst.radiusM(1_000.0, c), 0.0)
        assertEquals(500_000.0, SuggestNearFirst.radiusM(100_000.0, c), 0.0)
    }

    @Test fun `the switch`() {
        assertTrue(SuggestNearFirst.on(Calibration.DEFAULT))
        assertFalse(SuggestNearFirst.on(Calibration.DEFAULT.copy(tuning = mapOf("suggestNearFirst" to 0.0))))
    }
}
