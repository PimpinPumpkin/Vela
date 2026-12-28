package app.vela.ui.map

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Every opaque page that covers the whole map tells [MapHidden] so ([CoversWholeMap]), or the map
 * keeps drawing a drive at 60 frames a second under it (SPEC 4.7b, A hidden map). Read from the
 * sources, as [MapLayerOrderTest] reads the layer calls: a page is a composable, which a JVM test
 * cannot compose.
 */
class FullPagesHideMapTest {
    /** Each page: its file, its composable, and the condition it passes (null: always). */
    private val pages = listOf(
        Triple("ui/map/MapScreen.kt", "SearchEntryHost", null),
        Triple("ui/nav/NavOverlays.kt", "NavSearchChips", "!landscape"),
        Triple("ui/place/PlaceSheet.kt", "PhotoGalleryContent", null),
        Triple("ui/place/PlaceSheet.kt", "FullScreenReviewsContent", "atRest"),
        Triple("ui/place/YourVisitsPage.kt", "YourVisitsPage", null),
        Triple("ui/place/PlaceSheet.kt", "RouteDetailSheet", "app.vela.ui.LocalSheetActive.current"),
        Triple("ui/place/StreetViewScreen.kt", "StreetViewScreen", "full"),
    )

    /** The body of the top-level function [name]: from its declaration to the closing brace at
     *  the start of a line. */
    private fun body(file: String, name: String): String {
        val text = File("src/main/java/app/vela/$file").readText()
        val start = Regex("""\nfun $name\(|\n(?:private |internal )fun $name\(""").find(text)?.range?.first
            ?: error("$file: no fun $name")
        val end = text.indexOf("\n}\n", start).takeIf { it > 0 } ?: error("$file: $name has no end")
        return text.substring(start, end)
    }

    @Test
    fun everyPageThatCoversTheWholeMapHidesIt() {
        for ((file, name, condition) in pages) {
            val b = body(file, name)
            val call = Regex("""CoversWholeMap\(([^)]*)\)""").find(b)
            assertTrue("$name covers the whole map but does not call CoversWholeMap", call != null)
            val arg = call!!.groupValues[1].removePrefix("on = ").trim()
            if (condition == null) assertTrue("$name: CoversWholeMap($arg), expected no condition", arg.isEmpty())
            else assertTrue("$name: CoversWholeMap($arg), expected on = $condition", arg == condition)
        }
    }
}
