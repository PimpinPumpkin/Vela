package app.vela.core.data.google

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The keyless autocomplete envelope, captured live 2026-09-22 (a partial address typed far from the phone). */
class SuggestParserTest {
    private val body = """{"c":0,"d":")]}'\n[[\"459 ralston\",[[null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,[[\"459 Ralston Street, San Francisco, CA\",null,null,null,1,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,\"BChIJ_UrUg8p9j4ARp1l14ue8nCk\\u003d\"],[\"459 Ralston Street\",[[0,3],[4,11]]],[\"San Francisco, CA\"],0,0,null,null,[null,38,[428]],null,null,null,[null,null,37.720744599999996,-122.46919609999999],null,[[\"0x808f7dca83d44afd:0x299cbce7e27559a7\",\"459 Ralston Street, San Francisco, CA\",null,[null,null,37.720744599999996,-122.46919609999999],0,null,null,null,0,null,\"/m/0d6lp\"]],[\"459 Ralston Street, San Francisco, CA\",\"0x808f7dca83d44afd:0x299cbce7e27559a7\",[null,null,37.720744599999996,-122.46919609999999]],null,null,null,null,null,[[0],[87]],null,null,null,null,null,null,null,null,null,null,null,null,null,\"US\",null,null,12,null,null,null,0]],[null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,[[\"459 Ralston Avenue, Belmont, CA\",null,null,null,1],[\"459 Ralston Avenue\",[[0,3],[4,11]]],[\"Belmont, CA\"],0,0,null,null,[null,38,[443,428,600]],null,null,null,[null,null,37.512373499999995,-122.3041099],null,null,[\"459 Ralston Avenue, Belmont, CA\"],null,null,null,null,null,[[0],[87]],null,null,null,null,null,null,null,null,null,null,null,null,null,\"US\",null,null,12,null,null,null,0]],[null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,[[\"Starbucks\",null,null,null,1],[\"Starbucks\",[[0,9]]],[\"See locations\"],0,0,null,null,[null,38,[428]],null,null,null,null,null,null,[\"Starbucks\"],null,null,null,null,null,[[0],[87]],null,null,null,null,null,null,null,null,null,null,null,null,null,\"US\",null,null,12,null,null,null,0]]]],null,null,null,null,null,null,null]"}/*""*/"""

    @Test fun `address rows become places with feature ids and query rows stay queries`() {
        val r = SuggestParser.parse(body)
        assertEquals(listOf("Starbucks"), r.queries)
        assertEquals(2, r.places.size)
        val sf = r.places[0]
        assertEquals("459 Ralston Street", sf.name)
        assertEquals("San Francisco, CA", sf.address)
        assertEquals("0x808f7dca83d44afd:0x299cbce7e27559a7", sf.featureId)
        assertEquals(sf.featureId, sf.id)
        assertEquals(37.7207, sf.location.lat, 1e-4)
        assertEquals(-122.4692, sf.location.lng, 1e-4)
        // The second row carries no feature id block; the location still comes from column 11.
        val belmont = r.places[1]
        assertNull(belmont.featureId)
        assertEquals("459 Ralston Avenue", belmont.name)
        assertEquals("Belmont, CA", belmont.address)
        assertTrue(belmont.id.startsWith("suggest:"))
        assertEquals(37.5124, belmont.location.lat, 1e-4)
    }

    @Test fun `the app's request gets a second object after the tail and an echoed url`() {
        // The device body: the first object also carries the request URL, and a second object
        // with a token follows the comment tail. The last brace in the body is the wrong one.
        val device = body.replace("""}/*""*/""", ""","u":"https://www.google.com/s?q=459{}"}/*""*/{"c":0,"d":"","e":"tok{en}"}""")
        val r = SuggestParser.parse(device)
        assertEquals(2, r.places.size)
        assertEquals(listOf("Starbucks"), r.queries)
    }

