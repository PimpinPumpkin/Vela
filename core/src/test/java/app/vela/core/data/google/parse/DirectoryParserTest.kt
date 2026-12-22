package app.vela.core.data.google.parse

import app.vela.core.config.Calibration
import app.vela.core.model.DirectoryGroup
import app.vela.core.model.DirectoryPlace
import app.vela.core.model.LatLng
import app.vela.core.model.PlaceDirectory
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** An airport's or a mall's directory, in the shape of Google's reply (Sacramento fixture, made up places). */
class DirectoryParserTest {
    private val airport = "0x809b2b73ce6a70ad:0x1"

    private fun nulls(n: Int) = "null,".repeat(n)
    private fun place(id: String, name: String, category: String?, rating: String = "null") =
        """[2,[["$id",null,null,"/g/x"],"$name",[["https://lh3.googleusercontent.com/a"]],[38.6951,-121.5908],[$rating,null,12],[["${category.orEmpty()}"]]],1,1,1]"""
    private fun group(label: String, vararg ids: String) = """["$label",[${ids.joinToString(",") { "[\"$it\"]" }}],null,1]"""

    /** A result entry with its place node at [1]: groups at [1][186][2], places at [1][204][0]. */
    private fun entry(places: String, groups: String) =
        Json.parseToJsonElement("""[null,[${nulls(186)}[1,"x",[$groups]],${nulls(17)}[[$places]]]]""")

    private val directory = DirectoryParser.parse(
        entry(
            listOf(
                place(airport, "The airport itself", "Airport"),
                place("0x1:0x1", "Valley Coffee", "Coffee shop", "4.5"),
                place("0x1:0x2", "Caf\u00e9 Rio", "Restaurant"),
                place("0x1:0x2", "Caf\u00e9 Rio again", "Restaurant"),
                place("0x1:0x3", "Gate Books", "Book store"),
                place("no id", "Nameless", null),
            ).joinToString(","),
            listOf(group("Food & Drink", "0x1:0x1", "0x1:0x2"), group("Shopping", "0x1:0x3", "0x9:0x9"), group("Empty", "0x9:0x9")).joinToString(","),
        ),
        airport, Calibration.DEFAULT_PATHS,
    )!!

    @Test fun placesComeOnceAndWithoutTheAirportItself() {
        assertEquals(listOf("Valley Coffee", "Caf\u00e9 Rio", "Gate Books"), directory.places.map { it.name })
        assertEquals(DirectoryPlace("0x1:0x1", "Valley Coffee", LatLng(38.6951, -121.5908), "Coffee shop", 4.5, 12, "https://lh3.googleusercontent.com/a"), directory.places.first())
    }

    @Test fun aGroupNamesOnlyPlacesInTheList() {
        assertEquals(listOf(DirectoryGroup("Food & Drink", listOf("0x1:0x1", "0x1:0x2")), DirectoryGroup("Shopping", listOf("0x1:0x3"))), directory.groups)
    }

    @Test fun aPlaceWithoutADirectoryHasNone() {
        assertNull(DirectoryParser.parse(entry("", ""), airport, Calibration.DEFAULT_PATHS))
        assertNull(DirectoryParser.parse(Json.parseToJsonElement("[null,[1,2]]"), airport, Calibration.DEFAULT_PATHS))
    }

    @Test fun thumbnailsResizeAndBigPlacesAreKnown() {
        assertEquals("https://lh3.googleusercontent.com/x=w360-h360-p-k-no", DirectoryParser.sized("https://lh3.googleusercontent.com/x=w86-h86-n-k-no", 360))
        assertEquals("https://lh3.googleusercontent.com/x", DirectoryParser.sized("https://lh3.googleusercontent.com/x", 360))
        assertTrue(PlaceDirectory.likelyHost("International airport") && PlaceDirectory.likelyHost("Shopping mall"))
        assertTrue(!PlaceDirectory.likelyHost("Gas station") && !PlaceDirectory.likelyHost(null))
    }

    @Test fun theSearchFoldsAccentsAndPutsNamesFirst() {
        assertEquals(listOf("Caf\u00e9 Rio"), directory.matching("CAFE rio").map { it.name })
        assertEquals(3, directory.matching(" ").size)
        assertEquals(listOf("Gate Books"), directory.matching("", "Shopping").map { it.name })
        assertTrue(directory.matching("coffee", "Shopping").isEmpty())
        val d = PlaceDirectory(emptyList(), listOf(DirectoryPlace("a", "Bistro", LatLng(0.0, 0.0), "Shoe caf\u00e9"), DirectoryPlace("b", "Shoe Barn", LatLng(0.0, 0.0), "Store")))
        assertEquals(listOf("Shoe Barn", "Bistro"), d.matching("shoe").map { it.name })
    }
}
