package app.vela.core.timeline

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.SavedPlace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Offline visit naming: saved > recents > pack POIs, ties to past visits, override wins. */
class TimelineMatchTest {
    private val center = LatLng(38.5449, -121.7405)
    private val dwellMs = 20 * 60_000L
    private val accM = 10.0

    /** [meters] north of the visit center (1e-5 deg lat ~= 1.11 m). */
    private fun north(meters: Double) = LatLng(center.lat + meters / 111_195.0, center.lng)

    private fun saved(id: String, name: String, at: LatLng) = SavedPlace(id, name, at.lat, at.lng)

    private fun pack(id: String, name: String, at: LatLng) =
        Place(id = id, name = name, location = at, category = "Cafe")

    @Test fun `a saved place within its radius wins over a nearer pack poi`() {
        val m = TimelineMatch.match(
            center, dwellMs, accM,
            saved = listOf(saved("saved:home", "Home", north(100.0))),
            packs = listOf(pack("osm:cafe", "Cafe", north(20.0))),
        )!!
        assertEquals("saved:home", m.placeRef)
        assertEquals("Home", m.label)
        assertEquals(MatchSource.SAVED, m.source)
    }

    @Test fun `a saved place outside its radius loses to a pack poi in range`() {
        val m = TimelineMatch.match(
            center, dwellMs, accM,
            saved = listOf(saved("saved:home", "Home", north(150.0))),
            packs = listOf(pack("osm:cafe", "Cafe", north(20.0))),
        )!!
        assertEquals("osm:cafe", m.placeRef)
        assertEquals(MatchSource.PACK, m.source)
    }

    @Test fun `a recent beats a nearer pack poi`() {
        val m = TimelineMatch.match(
            center, dwellMs, accM,
            recents = listOf(saved("recent:bakery", "Bakery", north(50.0))),
            packs = listOf(pack("osm:cafe", "Cafe", north(10.0))),
        )!!
        assertEquals("recent:bakery", m.placeRef)
        assertEquals(MatchSource.RECENT, m.source)
    }

    @Test fun `equidistant candidates break toward more past visits`() {
        val at = LatLng(center.lat + 50.0 / 111_195.0, center.lng)
        val m = TimelineMatch.match(
            center, dwellMs, accM,
            packs = listOf(pack("osm:a", "Shop A", at), pack("osm:b", "Shop B", at)),
            visitCounts = mapOf("osm:a" to 1, "osm:b" to 6),
        )!!
        assertEquals("osm:b", m.placeRef)
    }

    @Test fun `no candidate leaves the visit unnamed with rounded coordinates`() {
        assertNull(TimelineMatch.match(center, dwellMs, accM))
        assertEquals("38.5449, -121.7406", TimelineMatch.displayFallback(38.54491234, -121.74056789))
    }

    @Test fun `a longer dwell and worse accuracy widen the radius and nearness raises confidence`() {
        val short = TimelineMatch.matchRadius(80.0, 5 * 60_000L, 10.0)
        val long = TimelineMatch.matchRadius(80.0, 90 * 60_000L, 40.0)
        assertTrue(long > short)
        val near = TimelineMatch.confidence(MatchSource.PACK, 10.0, 90.0)
        val far = TimelineMatch.confidence(MatchSource.PACK, 80.0, 90.0)
        assertTrue(near > far)
        assertTrue(near in 0.0..1.0 && far in 0.0..1.0)
    }

    @Test fun `a user override survives re-matches and re-reads`() {        val day = LocalDate.of(1970, 1, 1)
        val points = (0..10 step 2).map { m -> TimelinePoint(m * 60_000L, center.lat, center.lng, accM) }
        val db = TimelineDbMemory()
        val visit = db.syncDay(day, points).visits.single()
        val dwell = visit.endMs - visit.startMs

        // The matcher fills the detected columns.
        val m = TimelineMatch.match(
            LatLng(visit.lat, visit.lng), dwell, accM,
            saved = listOf(saved("saved:home", "Home", north(30.0))),
        )!!
        db.setVisitMatch(visit.id, m.placeRef, m.label)
        assertEquals("Home", db.day(day).visits.single().effectiveLabel())

        // The user's rename wins, and a later re-match only rewrites the detected columns.
        db.setVisitLabel(visit.id, "My place")
        db.setVisitMatch(visit.id, "osm:cafe", "Cafe")
        val row = db.visit(visit.id)!!
        assertEquals("My place", db.day(day).visits.single().effectiveLabel())
        assertEquals("Cafe", row.label)
        assertEquals("osm:cafe", row.placeRef)

        // Re-reading the same fixes keeps both the detected name and the rename.
        db.syncDay(day, points)
        val kept = db.visit(visit.id)!!
        assertEquals("Cafe", kept.label)
        assertEquals("osm:cafe", kept.placeRef)
        assertEquals("My place", kept.effectiveLabel())
    }

    private fun stored(
        day: String,
        startMin: Long,
        endMin: Long,
        lat: Double,
        lng: Double,
        placeRef: String? = null,
        label: String? = null,
        labelOverride: String? = null,
    ) = StoredVisit(
        "$day/V${startMin * 60_000}-${endMin * 60_000}", day,
        startMin * 60_000, endMin * 60_000, lat, lng,
        placeRef, label, labelOverride, null, null, false,
    )

