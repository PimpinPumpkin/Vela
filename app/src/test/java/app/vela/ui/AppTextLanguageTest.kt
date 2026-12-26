package app.vela.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Text made away from the screen follows the app language and its changes (SPEC 9.4): the
 * Application, every Service and the car screens read [AppLocale.appResources], which a language
 * change replaces. A Service's own context is in the phone's language and the car context in the
 * head unit's. Read from the sources, as `FullPagesHideMapTest` does: a JVM test has no resources
 * to switch.
 */
class AppTextLanguageTest {
    private val root = File("src/main/java/app/vela")
    private fun kotlin(dir: File) = dir.walkTopDown().filter { it.isFile && it.extension == "kt" }
    private val readsAppResources = Regex("""override fun getResources\(\)[^\n]*AppLocale\.appResources""")

    @Test
    fun theApplicationReadsTheAppResources() {
        assertTrue(
            "VelaApp.getResources must return AppLocale.appResources",
            readsAppResources.containsMatchIn(File(root, "VelaApp.kt").readText()),
        )
    }

    @Test
    fun everyServiceReadsTheAppResources() {
        val service = Regex("""class \w+\s*(?:\([^)]*\))?\s*:\s*Service\(\)""")
        val services = kotlin(root).filter { service.containsMatchIn(it.readText()) }.map { it.name }.sorted().toList()
        assertEquals(listOf("DownloadService.kt", "NavigationService.kt", "TimelineService.kt", "TransitGuideService.kt"), services)
        for (f in kotlin(root).filter { it.name in services }) {
            assertTrue(
                "${f.name}: a Service's own context is in the phone's language; override getResources with AppLocale.appResources",
                readsAppResources.containsMatchIn(f.readText()),
            )
        }
    }

    @Test
    fun carTextGoesThroughAppString() {
        val direct = Regex("""\b(?:carContext|ctx)\.(?:resources\.)?get(?:String|Text|QuantityString)\(|\bgetString\(\s*(?:app\.vela\.)?R\.string\.|CarToast\.makeText\(\s*\w+,\s*(?:app\.vela\.)?R\.string""")
        val car = kotlin(File(root, "car")).filter { it.name != "CarStrings.kt" }.toList()
        assertTrue("no car sources found", car.size > 5)
        for (f in car) {
            val hit = direct.find(f.readText())
            assertTrue("${f.name}: '${hit?.value}' reads the head unit's language; use carContext.appString", hit == null)
        }
    }
}
