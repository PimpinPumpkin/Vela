package app.vela.core.area

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.SavedPlace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A Recents entry of an area reopens as that area by its stored type or its own subtitle, and any administrative type is an area. */
class AreaIdentityRecentsTest {
    private val hk = Place(id = "g:hk", name = "Hong Kong", location = LatLng(22.3193, 114.1694), areaType = "administrative_area_level_1", address = "Country in Asia")

    @Test fun savedEntryKeepsAnAreaTypeAndNothingElse() {
        assertEquals("administrative_area_level_1", SavedPlace.of(hk).areaType)
        val shop = Place(id = "g:s", name = "Hong Kong Reader", location = LatLng(22.32, 114.17), areaType = "establishment", category = "Book store")
        assertNull(SavedPlace.of(shop).areaType)
        assertEquals("administrative_area_level_1", SavedPlace.of(hk).toPlace().areaType)
    }

    @Test fun subtitleLabelIsTheTypeWithoutAnyNameTable() {
        assertEquals("country", AreaNames.typeOf("Macau", "Country in Asia"))
        assertEquals("country", AreaNames.labelType("Country in Asia"))
        assertNull(AreaNames.labelType("1 Main St, Davis"))
    }

    @Test fun everyAdministrativeTypeIsAnArea() {
        for (t in listOf("administrative_area_level_1", "administrative_area_level_3", "administrative_area1", "special_administrative_region", "country", "locality", "sublocality_level_1")) {
            assertTrue(t, AreaClassifier.classify(t, null) != AreaKind.OTHER)
        }
        assertEquals(AreaKind.OTHER, AreaClassifier.classify("establishment", null))
    }
}
