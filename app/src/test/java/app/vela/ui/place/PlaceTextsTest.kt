package app.vela.ui.place

import app.vela.core.phototext.TranslatedLines
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The texts of a place in another language: which are sent, once and together, and what a tap does. */
class PlaceTextsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val japanese = "地元で人気のラーメン専門店です。毎朝スープを仕込んでいます。"
    private val russian = "Семейная пекарня в центре города, свежий хлеб каждое утро."
    private val requests = ArrayList<String>()
    private val kept by lazy { TranslatedLines(File(tmp.root, "lines.json")) }

    private fun texts(scope: CoroutineScope, to: String = "en", reply: (String) -> String?) = PlaceTexts(
        scope, to,
        newEngine = { onLanguage -> PageEngine(listOf(LineEngine("fake", 950, 40) { joined -> requests += joined; onLanguage("ja"); reply(joined) })) },
        kept = { kept }, scrolling = { false }, settleMs = 0,
    )

    private val english: (String) -> String? = { joined -> joined.split('\n').joinToString("\n") { "English ${it.length}" } }

    @Test fun `other languages are told from the app's`() {
        listOf(
            japanese, russian,
            "동네에서 사랑받는 빵집입니다. 매일 아침 빵을 굽습니다.",
            "本店每天早上现做面条，欢迎大家光临品尝。",
            "Nous vous proposons une cuisine maison avec des produits de la région.",
            "Gemütliches Café mit hausgemachten Kuchen und Frühstück für die ganze Familie.",
            "Panadería familiar con pan recién hecho para el desayuno y la merienda.",
        ).forEach { assertTrue(it, DescriptionPolicy.lines(it).isNotEmpty()) }
        val english = "We are a family bakery and the bread is fresh every day."
        assertTrue(DescriptionPolicy.lines(english).isEmpty())
        assertEquals(listOf(english), DescriptionPolicy.lines(english, "de"))
        assertEquals(listOf(english), DescriptionPolicy.lines(english, "ja"))
        assertTrue(DescriptionPolicy.lines(japanese, "ja").isEmpty())
    }

    @Test fun `text in the app's language, names and short texts send nothing`() = runBlocking {
        val t = texts(this, reply = english)
        for (s in listOf("Community grocery store offering local organic produce.", "Ramen Jiro", "ラーメン", "+81 3-1234-5678")) t.want(s, auto = true)
        t.awaitDone()
        assertTrue(requests.isEmpty())
    }

    @Test fun `all texts go in one request and a tap swaps both ways`() = runBlocking {
        val t = texts(this, reply = english)
        val own = "We are open for you and the food is great."
        val owner = "$japanese\n$own"
        for (s in listOf(japanese, owner, russian)) t.want(s, auto = true)
        t.awaitDone()
        assertEquals(1, requests.size)
        // The mixed text keeps its English line, which was never sent.
        assertEquals("English ${japanese.length}\n$own", t.translation(owner)?.text)
        assertEquals("ja", t.translation(japanese)?.language)
        t.toggle(japanese, auto = true)
        assertFalse(t.showing(true))
        t.toggle(japanese, auto = true)
        assertTrue(t.showing(true))
        t.awaitDone()
        assertEquals(1, requests.size)
    }

    @Test fun `switched off nothing is asked until the tap, and a kept answer never again`() = runBlocking {
        val t = texts(this, reply = english)
        t.want(japanese, auto = false)
        t.awaitDone()
        assertTrue(requests.isEmpty())
        t.toggle(japanese, auto = false)
        t.awaitDone()
        assertEquals(1, requests.size)
        assertTrue(t.showing(false))
        val again = texts(this, reply = english)
        again.want(japanese, auto = true)
        again.awaitDone()
        assertEquals(1, requests.size)
        assertEquals("English ${japanese.length}", again.translation(japanese)?.text)
        assertEquals("ja", again.translation(japanese)?.language)
    }

    @Test fun `a failed request waits for a tap and an unchanged reply offers no line`() = runBlocking {
        var up = false
        val t = texts(this) { if (up) it else null }
        t.want(japanese, auto = true)
        t.awaitDone()
        t.want(japanese, auto = true)
        t.awaitDone()
        assertEquals(1, requests.size)
        assertTrue(t.offers(japanese))
        up = true
        t.toggle(japanese, auto = true)
        t.awaitDone()
        assertEquals(2, requests.size)
        assertNull(t.translation(japanese))
        assertFalse(t.offers(japanese))
    }

    @Test fun `the engines say which language it was`() {
        assertEquals("fr", PageTranslation.parseGoogleLanguage("""[[["Our brunch is back","Notre brunch est de retour",null,null,1]],null,"fr"]"""))
        assertNull(PageTranslation.parseGoogleLanguage("""[[["a","b"]]]"""))
    }
}