    @Test fun `visits within 100 m across days form one cluster and farther ones split`() {
        val shop = stored("1970-01-01", 0, 60, 38.5449, -121.7405, "saved:shop", "Shop")
        // About 50 m north of the shop: same cluster on another day.
        val again = stored("1970-01-02", 0, 60, 38.5449 + 50.0 / 111_195.0, -121.7405, "saved:shop", "Shop")
        // Across town: its own cluster.
        val far = stored("1970-01-02", 120, 180, 38.5195, -121.7150, "saved:park", "Park")
        val clusters = TimelineMatch.clusterVisits(listOf(shop, again, far))
        assertEquals(2, clusters.size)
        assertEquals(2, clusters[0].visitCount)
        assertEquals("Shop", clusters[0].label)
        assertEquals("saved:shop", clusters[0].placeRef)
        assertEquals(1, clusters[1].visitCount)
    }

    @Test fun `clusters rank by visit count and a rename wins the cluster label`() {
        val mall = stored("1970-01-01", 0, 60, 38.5449, -121.7405, "saved:mall", "Mall")
        val renamed = stored("1970-01-02", 120, 180, 38.5449, -121.7405, "saved:mall", "Mall", "Our mall")
        val cafe = stored("1970-01-01", 120, 180, 38.5195, -121.7150, "saved:cafe", "Cafe")
        val clusters = TimelineMatch.clusterVisits(listOf(cafe, mall, renamed))
        assertEquals(2, clusters[0].visitCount)
        assertEquals("Our mall", clusters[0].label)
        assertEquals(1, clusters[1].visitCount)
    }

    @Test fun `category names fold into google buckets and parking is not a park`() {
        assertEquals(TimelineMatch.PlaceCategory.SHOPPING, TimelineMatch.categoryOf(null, "Lakeshore Grocery"))
        assertEquals(TimelineMatch.PlaceCategory.SHOPPING, TimelineMatch.categoryOf("Shopping mall", null))
        assertEquals(TimelineMatch.PlaceCategory.FOOD_DRINK, TimelineMatch.categoryOf("Cafe", null))
        assertEquals(TimelineMatch.PlaceCategory.FOOD_DRINK, TimelineMatch.categoryOf(null, "Sports bar"))
        assertEquals(TimelineMatch.PlaceCategory.HOTELS, TimelineMatch.categoryOf(null, "Grand Hotel"))
        assertEquals(TimelineMatch.PlaceCategory.HOTELS, TimelineMatch.categoryOf(null, "Bed and breakfast"))
        assertEquals(TimelineMatch.PlaceCategory.CULTURE, TimelineMatch.categoryOf(null, "City Museum"))
        assertEquals(TimelineMatch.PlaceCategory.CULTURE, TimelineMatch.categoryOf(null, "PVR Cinema"))
        assertEquals(TimelineMatch.PlaceCategory.ATTRACTIONS, TimelineMatch.categoryOf(null, "Central Park"))
        assertEquals(TimelineMatch.PlaceCategory.SPORTS, TimelineMatch.categoryOf(null, "Fitness Gym"))
        assertEquals(TimelineMatch.PlaceCategory.OTHER, TimelineMatch.categoryOf(null, "Parking lot"))
        assertEquals(TimelineMatch.PlaceCategory.OTHER, TimelineMatch.categoryOf(null, null))
        assertEquals(TimelineMatch.PlaceCategory.OTHER, TimelineMatch.categoryOf(null, "  "))
    }

    @Test fun `an explicit category wins over the label fold and groups count places`() {
        val shop = stored("1970-01-01", 0, 60, 38.5449, -121.7405, "saved:shop", "Shop")
        val cafe = stored("1970-01-01", 120, 180, 38.5195, -121.7150, "saved:cafe", "Cafe")
        val clusters = TimelineMatch.clusterVisits(listOf(shop, cafe))
        val groups = TimelineMatch.groupByCategory(clusters, mapOf("saved:shop" to "Clothing store"))
        assertEquals(2, groups.size)
        assertEquals(TimelineMatch.PlaceCategory.SHOPPING, groups[0].category)
        assertEquals(TimelineMatch.PlaceCategory.FOOD_DRINK, groups[1].category)
        assertEquals(1, groups[0].clusters.size)
        // Without the map the "Shop" label still folds to shopping.
        val plain = TimelineMatch.groupByCategory(clusters)
        assertEquals(TimelineMatch.PlaceCategory.SHOPPING, plain[0].category)
    }

    @Test fun `localities group cities and unknown ones keep recency order`() {
        val a = stored("1970-01-01", 0, 60, 38.5449, -121.7405, "saved:a", "Shop A")
        val b = stored("1970-01-02", 120, 180, 38.5195, -121.7150, "saved:b", "Shop B")
        val clusters = TimelineMatch.clusterVisits(listOf(a, b))
        val named = TimelineMatch.groupByLocality(clusters) { at ->
            if (at.lat > 38.53) "Davis" else "Sacramento"
        }
        assertEquals(2, named.size)
        assertEquals("Sacramento", named[0].name)
        assertEquals("Davis", named[1].name)
        val flat = TimelineMatch.groupByLocality(clusters)
        assertEquals(1, flat.size)
        assertEquals(null, flat[0].name)
        assertEquals(2, flat[0].clusters.size)
        assertTrue(flat[0].clusters[0].lastVisitMs >= flat[0].clusters[1].lastVisitMs)
    }

    @Test fun `visit counts sum timeline visits by place id`() {
        val v1 = stored("1970-01-01", 0, 60, 38.5449, -121.7405, "saved:shop", "Shop")
        val v2 = stored("1970-01-02", 0, 60, 38.5449, -121.7405, "saved:shop", "Shop")
        val v3 = stored("1970-01-01", 120, 180, 38.5195, -121.7150, null, null)
        val counts = TimelineMatch.visitCounts(TimelineMatch.clusterVisits(listOf(v1, v2, v3)))
        assertEquals(2, counts["saved:shop"])
        assertEquals(1, counts.size)
    }
}
