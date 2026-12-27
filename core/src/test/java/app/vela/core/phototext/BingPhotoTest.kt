package app.vela.core.phototext

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The replies here are made up in the shape of Bing's. */
class BingPhotoTest {
    private fun box(x: Double, y: Double) =
        """{"topLeft":{"x":$x,"y":$y},"topRight":{"x":${x + 0.5},"y":$y},"bottomRight":{"x":${x + 0.5},"y":${y + 0.1}},"bottomLeft":{"x":$x,"y":${y + 0.1}}}"""

    private fun reply(vararg actions: String) = """{"_type":"ImageKnowledge","tags":[{"displayName":"","actions":[${actions.joinToString(",")}]}]}"""

    private val read = """{"actionType":"TextRecognition","data":{"regions":[{"lines":[
        {"text":"緑茶","boundingBox":${box(0.1, 0.1)}},{"text":"400円","boundingBox":${box(0.4, 0.1)}}]}]}}"""
    private val translated = """{"actionType":"TranslateResult","data":{"lines":[
        {"text":"400 yen","boundingBox":${box(0.4, 0.1)},"detectedLanguageInfo":{"detectedLanguage":"ja"}},
        {"text":"Green tea","boundingBox":${box(0.1, 0.1)},"detectedLanguageInfo":{"detectedLanguage":"ja"}}]}}"""

    @Test fun linesComeInPixelsEachWithItsOwnTranslation() {
        val r = BingPhoto.parseReading(reply(translated, read), 1000, 500)!!
        assertEquals(listOf("緑茶", "400円"), r.lines.map { it.text })
        assertEquals(listOf("Green tea", "400 yen"), r.translated)
        assertEquals(listOf("ja", "ja"), r.languages)
        assertEquals(100f, r.lines[0].corners[0], 0.01f)
        assertEquals(50f, r.lines[0].corners[1], 0.01f)
        assertEquals(600f, r.lines[0].corners[4], 0.01f)
        assertEquals(100f, r.lines[0].corners[5], 0.01f)
    }

    @Test fun aPhotoWithoutTextHasNoLines() {
        assertTrue(BingPhoto.parseReading(reply(), 100, 100)!!.lines.isEmpty())
    }

    @Test fun anythingElseIsNoAnswer() {
        assertNull(BingPhoto.parseReading("<html>check</html>", 100, 100))
        assertNull(BingPhoto.parseReading("""{"_type":"ErrorResponse"}""", 100, 100))
        // Read but not translated: the phone reads it instead.
        assertNull(BingPhoto.parseReading(reply(read), 100, 100))
    }

    @Test fun theUploadNamesItsResultsPageAndPicture() {
        val u = BingPhoto.parseUpload("""{"redirectUrl":"/search?q=menu&bcid=Tab.c*d-e_f&FORM=X"}""")!!
        assertEquals("Tab.c*d-e_f", u.id)
        assertNull(BingPhoto.parseUpload("""{"redirectUrl":"//elsewhere.test/search?bcid=a"}"""))
        assertNull(BingPhoto.parseUpload("""{"redirectUrl":"https://elsewhere.test/?bcid=a"}"""))
        assertNull(BingPhoto.parseUpload("not json"))
    }

    @Test fun thePagesKeyGoesIntoTheRequest() {
        val s = BingPhoto.parsePage("""<div data-x="/images/api?skey=abcdefghij0123456789_-XY&amp;m=1"></div><script>IG:"0A1F"</script>""")!!
        assertEquals("abcdefghij0123456789_-XY", s.key)
        assertTrue("skey=abcdefghij0123456789_-XY&IG=0A1F&" in BingPhoto.knowledgeUrl(s))
        assertNull(BingPhoto.parsePage("<html></html>"))
        assertTrue("\"TargetLanguage\":\"zh-Hans\"" in BingPhoto.knowledgeRequest("x", "zh"))
        assertTrue("\"imageInsightsToken\":\"bcid_x\"" in BingPhoto.knowledgeRequest("x", "en"))
    }
}
