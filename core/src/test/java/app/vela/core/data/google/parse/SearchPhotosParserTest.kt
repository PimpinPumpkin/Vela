package app.vela.core.data.google.parse

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Synthetic replies in the shape of Google Search's photo pager (`wTe8We`). */
class SearchPhotosParserTest {
    private fun photo(id: String, w: Int = 160, h: Int = 120) =
        """[["https://lh3.googleusercontent.com/gps-cs-s/$id=w$w-h$h-k-no",[10,"CIAB$id"],null,3,[$h,$w],null,"hash$id",null,null,null,null,null,0]]"""

    private fun video(id: String) =
        """[["https://lh3.googleusercontent.com/gps-cs-s/$id=w160-h90-k-no",[10,"CIHM$id"],null,4,[90,160],null,"v$id",null,[29682,[[18,640,360,"https://x/$id=m18",1]]]]]"""

    /** The batchexecute envelope: `)]}'`, a length line, then the row whose payload is a JSON string. */
    private fun reply(next: String?, vararg cells: String): String {
        val payload = "[null,${next?.let { "\"$it\"" } ?: "null"},[${cells.joinToString(",")}]]"
        val row = "[[\"wrb.fr\",\"wTe8We\",${JsonPrimitive(payload)},null,null,null,\"generic\"],[\"di\",31],[\"af.httprm\",30,\"-1\",0]]"
        return ")]}'\n\n${row.length}\n$row\n"
    }

    @Test fun aPageReadsItsPhotosAndTheCursor() {
        val page = SearchPhotosParser.parse(reply("TOKEN_2", photo("AAA"), photo("BBB"), photo("CCC")))
        assertEquals(3, page.photos.size)
        assertEquals("TOKEN_2", page.nextToken)
    }

    @Test fun thumbnailsAreResizedLikeTheOtherGallerySources() {
        val url = SearchPhotosParser.parse(reply(null, photo("AAA"))).photos.single().url
        assertEquals("https://lh3.googleusercontent.com/gps-cs-s/AAA=w1024-h768", url)
    }

    @Test fun videosAndStreetViewStillsAreLeftOut() {
        val sv = """[["https://streetviewpixels-pa.googleapis.com/v1/thumbnail?panoid=x",[10,"s"],null,3,[106,160],null,"s"]]"""
        val page = SearchPhotosParser.parse(reply("T", photo("AAA"), video("VVV"), sv, photo("BBB")))
        assertEquals(listOf("AAA", "BBB"), page.photos.map { it.url.substringAfter("gps-cs-s/").substringBefore('=') })
    }

    @Test fun theLastPageHasNoCursor() {
        val page = SearchPhotosParser.parse(reply(null, photo("AAA")))
        assertEquals(1, page.photos.size)
        assertNull(page.nextToken)
    }

    @Test fun aPageOfOnlyVideosStillPagesButAnEmptyOneEnds() {
        val videos = SearchPhotosParser.parse(reply("T", video("V1"), video("V2")))
        assertTrue(videos.photos.isEmpty())
        assertEquals("T", videos.nextToken)
        assertNull(SearchPhotosParser.parse(reply("T")).nextToken)
    }

    @Test fun unreadableRepliesGiveAnEmptyPage() {
        val bads = listOf("", "<html>unusual traffic</html>", ")]}'\n\n5\n[[\"wrb.fr\",\"wTe8We\",null]]", ")]}'\n\n9\n[[\"wrb.fr\",\"wTe8We\",\"not json\"]]")
        for (bad in bads) {
            val page = SearchPhotosParser.parse(bad)
            assertTrue(page.photos.isEmpty())
            assertNull(page.nextToken)
        }
    }

    @Test fun theRequestCarriesTheFeatureIdTheTokenAndTheAllTab() {
        fun inner(body: String) = Json.parseToJsonElement(
            (Json.parseToJsonElement(body).jsonArray[0].jsonArray[0].jsonArray[1] as JsonPrimitive).content,
        ).jsonArray
        val first = inner(SearchPhotosParser.requestBody("0x1:0x2"))
        assertEquals("0x1:0x2", (first[0] as JsonPrimitive).content)
        assertTrue(first[2] is JsonNull)
        assertEquals("CgIgAQ==", (first[3] as JsonPrimitive).content)
        assertEquals("LU_PHOTO_GALLERY", (first[10] as JsonPrimitive).content)
        assertEquals(14, first.size)
        val rpc = (Json.parseToJsonElement(SearchPhotosParser.requestBody("0x1:0x2")).jsonArray[0].jsonArray[0].jsonArray[0] as JsonPrimitive).content
        assertEquals("wTe8We", rpc)
        assertEquals("TOK_9", (inner(SearchPhotosParser.requestBody("0x1:0x2", "TOK_9"))[2] as JsonPrimitive).content)
    }
}
