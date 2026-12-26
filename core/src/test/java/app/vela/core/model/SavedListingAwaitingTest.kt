package app.vela.core.model

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A listing starred before its details loaded keeps its Google id, so it opens as the listing
 *  from Saved and its point mark can come off (SPEC 5.7). Davis fixture. */
class SavedListingAwaitingTest {
    private val fid = "0x8085299fd6f41a23:0x10d37b4cae550f0"
    private val listing = Place(id = "g:co-op", name = "Davis Food Co-op", location = LatLng(38.5449, -121.7405), address = "620 G St, Davis, CA 95616", featureId = fid)

    @Test fun `a star keeps the place's feature id`() {
        assertEquals(fid, SavedPlace.of(listing).featureId)
        assertEquals(fid, SavedPlace.of(listing).toPlace().featureId)
    }

    @Test fun `a listing starred early is one that awaits its details`() {
        assertTrue(SavedPlace.of(listing).copy(bare = true).listingAwaitingDetails)
    }

    @Test fun `a pin, an address under its own street, a label and a listing star are not`() {
        val star = SavedPlace.of(listing)
        assertFalse(star.listingAwaitingDetails) // not bare
        assertFalse(star.copy(bare = true, id = "pin:38.54490,-121.74050").listingAwaitingDetails)
        assertFalse(star.copy(bare = true, name = "620 G St").listingAwaitingDetails)
        assertFalse(star.copy(bare = true, featureId = null).listingAwaitingDetails)
    }

    @Test fun `a payload saved before the field existed still decodes`() {
        val old = """[{"id":"g:co-op","name":"Davis Food Co-op","lat":38.5449,"lng":-121.7405,"bare":true}]"""
        val p = Json { ignoreUnknownKeys = true }.decodeFromString<List<SavedPlace>>(old).single()
        assertNull(p.featureId)
        assertFalse(p.listingAwaitingDetails)
    }

    @Test fun `a label linked to its listing takes the listing's id`() {
        val label = SavedPlace("poi:abc", "Davis Food Co-op", 38.5449, -121.7405, bare = true)
        assertEquals(fid, label.linked(listing).featureId)
    }
}
