package app.vela.ui

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Place icons" under "Use Vela without Google": the map draws Vela data whatever was picked, and
 *  the pick itself is kept for when Google is back. */
class PlacesSourceNoGoogleTest {
    private val savedSource = MapPoiPrefs.placesSource.value
    private val savedFree = GoogleFree.on.value

    @After fun restore() {
        MapPoiPrefs.placesSource.value = savedSource
        GoogleFree.on.value = savedFree
    }

    @Test fun `with Google on the map draws the pick`() {
        GoogleFree.on.value = false
        MapPoiPrefs.placesSource.value = MapPoiPrefs.SOURCE_GOOGLE
        assertEquals(MapPoiPrefs.SOURCE_GOOGLE, MapPoiPrefs.effectiveSource)
        assertFalse(MapPoiPrefs.openPlaces)
        MapPoiPrefs.placesSource.value = MapPoiPrefs.SOURCE_BOTH
        assertTrue(MapPoiPrefs.openPlaces)
        assertFalse(MapPoiPrefs.openPlacesOnly)
    }

    @Test fun `without Google every pick draws Vela data and the pick is kept`() {
        GoogleFree.on.value = true
        for (pick in listOf(MapPoiPrefs.SOURCE_OPEN, MapPoiPrefs.SOURCE_GOOGLE, MapPoiPrefs.SOURCE_BOTH)) {
            MapPoiPrefs.placesSource.value = pick
            assertEquals(MapPoiPrefs.SOURCE_OPEN, MapPoiPrefs.effectiveSource)
            assertTrue(MapPoiPrefs.openPlaces)
            assertTrue(MapPoiPrefs.openPlacesOnly)
            assertEquals(pick, MapPoiPrefs.placesSource.value)
        }
        MapPoiPrefs.placesSource.value = MapPoiPrefs.SOURCE_BOTH
        GoogleFree.on.value = false
        assertEquals(MapPoiPrefs.SOURCE_BOTH, MapPoiPrefs.effectiveSource)
    }
}
