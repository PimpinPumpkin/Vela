package app.vela.core.data.google.parse

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MenuGalleryTest {
    @Test
    fun keepsGalleryOptionsAndSetsCategory() {
        val template = JsonArray(List(15) { JsonNull } + listOf(JsonArray(listOf(JsonNull, JsonPrimitive(1)))))
        for ((dishes, id) in listOf(false to "CgIYIQ", true to "CgIYIA")) {
            val request = Json.parseToJsonElement(PhotosParser.menuRequest(template.toString(), dishes)).jsonArray
            assertEquals("""[["$id"],1]""", request[15].toString())
        }
    }

    private fun response(category: String): String {
        fun entry(source: Int): JsonArray {
            val fields = MutableList<JsonElement>(22) { JsonNull }
            fields[6] = JsonArray(listOf(JsonPrimitive("https://lh3.googleusercontent.com/photo$source")))
            fields[21] = Json.parseToJsonElement("[null,null,null,null,null,null,[$source]]")
            return JsonArray(fields)
        }
        val payload = MutableList<JsonElement>(14) { JsonNull }
        payload[0] = JsonArray(listOf(entry(1), entry(2), entry(0)))
        payload[13] = JsonArray(listOf(JsonPrimitive(category)))
        return """[["wrb.fr","hspqX",${JsonPrimitive(JsonArray(payload).toString())}]]"""
    }

    @Test
    fun keepsAllMenuPagesButOnlyVisitorHighlights() {
        assertEquals(3, PhotosParser.parseMenu(response("CgIYIQ=="), false).size)
        val visitor = PhotosParser.parseMenu(response("CgIYIA=="), true).single()
        assertTrue(visitor.url.endsWith("photo2"))
    }

    @Test
    fun onlyExplicitMenuLinksAreUsed() {
        fun listing(kind: Int, url: String?): String? {
            val node = MutableList<JsonElement>(147) { JsonNull }
            node[7] = JsonArray(listOf(JsonPrimitive("https://example.org")))
            node[9] = Json.parseToJsonElement("[null,null,49.0,8.4]")
            node[11] = JsonPrimitive("Cafe")
            node[39] = JsonPrimitive("1 Main Street")
            if (url != null) node[38] = JsonArray(listOf(JsonPrimitive(url)))
            node[146] = JsonArray(listOf(JsonPrimitive(kind)))
            val root = MutableList<JsonElement>(65) { JsonNull }
            root[64] = JsonArray(listOf(JsonArray(listOf(JsonNull, JsonArray(node)))))
            return SearchParser.parse("Cafe", JsonArray(root)).places.single().menuUrl
        }
        val url = "https://example.org/menu"
        assertEquals(url, listing(9, url))
        assertEquals(null, listing(9, null))
        assertEquals(null, listing(1, url))
        assertEquals(null, listing(9, "javascript:alert(1)"))
    }

    @Test
    fun keepsNamesOnTheirOwnPhotosAndIgnoresOtherVenues() {
        val node = MutableList<JsonElement>(147) { JsonNull }
        node[10] = JsonPrimitive("0x1:0x2")
        node[75] = Json.parseToJsonElement("""[[[null,null,null,null,null,["View menu",[null,null,["https://example.org/dishes"]]]]]]""")
        val dish = MutableList<JsonElement>(24) { JsonNull }
        dish[4] = JsonPrimitive("Margherita")
        dish[6] = Json.parseToJsonElement("""[[null,null,null,null,null,null,["https://lh3.googleusercontent.com/page=w400"]]]""")
        dish[23] = Json.parseToJsonElement("[[1]]")
        node[120] = Json.parseToJsonElement("[null,null,null,null,[[1,[${JsonArray(dish)}]]]]")
        val raw = JsonArray(node).toString()
        assertEquals(null, SearchParser.embeddedMenu(raw, "0x1:0x3"))
        val (url, dishes) = requireNotNull(SearchParser.embeddedMenu(raw, "0x1:0x2"))
        assertEquals("https://example.org/dishes", url)
        val photo = dishes.single()
        assertTrue(photo.popular)
        assertEquals("Margherita", photo.dishName)
        val other = app.vela.core.model.Photo("https://lh3.googleusercontent.com/other")
        val duplicate = app.vela.core.model.Photo("https://lh3.googleusercontent.com/page=w200")
        for (incomingFirst in listOf(true, false)) {
            val gallery = listOf(other, duplicate)
            val merged = if (incomingFirst) app.vela.core.data.MenuPhotos.mergeDishes(dishes, gallery)
                else app.vela.core.data.MenuPhotos.mergeDishes(gallery, dishes)
            assertEquals(listOf(photo, other), merged)
        }
    }

    @Test
    fun rejectsUnfilteredOrWrongCategory() {
        assertTrue(PhotosParser.parseMenu(response("CgIgAQ=="), false).isEmpty())
        assertTrue(PhotosParser.parseMenu(response("CgIYIQ=="), true).isEmpty())
        assertTrue(PhotosParser.parseMenu("[]", false).isEmpty())
    }
}
