package app.vela.ui.map

import java.io.File
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** A map style that was replaced, or whose map is gone, is never touched ([Style], SPEC 6.1). */
class StyleGuardTest {
    private val raw = org.maplibre.android.maps.Style::class.java

    /** MapLibre's own style, over a map that writes down what it is asked. */
    private inner class Fake(val asked: MutableList<String> = ArrayList()) {
        private val native = Class.forName("org.maplibre.android.maps.NativeMap")
        private val map = Proxy.newProxyInstance(native.classLoader, arrayOf(native)) { _, m, _ ->
            asked += m.name
            when (m.returnType) { java.lang.Boolean.TYPE -> true; List::class.java -> ArrayList<Any>(); else -> null }
        }
        val style = StyleBuilder::class.java.getDeclaredMethod("build", native).apply { isAccessible = true }
            .invoke(StyleBuilder(), map) as org.maplibre.android.maps.Style
        fun loaded() = tell("onDidFinishLoadingStyle")
        /** What the map does to the style before when a new one is asked for, and when it is destroyed. */
        fun replaced() = tell("clear")
        private fun tell(what: String) { raw.getDeclaredMethod(what).apply { isAccessible = true }.invoke(style) }
    }

    @Test
    fun aReplacedStyleHasNothingAndTakesNothing() {
        val f = Fake()
        val s = Style.of(f.style)
        assertNull(s.getLayer("road")) // not loaded yet
        f.loaded()
        assertTrue(s.isFullyLoaded)
        assertTrue(s.removeLayer("road"))
        assertEquals(listOf("removeLayer"), f.asked)
        f.replaced()
        f.asked.clear()
        assertFalse(s.isFullyLoaded)
        assertNull(s.getLayer("road")); assertNull(s.getSource("route")); assertNull(s.getImage("pin")); assertNull(s.light)
        assertTrue(s.layers.isEmpty()); assertTrue(s.sources.isEmpty())
        assertFalse(s.removeLayer("road")); assertFalse(s.removeSource("route"))
        assertEquals(emptyList<String>(), f.asked)
        // MapLibre's own throws here. Should it stop doing so one day, this class can go.
        val own = runCatching { raw.getMethod("getLayer", String::class.java).invoke(f.style, "road") }.exceptionOrNull()
        assertTrue(own is InvocationTargetException && own.cause is IllegalStateException)
    }

    @Test
    fun oneStyleIsOneObject() {
        val a = Fake().also { it.loaded() }
        val b = Fake().also { it.loaded() }
        val s = Style.of(a.style)
        assertSame(s, Style.of(a.style))
        assertFalse(s === Style.of(b.style))
        assertSame(s, Style.of(a.style))
    }

    /** Read from the sources: whatever takes MapLibre's own style can hold it too long. */
    @Test
    fun onlyOneFileNamesMapLibresStyle() {
        val files = File("src/main/java").walkTopDown().filter { it.extension == "kt" && it.name != "Style.kt" }
            .map { it.name to it.readText() }.filter { "org.maplibre" in it.second }.toList()
        assertTrue(files.size > 10)
        val named = files.filter { Regex("""org\.maplibre\.android\.maps\.(Style\b|\*)""") in it.second }.map { it.first }
        assertEquals("use Vela's Style (Style.kt)", emptyList<String>(), named)
        val direct = Regex("""(\bmap|\bm|[mM]apRef|\bget\(\))(\?|!!)?\.(style\b|getStyle\b|setStyle\b)""")
        val found = files.flatMap { (name, text) -> text.lines().filter { direct.containsMatchIn(it) && !it.trimStart().startsWith("//") && !it.trimStart().startsWith("*") }.map { "$name: ${it.trim()}" } }
        assertEquals("use styleNow or loadStyle (Style.kt)", emptyList<String>(), found)
    }
}
