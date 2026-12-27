package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * An empty source is out of the frame only while everything that makes or feeds one goes through
 * [IdleSources] (SPEC 6.3). A source fed around it stays switched off with its data in it, and
 * nothing shows. Read from the sources, as [MapLayerOrderTest] does: a JVM test has no style.
 */
class IdleSourcesTest {
    private val files = File("src/main/java/app/vela/ui/map").listFiles { f -> f.extension == "kt" && f.name != "IdleSources.kt" }!!
    private val around = Regex("""\.setGeoJson\(|\bGeoJsonSource\(""")

    @Test
    fun everySourceIsMadeAndFedThroughIdleSources() {
        val direct = files.flatMap { f ->
            f.readLines().mapIndexedNotNull { i, l -> "${f.name}:${i + 1}".takeIf { around.containsMatchIn(l.substringBefore("//")) } }
        }
        assertEquals("use Style.addFedSource and Style.feed", emptyList<String>(), direct)
        assertTrue("no source is made through it", files.any { ".addFedSource(" in it.readText() })
    }

    @Test
    fun theMapSettlesAfterItsLayersAreBuilt() {
        val map = files.first { it.name == "VelaMapView.kt" }.readText()
        assertEquals("a fresh style and an update each park what was made empty", 2, Regex("""IdleSources\.settle\(""").findAll(map).count())
    }
}
