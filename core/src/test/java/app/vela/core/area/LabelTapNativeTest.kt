package app.vela.core.area

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A label drawn in its own script opens the app-language area row, and a big city typed as a region is still a city label's answer. */
class LabelTapNativeTest {
    private val seoul = Place(id = "g:seoul", name = "Seoul", location = LatLng(37.5665, 126.9780), areaType = "administrative_area_level_1")
    private val tokyo = Place(id = "g:tokyo", name = "Tokyo", location = LatLng(35.6762, 139.6503), areaType = "administrative_area_level_1")
    private val northKorea = Place(id = "g:nk", name = "North Korea", location = LatLng(40.3399, 127.5101), areaType = "country")
    private val athens = Place(id = "g:ath", name = "Athens", location = LatLng(37.9838, 23.7275), areaType = "locality")
    private val seoulShop = Place(id = "g:shop", name = "Seoul Kitchen", location = LatLng(37.5670, 126.9790), category = "Restaurant",
        address = "1 Main St, Seoul 04524", hours = listOf("Monday: 9 AM-5 PM"))

    @Test fun nativeScriptCityLabelTakesTheNearestAreaRow() {
        assertEquals(seoul, LabelTap.pick("city", "서울특별시", LatLng(37.55, 126.99), listOf(seoulShop, seoul)))
        assertEquals(athens, LabelTap.pick("city", "Αθήνα", LatLng(37.98, 23.73), listOf(athens)))
    }

    @Test fun nativeScriptLabelTakesGooglesFirstAreaRowNotTheNearerNeighborTown() {
        val neighbor = Place(id = "g:gc", name = "Gwacheon", location = LatLng(37.43, 126.99), areaType = "locality")
        assertEquals(seoul, LabelTap.pick("city", "서울특별시", LatLng(37.45, 126.99), listOf(seoul, neighbor)))
    }

    @Test fun nativeScriptCountryLabelTakesTheCountryRow() {
        assertEquals(northKorea, LabelTap.pick("country", "조선민주주의인민공화국", LatLng(40.0, 127.0), listOf(northKorea)))
    }

    @Test fun nativeScriptLabelStillRefusesABusinessAndAFarRow() {
        assertNull(LabelTap.pick("city", "서울특별시", LatLng(37.55, 126.99), listOf(seoulShop)))
        assertNull(LabelTap.pick("city", "서울특별시", LatLng(10.0, 126.99), listOf(seoul)))
    }

    @Test fun latinLabelAcceptsARegionTypedCityOnlyByName() {
        assertEquals(tokyo, LabelTap.pick("city", "Tokyo", LatLng(35.68, 139.69), listOf(tokyo)))
        assertNull(LabelTap.pick("city", "Kyoto", LatLng(35.68, 139.69), listOf(tokyo)))
    }

    @Test fun scriptTest() {
        assertTrue(LabelTap.isLatin("Malé"))
        assertFalse(LabelTap.isLatin("서울특별시"))
        assertFalse(LabelTap.isLatin("Москва"))
        assertFalse(LabelTap.isLatin("กรุงเทพมหานคร"))
    }
}
