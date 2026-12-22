package app.vela.core.area

import app.vela.core.data.google.GoogleResponse
import app.vela.core.data.google.parse.PopularTimesParser
import app.vela.core.data.google.parse.SearchParser
import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Test

/** The place-details reply the app already fetches carries the header fields, so an area sheet needs no search of its own. */
class DetailsHeaderFieldsTest {
    private fun body(f: String) = javaClass.getResource("/area/headerlines/$f.txt")!!.readText()
    private fun fid(f: String) = SearchParser.parse("", GoogleResponse.parse(body(f)), LatLng(0.0, 0.0)).places.first().featureId!!

    @Test fun anAreasDetailsReplyCarriesParentLineAndLocalName() {
        val manila = PopularTimesParser.parse(body("Manila"), fid("Manila"))!!
        assertEquals("Metro Manila, Philippines", manila.parentLine)
        val baghdad = PopularTimesParser.parse(body("Baghdad"), fid("Baghdad"))!!
        assertEquals("Baghdad Governorate, Iraq", baghdad.parentLine)
        assertEquals("بغداد", baghdad.nativeName)
    }

}