    // Captured live 2026-12-04 with the view over Davis: search and chain rows that carry a town's
    // center and no feature id.
    private val chainNearTown = """{"c":0,"d":")]}'\n[[\"olive garden sacramento\",[[null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,[[\"olive garden sacramento locations\",null,null,null,1],[\"olive garden sacramento locations\",[[0,23]]],null,2,1,null,null,[null,38,[72]],null,null,null,null,null,null,[\"olive garden sacramento locations\"],null,null,null,null,null,[[2]],null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,2,null,null,null,0]],[null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,[[\"olive garden sacramento menu\",null,null,null,1],[\"olive garden sacramento menu\",[[0,23]]],null,2,1,null,null,[null,38,[72]],null,null,null,null,null,null,[\"olive garden sacramento menu\"],null,null,null,null,null,[[2]],null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,2,null,null,null,0]],[null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,[[\"Olive Garden near Sacramento, CA\",null,null,null,1],[\"Olive Garden\",[[0,12]]],[\"near Sacramento, CA\",[[5,15]]],3,0,null,null,[null,38,[376,430,444]],null,null,null,[null,null,38.5781342,-121.4944209],null,null,[\"Olive Garden near Sacramento, CA\"],null,null,null,null,null,[[3]],null,null,null,null,null,null,null,null,null,null,null,null,null,\"US\",null,null,2,null,null,null,1]],[null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,[[\"olive garden sacramento arden\",null,null,null,1],[\"olive garden sacramento arden\",[[0,23]]],null,2,1,null,null,[null,38,[72]],null,null,null,null,null,null,[\"olive garden sacramento arden\"],null,null,null,null,null,[[2]],null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,2,null,null,null,0]],[null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,[[\"olive garden sacramento natomas\",null,null,null,1],[\"olive garden sacramento natomas\",[[0,23]]],null,2,1,null,null,[null,38,[72]],null,null,null,null,null,null,[\"olive garden sacramento natomas\"],null,null,null,null,null,[[2]],null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,2,null,null,null,0]]],null,null,null,null,null,null,null,null,[1]],null,null,null,null,null,null,\"EwwTa8vLKIOa0PEPxeqR2A4\"]","e":"EwwTa8vLKIOa0PEPxeqR2A4","p":true,"u":"https:\/\/www.google.com\/s?tbm=map\u0026gs_ri=maps\u0026suggest=p\u0026authuser=0\u0026hl=en\u0026gl=us\u0026pb=%212i5%214m12%211m3%211d20000%212d-121.7405%213d38.5449%212m3%211f0%212f0%213f0%213m2%211i1200%212i800%214f13.1%217i20%2110b1%2112m6%211m2%2118b1%2130b1%212m2%211i203%212i100%2119m4%211m3%211i1%212i1%213i1%2120m1%211e1\u0026q=olive+garden+sacramento\u0026tch=1\u0026ech=7"}/*""*/{"c":0,"d":"","e":"EwwTa8vLKIOa0PEPxeqR2A4","p":true,"u":"https:\/\/www.google.com\/s?tbm=map\u0026gs_ri=maps\u0026suggest=p\u0026authuser=0\u0026hl=en\u0026gl=us\u0026pb=%212i5%214m12%211m3%211d20000%212d-121.7405%213d38.5449%212m3%211f0%212f0%213f0%213m2%211i1200%212i800%214f13.1%217i20%2110b1%2112m6%211m2%2118b1%2130b1%212m2%211i203%212i100%2119m4%211m3%211i1%212i1%213i1%2120m1%211e1\u0026q=olive+garden+sacramento\u0026tch=1\u0026ech=7"}/*""*/"""
    private val searchNearTown = """{"c":0,"d":")]}'\n[[\"pizza near sacramento\",[[null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,[[\"Pizza Supreme Being, 14th Street, Sacramento, CA\",null,null,null,1,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,\"BChIJ81rWb2TRmoARRB9wUWuEpv8\\u003d\"],[\"Pizza Supreme Being\",[[0,5]]],[\"14th Street, Sacramento, CA\",[[13,23]]],0,0,null,null,[null,38,[426]],null,null,null,[null,null,38.5734658,-121.4900409],null,[[\"0x809ad1646fd65af3:0xffa6846b51701f44\",\"Pizza Supreme Being, 14th Street, Sacramento, CA\",null,[null,null,38.5734658,-121.4900409],0,null,null,null,0,null,\"\/g\/11h0m3gnwq\"]],[\"Pizza Supreme Being, 14th Street, Sacramento, CA\",\"0x809ad1646fd65af3:0xffa6846b51701f44\",[null,null,38.5734658,-121.4900409]],null,null,null,null,null,[[0]],null,null,null,null,null,null,null,null,null,null,null,null,null,\"US\",null,null,12,null,null,null,0]],[null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,[[\"pizza near Sacramento, CA\",null,null,null,1],[\"pizza\",[[0,5]]],[\"near Sacramento, CA\",[[5,15]]],2,0,null,null,[null,38,[377,430,444]],null,null,null,[null,null,38.5781342,-121.4944209],null,null,[\"pizza near Sacramento, CA\"],null,null,null,null,null,[[2],[88]],null,null,null,null,null,null,null,null,null,null,null,null,null,\"US\",null,null,2,null,null,null,0]],[null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,[[\"pizza near Sacramento International Airport (SMF), Airport Boulevard, Sacramento, CA\",null,null,null,1],[\"pizza\",[[0,5]]],[\"near Sacramento International Airport (SMF), Airport Boulevard, Sacramento, CA\",[[5,15]]],2,0,null,null,[null,38,[377,430,426]],null,null,null,[null,null,38.694402,-121.5888116],null,null,[\"pizza near Sacramento International Airport (SMF), Airport Boulevard, Sacramento, CA\"],null,null,null,null,null,[[2],[88]],null,null,null,null,null,null,null,null,null,null,null,null,null,\"US\",null,null,2,null,null,null,0]],[null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,[[\"Pizza Bell, Grant Line Road, Elk Grove, Sacramento, CA\",null,null,null,1,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,\"BChIJJQFz4mbAmoAR0Jyxl5-tNVQ\\u003d\"],[\"Pizza Bell\",[[0,5]]],[\"Grant Line Road, Elk Grove, Sacramento, CA\",[[28,38]]],0,0,null,null,[null,38,[426]],null,null,null,[null,null,38.4312541,-121.3010104],null,[[\"0x809ac066e2730125:0x5435ad9f97b19cd0\",\"Pizza Bell, Grant Line Road, Elk Grove, Sacramento, CA\",null,[null,null,38.4312541,-121.3010104],0,null,null,null,0,null,\"\/g\/1v_s63n4\"]],[\"Pizza Bell, Grant Line Road, Elk Grove, Sacramento, CA\",\"0x809ac066e2730125:0x5435ad9f97b19cd0\",[null,null,38.4312541,-121.3010104]],null,null,null,null,null,[[0]],null,null,null,null,null,null,null,null,null,null,null,null,null,\"US\",null,null,12,null,null,null,0]],[null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,[[\"pizza near Sacramento County, CA\",null,null,null,1],[\"pizza\",[[0,5]]],[\"near Sacramento County, CA\",[[5,15]]],2,0,null,null,[null,38,[377,430,429]],null,null,null,[null,null,38.574751299999996,-121.4813923],null,null,[\"pizza near Sacramento County, CA\"],null,null,null,null,null,[[2],[88]],null,null,null,null,null,null,null,null,null,null,null,null,null,\"US\",null,null,2,null,null,null,0]]],null,null,null,null,null,null,null,null,[1]],null,null,null,null,null,null,\"EwwTa_erMo-p0PEPqvmZiAY\"]","e":"EwwTa_erMo-p0PEPqvmZiAY","p":true,"u":"https:\/\/www.google.com\/s?tbm=map\u0026gs_ri=maps\u0026suggest=p\u0026authuser=0\u0026hl=en\u0026gl=us\u0026pb=%212i5%214m12%211m3%211d20000%212d-121.7405%213d38.5449%212m3%211f0%212f0%213f0%213m2%211i1200%212i800%214f13.1%217i20%2110b1%2112m6%211m2%2118b1%2130b1%212m2%211i203%212i100%2119m4%211m3%211i1%212i1%213i1%2120m1%211e1\u0026q=pizza+near+sacramento\u0026tch=1\u0026ech=7"}/*""*/{"c":0,"d":"","e":"EwwTa_erMo-p0PEPqvmZiAY","p":true,"u":"https:\/\/www.google.com\/s?tbm=map\u0026gs_ri=maps\u0026suggest=p\u0026authuser=0\u0026hl=en\u0026gl=us\u0026pb=%212i5%214m12%211m3%211d20000%212d-121.7405%213d38.5449%212m3%211f0%212f0%213f0%213m2%211i1200%212i800%214f13.1%217i20%2110b1%2112m6%211m2%2118b1%2130b1%212m2%211i203%212i100%2119m4%211m3%211i1%212i1%213i1%2120m1%211e1\u0026q=pizza+near+sacramento\u0026tch=1\u0026ech=7"}/*""*/"""

