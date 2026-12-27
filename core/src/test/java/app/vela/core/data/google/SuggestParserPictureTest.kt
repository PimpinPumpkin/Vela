package app.vela.core.data.google

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Made-up rows in the reply's shape: the picture at 24/6/0, the area mark at 13/0/4, the ISO code at 34. */
class SuggestParserPictureTest {
    private fun row(title: String, line: String?, kind: Int, lat: Double? = null, fid: String? = null, area: Int = 0, iso: String? = null, image: String? = null): String {
        val c = MutableList(35) { "null" }
        c[0] = """["$title"]"""
        c[1] = """["$title"]"""
        c[2] = line?.let { """["$it"]""" } ?: "null"
        c[3] = "$kind"
        if (lat != null) c[11] = "[null,null,$lat,-121.7]"
        if (fid != null) c[13] = """[["$fid","$title",null,null,$area]]"""
        if (image != null) c[24] = """[null,null,null,null,null,null,["$image"]]"""
        if (iso != null) c[34] = """"$iso""""
        return "[[" + c.joinToString(",") + "]]"
    }

    private fun reply(typed: String, vararg rows: String): SuggestParser.Result {
        val inner = """)]}'\n[["$typed",[${rows.joinToString(",")}]]]"""
        return SuggestParser.parse("""{"c":0,"d":${kotlinx.serialization.json.JsonPrimitive(inner.replace("\\n", "\n"))}}""")
    }

    @Test fun `a typed country leads, is typed as one and keeps its flag picture`() {
        val r = reply(
            "georgia",
            row("Georgia Street Grill", "Davis, CA", 0, 38.54, "0x1:0x2"),
            row("Georgia", null, 0, 42.3, "0x3:0x4", area = 1, iso = "GE", image = "https://example.invalid/ge.png"),
        )
        assertEquals(listOf("Georgia", "Georgia Street Grill"), r.places.map { it.name })
        assertEquals("country", r.places[0].areaType)
        assertEquals("https://example.invalid/ge.png", r.places[0].suggestImage)
        assertNull(r.places[1].areaType)
    }

    @Test fun `a state under another code reads its country, and a brand row keeps its logo`() {
        val r = reply(
            "georg",
            row("Georgia", null, 0, 32.6, "0x5:0x6", area = 1, iso = "US"),
            row("George's Coffee", "See locations", 3, image = "https://example.invalid/logo.png"),
        )
        assertEquals("administrative_area_level_1", r.places[0].areaType)
        assertEquals("USA", r.places[0].address)
        assertEquals(mapOf("George's Coffee" to "https://example.invalid/logo.png"), r.queryImages)
    }
}
