package app.vela.core.placedata

import app.vela.core.model.AboutItem
import app.vela.core.model.AboutSection
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.PlaceDetails
import app.vela.core.placedata.AboutFeature.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AboutFromSourcesTest {
    private val mulvaneys = Place("mul", "Mulvaney's B&L", LatLng(38.57435, -121.48212), address = "1215 19th St, Sacramento, CA 95811", category = "Restaurant")
    private val burgers = Place("bur", "Burgers and Brew", LatLng(38.54440, -121.74347), address = "403 3rd St, Davis, CA 95616", category = "Restaurant")
    private val now = 1_795_000_000L

    private fun apple(file: String, name: String) = AppleMapsPlaces.parse(Fixtures.text(file)).single().also { assertEquals(name, it.name) }.features
    private fun bing(file: String) = BingPlaceCard.parse(Fixtures.text(file)).first().features
    private fun osmBurgers() = OsmPlaceFeatures.featuresOf(
        "Burgers and Brew",
        kotlinx.serialization.json.Json { ignoreUnknownKeys = true }.decodeFromString<OsmTagsResp>(Fixtures.text("osm_burgers_brew_davis.json")).elements.mapNotNull { it.tags },
    )

    @Test fun `Apple amenities of a restaurant map to Google items`() {
        val f = apple("apple_amenities_mulvaneys.json", "Mulvaney's B&L")
        assertEquals(true, f[TAKEOUT]); assertEquals(true, f[OUTDOOR_SEATING]); assertEquals(true, f[LUNCH])
        assertEquals(true, f[BEER]); assertEquals(true, f[WINE]); assertEquals(true, f[ALCOHOL]); assertEquals(true, f[RESERVATIONS])
        assertEquals(true, f[CREDIT_CARDS]); assertEquals(true, f[NFC]); assertEquals(true, f[WIFI]); assertEquals(true, f[RESTROOM])
        assertEquals(true, f[WHEELCHAIR])
        assertNull("silence is not a no", f[DELIVERY])
    }

    @Test fun `Bing Details card check marks map to offered items and unknown labels are skipped`() {
        val f = bing("bing_details_mulvaneys.html")
        assertEquals(true, f[TAKEOUT]); assertEquals(true, f[DELIVERY]); assertEquals(true, f[OUTDOOR_SEATING])
        assertEquals(true, f[LUNCH]); assertEquals(true, f[DINNER]); assertEquals(true, f[TABLE_SERVICE])
        assertEquals(true, f[VEGETARIAN]); assertEquals(true, f[VEGAN]); assertEquals(true, f[ALCOHOL])
        assertFalse(f.values.any { !it })
    }

    @Test fun `OpenStreetMap yes and no tags give offered and not offered`() {
        val f = osmBurgers()
        assertEquals(false, f[DELIVERY]); assertEquals(true, f[TAKEOUT]); assertEquals(true, f[OUTDOOR_SEATING])
        assertNull(f[WIFI])
        val tags = mapOf("diet:vegan" to "no", "reservation" to "required", "payment:cash" to "only", "internet_access" to "wlan", "wheelchair" to "limited")
        val g = AboutFromSources.fromOsm(tags)
        assertEquals(false, g[VEGAN]); assertEquals(true, g[RESERVATIONS]); assertEquals(true, g[RESERVATIONS_REQUIRED])
        assertEquals(true, g[CASH_ONLY]); assertEquals(true, g[WIFI]); assertNull(g[WHEELCHAIR])
    }

    @Test fun `an OpenStreetMap element with another name contributes nothing`() {
        assertTrue(OsmPlaceFeatures.featuresOf("Burgers and Brew", listOf(mapOf("name" to "Panera Bread", "takeaway" to "yes"))).isEmpty())
    }

    @Test fun `two sources that disagree leave the item out and agreeing ones keep it`() {
        val built = AboutFromSources.build(mapOf(
            "Apple Maps" to apple("apple_amenities_burgers_brew.json", "Burgers and Brew"),
            "Bing" to bing("bing_details_burgers_brew.html"),
            "OpenStreetMap" to osmBurgers(),
        ))
        val service = built.sections.first { it.title == "Service options" }
        assertEquals(listOf("Takeout", "Outdoor seating"), service.items) // delivery: Apple and Bing yes, OSM no
        assertTrue(service.entries.all { it.offered })
    }

    @Test fun `an explicit no from the only source is a not offered mark`() {
        val built = AboutFromSources.build(mapOf("OpenStreetMap" to mapOf(DELIVERY to false, TAKEOUT to true)))
        assertEquals(listOf(AboutItem("Takeout", true), AboutItem("Delivery", false)), built.sections.single().entries)
        assertEquals(listOf("OpenStreetMap"), built.sources)
    }

    @Test fun `groups come in Google's order and an empty group is absent`() {
        val built = AboutFromSources.build(mapOf("Apple Maps" to mapOf(CREDIT_CARDS to true, LUNCH to true, DELIVERY to true, BEER to true, RESTROOM to true, WHEELCHAIR to true)))
        assertEquals(listOf("Service options", "Accessibility", "Offerings", "Dining options", "Amenities", "Payments"), built.sections.map { it.title })
        assertTrue(AboutFromSources.build(emptyMap()).sections.isEmpty())
    }

    @Test fun `the source line names the sources that contributed`() {
        assertEquals("Apple Maps and OpenStreetMap", AboutFromSources.sourceLine(listOf("Apple Maps", "OpenStreetMap")))
        assertEquals("Apple Maps, Bing and OpenStreetMap", AboutFromSources.sourceLine(listOf("Apple Maps", "Bing", "OpenStreetMap")))
        val built = AboutFromSources.build(mapOf("Apple Maps" to mapOf(DELIVERY to true), "OpenStreetMap" to mapOf(DELIVERY to false, TAKEOUT to true)))
        assertEquals(listOf("OpenStreetMap"), built.sources) // Apple's delivery was contradicted and dropped
    }

    private fun details(about: List<AboutSection>) = FallbackDetails(
        confidence = mapOf(PlaceDataSource.APPLE to 1.0),
        features = mapOf("Apple Maps" to mapOf(TAKEOUT to true, DELIVERY to false, LUNCH to true, WHEELCHAIR to true), "OpenStreetMap" to mapOf(OUTDOOR_SEATING to true)),
    )

    private val accessOnly = listOf(AboutSection("Accessibility", listOf("Assistive hearing loop"), listOf(AboutItem("Assistive hearing loop"))))
    private val googleFull = listOf(AboutSection("Service options", listOf("Dine-in"), listOf(AboutItem("Dine-in"))))

    @Test fun `a place whose Google about has only Accessibility gets filled groups and a source`() {
        val p = PlaceFallbackMerge.apply(mulvaneys.copy(about = accessOnly), details(accessOnly), now)
        assertEquals(listOf("Service options", "Accessibility", "Dining options"), p.about.map { it.title })
        assertEquals(listOf(AboutItem("Takeout"), AboutItem("Delivery", false), AboutItem("Outdoor seating")), p.about[0].entries)
        assertEquals("Assistive hearing loop", p.about[1].items.single()) // Google's accessibility group wins
        assertEquals("Apple Maps and OpenStreetMap", p.fallbackSources["about"])
        assertEquals(p, PlaceFallbackMerge.apply(p, details(accessOnly), now)) // idempotent
    }

    @Test fun `a place with no about at all is filled and keeps the source accessibility group`() {
        val p = PlaceFallbackMerge.apply(burgers, details(emptyList()), now)
        assertEquals("Wheelchair-accessible entrance", p.about.first { it.title == "Accessibility" }.items.single())
    }

    @Test fun `Google's full groups are never replaced`() {
        val g = mulvaneys.copy(about = googleFull)
        val p = PlaceFallbackMerge.apply(g, details(googleFull), now)
        assertEquals(googleFull, p.about)
        assertNull(p.fallbackSources["about"])
    }

    @Test fun `Google's full groups arriving later replace the filled ones`() {
        val filled = PlaceFallbackMerge.apply(mulvaneys.copy(about = accessOnly), details(accessOnly), now)
        val reclaimed = PlaceFallbackMerge.reclaim(filled, PlaceDetails(about = googleFull))
        assertTrue(reclaimed.about.isEmpty())
        assertNull(reclaimed.fallbackSources["about"])
        // Accessibility only from Google: the filled groups stay.
        assertEquals(filled, PlaceFallbackMerge.reclaim(filled, PlaceDetails(about = accessOnly)))
    }

    @Test fun `features alone make the details non empty`() {
        assertFalse(FallbackDetails(features = mapOf("OpenStreetMap" to mapOf(DELIVERY to true))).isEmpty)
        assertTrue(FallbackDetails().isEmpty)
    }
}
