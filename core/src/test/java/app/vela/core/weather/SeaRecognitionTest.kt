package app.vela.core.weather

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** An outdoor bath and a beach-named district are recognized; and one unit system in a row. */
class SeaRecognitionTest {
    private fun place(name: String, category: String?) =
        Place(id = "p", name = name, location = LatLng(46.21, 6.15), category = category)

    @Test fun outdoorBathOnALakeIsAShorePlace() {
        // Bains des Paquis (Lake Geneva): Google's category is "Outdoor bath"; the lake model decides.
        assertEquals(SeaPolicy.Kind.SHORE, SeaPolicy.kind(place("Bains des Pâquis", "Outdoor bath")))
        assertEquals(SeaPolicy.Kind.SHORE, SeaPolicy.kind(place("X", "Open-air bath")))
    }

    @Test fun aBeachNamedDistrictCountsOnlyWithWaterBesideIt() {
        // South Beach (Miami) has no category: the name alone never counts, it makes the map's water decide.
        assertEquals(SeaPolicy.Kind.NONE, SeaPolicy.kind(place("South Beach", null)))
        org.junit.Assert.assertTrue(SeaPolicy.nameCandidate(place("South Beach", null)))
        org.junit.Assert.assertFalse(SeaPolicy.nameCandidate(place("Brickell", null)))
        // A business named Beach stays out.
        assertEquals(SeaPolicy.Kind.NONE, SeaPolicy.kind(place("Beach House", "Restaurant")))
    }

    @Test fun everyValueInOneRowFollowsOneUnitSetting() {
        // Wave height, wind speed and offshore distance all flip together with the setting.
        assertEquals("1.0 m", SeaPolicy.waveLabel(1.0, false)); assertEquals("3.3 ft", SeaPolicy.waveLabel(1.0, true))
        assertEquals("16 km/h", SeaWind.speed(16.0, false)); assertEquals("10 mph", SeaWind.speed(16.0, true))
        assertEquals("11 km", SeaRowText.offshore(0.0, 0.0, 0.0, 0.1, false)); assertEquals("7 mi", SeaRowText.offshore(0.0, 0.0, 0.0, 0.1, true))
        assertTrue(SeaRowText.todayRange(26.6, 26.9, true).second == null)   // "Today 80°F", never "80° to 80°"
    }

    @Test fun rowFollowsTheplaceOwnTypeNeverNearnessToTheSea() {
        // Rule: only a place whose own type is waterside (beach, marina, pier, harbor, lake, bay, surf or swim spot, waterfront park)
        // gets the row; distance to the sea is never an input (SeaPolicy.kind takes no distance).
        val coast = LatLng(25.1972, 55.2744)   // a tower a few hundred meters from the water
        fun at(name: String, category: String?) = Place(id = "p", name = name, location = coast, category = category)
        assertEquals(SeaPolicy.Kind.NONE, SeaPolicy.kind(at("Burj Khalifa", "Skyscraper")))
        assertEquals(SeaPolicy.Kind.NONE, SeaPolicy.kind(at("Burj Khalifa", "Tourist attraction")))
        assertEquals(SeaPolicy.Kind.NONE, SeaPolicy.kind(at("Observation tower", "Observation deck")))
        assertEquals(SeaPolicy.Kind.NONE, SeaPolicy.kind(at("Beach Road Hotel", "Hotel")))
        assertEquals(SeaPolicy.Kind.NONE, SeaPolicy.kind(at("Beachfront Cafe", "Cafe")))
        assertEquals(SeaPolicy.Kind.WATER, SeaPolicy.kind(at("Jumeirah Open Beach", "Beach")))
        for (c in listOf("Marina", "Pier", "Harbor", "Lake", "Bay", "Waterfront park", "Surf spot", "Swimming area"))
            assertEquals(c, SeaPolicy.Kind.WATER, SeaPolicy.kind(at("X", c)))
    }

    @Test fun nameOnlyBeachesAreCandidatesForTheShoreCheck() {
        fun cand(name: String, category: String?) = SeaPolicy.nameCandidate(place(name, category))
        assertTrue(cand("Jumeirah Open Beach", "Wellness center"))   // Google's odd category
        assertTrue(cand("Playa de Los Lances", null))
        assertTrue(cand("Praia de Copacabana", ""))
        assertTrue(cand("Spiaggia di Sperlonga", null))
        // Business words, no beach word, or a waterside category already (handled by kind) are not candidates.
        assertEquals(false, cand("Beach Road Hotel", "Hotel"))
        assertEquals(false, cand("Beach House", "Restaurant"))
        assertEquals(false, cand("Burj Khalifa", "Skyscraper"))
        assertEquals(false, cand("Burj Khalifa", null))
        assertEquals(false, cand("Sunset Beach", "Beach"))
        assertEquals(250.0, SeaPolicy.NAME_SHORE_M, 0.0)
    }

    @Test fun alplakesLineReadsLikeTheSeaLine() {
        val r = LakeReading(8.6, AlplakesSource.name, 0L, 46.2, 6.15)
        assertEquals("Lake conditions from Alplakes (Eawag), modeled for this lake.", LakeChain.sourceLine(r, 46.21, 6.15))
    }
}
