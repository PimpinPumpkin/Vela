package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** One look per kind of place, whichever source the place comes from, and which places are pinned first. */
class PlacePinsTest {
    private fun look(category: String?, type: String? = null, name: String? = null) =
        PlacePins.lookFor(category, type?.let { "SearchResult.TYPE_$it" }, PoiIcons.groupFor(name, category, type?.let { "SearchResult.TYPE_$it" }))

    @Test fun `a kind has its own look and keeps its group`() {
        for ((category, look, kind) in listOf(
            Triple("Coffee shop", "cafe", "food"), Triple("Pub", "bar", "food"), Triple("Pizza restaurant", "food", "food"),
            Triple("Supermarket", "cart", "shop"), Triple("Bank", "bank", "civic"), Triple("Movie theater", "film", "culture"),
            Triple("Museum", "museum", "culture"), Triple("Golf course", "golf", "sport"), Triple("Church", "church", "civic"),
            Triple("Pharmacy", "pharmacy", "health"), Triple("Electric vehicle charging station", "ev", "fuel"),
        )) {
            assertEquals(category, look, look(category))
            assertEquals(category, kind, PlacePins.kindOf(look))
        }
        assertEquals("a food bank is no bank", "food", look("Food bank"))
    }

    @Test fun `the red H is a hospital's alone`() {
        assertEquals("health", look("Hospital"))
        for (c in listOf("Dentist", "Medical clinic", "Sports medicine physician")) assertEquals(c, "doctor", look(c))
    }

    @Test fun `the type gives the look in any language and never crosses its group`() {
        assertEquals("cafe", look("Caff\u00e8", "COFFEE"))
        assertEquals("bank", look("Banca", "BANKING"))
        assertEquals("pharmacy", look("Farmacia", "PHARMACY"))
        assertEquals("fuel", look("Gas station", "CONVENIENCE_STORE"))
    }

    @Test fun `offices and schools leave no dot, places to go to do`() {
        for (l in listOf("food", "cafe", "bar", "shop", "cart", "lodging", "fuel", "park", "museum", "bank", "ev", "parking")) assertTrue(l, PlacePins.hasDot(l))
        for (l in listOf("default", "edu", "civic", "church", "health", "doctor", "transit")) assertFalse(l, PlacePins.hasDot(l))
        val json = PlacePins.dotImageJson()
        assertTrue(""""vela-poi-bank","vela-dot-bank"""" in json)
        assertFalse("vela-dot-church" in json)
        assertTrue("an open place's look comes from its class", """"Coffee shop"""" in json)
    }

    @Test fun `no category or basemap class has two looks`() {
        val names = Regex("\\[((?:\"[^\"]+\",?)+)\\],\"vela-poi-").findAll(PlacePins.imageJson()).flatMap { it.groupValues[1].split(',') }.toList()
        assertEquals(names.size, names.toSet().size)
        val classes = PlacePins.basemapClasses(mapOf("food" to listOf("restaurant", "cafe", "bar"), "civic" to listOf("bank", "post"))).values.flatten()
        assertEquals(classes.size, classes.toSet().size)
        assertTrue(classes.containsAll(listOf("restaurant", "cafe", "post")))
    }

    @Test fun `landmarks and hotels are pinned before chains and clinics`() {
        fun band(p: Double, landmark: Boolean, group: String, cls: String, origin: String = "overture") = PlacePins.band(p, landmark, group, cls, origin)
        assertEquals(0, band(8.3, true, "culture", "Landmark and historical building"))
        assertEquals(0, band(6.7, false, "lodging", "Hotel"))
        assertEquals(1, band(8.1, false, "food", "Restaurant"))
        assertEquals(2, band(6.6, false, "health", "Pharmacy"))
        assertEquals("a practice listed as a hospital", 2, band(7.0, true, "health", "Hospital"))
        assertEquals("a mapped hospital", 0, band(7.0, true, "health", "Hospital", "osm"))
        assertEquals(2, band(3.0, false, "food", "Restaurant"))
    }
}