    @Test fun `a chain near a town runs as a search for its whole title`() {
        val r = SuggestParser.parse(chainNearTown)
        assertTrue(r.places.isEmpty())
        assertTrue("Olive Garden near Sacramento, CA" in r.queries)
        assertEquals(5, r.queries.size)
        assertTrue(r.chains.toString(), "Olive Garden" in r.chains)
    }

    @Test fun `a search near a place runs as a search and the places beside it stay places`() {
        val r = SuggestParser.parse(searchNearTown)
        assertEquals(listOf("Pizza Supreme Being", "Pizza Bell"), r.places.map { it.name })
        assertTrue(r.places.all { it.featureId != null })
        assertEquals("pizza near Sacramento, CA", r.queries.first())
        assertEquals(3, r.queries.size)
        assertFalse("pizza" in r.chains.map { it.lowercase() })
    }

    @Test fun `an address row with no feature id is still a place`() {
        // The Belmont row above is kind 0 with a location and no feature id block.
        assertTrue(SuggestParser.parse(body).places.any { it.name == "459 Ralston Avenue" })
    }

    @Test fun `a broken envelope parses to nothing`() {
        assertEquals(0, SuggestParser.parse("").places.size)
        assertEquals(0, SuggestParser.parse("<html>blocked</html>").places.size)
        assertEquals(0, SuggestParser.parse("""{"c":0,"d":")]}'\n[]"}""").places.size)
        assertNull(SuggestParser.unwrap("nope"))
    }
}
