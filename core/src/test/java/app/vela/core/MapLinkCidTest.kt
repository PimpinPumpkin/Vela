package app.vela.core

import app.vela.core.data.MapLinkParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Place-id (`cid=`) and older `ll=` links (issue #1020), on the Davis fixture. */
class MapLinkCidTest {
    @Test fun aCidLinkCarriesItsPlaceIdAndNothingElse() {
        val l = MapLinkParser.parse("https://www.google.com/maps?cid=9582055624774411102")!!
        assertEquals("9582055624774411102", l.cid)
        assertNull(l.lat)
        assertNull(l.query)
    }

    @Test fun anEmbedLinkTakesItsPointAndZoomFromLlAndZ() {
        val l = MapLinkParser.parse("https://maps.google.com/maps?ll=38.5449,-121.7405&z=16&t=m&hl=en&gl=US&mapclient=embed&cid=5981303225320547828")!!
        assertEquals(38.5449, l.lat!!, 1e-9)
        assertEquals(-121.7405, l.lng!!, 1e-9)
        assertEquals(16.0, l.zoom!!, 1e-9)
        assertEquals("5981303225320547828", l.cid)
    }

    @Test fun theUrlGoogleRewritesACidLinkToNamesThePlace() {
        val l = MapLinkParser.parse("https://www.google.com/maps/place/Davis+Food+Co-op/@38.5450,-121.7404,17z/data=!3m1!4b1!4m6!3m5!1s0x808529ce5c3d0b4f:0x84fa4cd2a4b6635e!8m2!3d38.5451!4d-121.7403?hl=en")!!
        assertEquals("Davis Food Co-op", l.query)
        assertEquals(38.5451, l.lat!!, 1e-9)
        assertEquals("0x808529ce5c3d0b4f:0x84fa4cd2a4b6635e", l.featureId)
        assertNull(l.cid)
    }

    @Test fun aPinOrAtStillWinsOverLl() {
        val l = MapLinkParser.parse("https://www.google.com/maps/@38.5600,-121.7600,15z?ll=38.5449,-121.7405")!!
        assertEquals(38.56, l.lat!!, 1e-9)
        assertEquals(15.0, l.zoom!!, 1e-9)
    }

    @Test fun aCidThatIsNotANumberIsIgnored() {
        assertNull(MapLinkParser.parse("https://www.google.com/maps?cid=abc&q=coffee")!!.cid)
    }
}
