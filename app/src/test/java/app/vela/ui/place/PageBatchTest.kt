package app.vela.ui.place

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PageBatchTest {
    @Test fun planKeepsOrderCharAndLineCaps() {
        val lines = List(10) { "x".repeat(10) + it }
        val p = PageBatching.plan(lines, 40, 100)
        assertTrue(p.batches.all { b -> b.sumOf { it.length } + b.size - 1 <= 40 })
        assertEquals(lines, p.batches.flatten())
        assertEquals(listOf(3, 3, 3, 1), PageBatching.plan(lines, 1000, 3).batches.map { it.size })
    }

    @Test fun overlongLineGoesToOversize() {
        val p = PageBatching.plan(listOf("short one", "y".repeat(60), "short two"), 50, 10)
        assertEquals(listOf("y".repeat(60)), p.oversize)
        assertEquals(listOf(listOf("short one", "short two")), p.batches)
    }

    @Test fun splitNeedsTheSameLineCount() {
        assertEquals(listOf("a", "b"), PageBatching.split("a  \nb\n".replace("\\n", "\n"), 2))
        assertNull(PageBatching.split("a\nb\nc", 2))
    }

    private fun engine(name: String, max: Int = 1000, run: suspend (String) -> String?) = LineEngine(name, max, 40, run = run)

    @Test fun batchAnswersEveryLineAndUnchangedIsNull() = runBlocking {
        val e = PageEngine(listOf(engine("bing") { it.split('\n').joinToString("\n") { l -> if (l == "same") l else l.uppercase() } }))
        val got = HashMap<String, String?>()
        val failed = e.run(listOf("un", "deux", "same")) { got.putAll(it) }
        assertTrue(failed.isEmpty())
        assertEquals("UN", got["un"]); assertEquals("DEUX", got["deux"]); assertNull(got["same"])
        assertTrue(got.containsKey("same"))
    }

    @Test fun failedEngineIsDroppedOnceForThePage() = runBlocking {
        var bing = 0
        var google = 0
        val e = PageEngine(
            listOf(engine("bing", 20) { bing++; null }, engine("google") { google++; it.uppercase() }),
            concurrency = 1,
        )
        val got = HashMap<String, String?>()
        // 6 lines of 8 chars: Bing's 20-char cap makes 3 batches, yet Bing is asked once (concurrency 1 serializes them).
        val lines = List(6) { "abcdef$it" + "z" }
        val failed = e.run(lines) { got.putAll(it) }
        assertTrue(failed.isEmpty())
        assertEquals(1, bing)
        assertEquals("google", e.engineName)
        assertEquals(6, got.size)
        assertTrue(google >= 1)
        // A later request on the same page goes straight to Google.
        e.run(listOf("later line")) { got.putAll(it) }
        assertEquals(1, bing)
    }

    @Test fun mergedLinesAreSplitInHalves() = runBlocking {
        var calls = 0
        // The engine merges any batch of more than two lines into one line.
        val e = PageEngine(listOf(engine("bing") { t -> calls++; val l = t.split('\n'); if (l.size > 2) l.joinToString(" ") { it.uppercase() } else l.joinToString("\n") { it.uppercase() } }))
        val got = HashMap<String, String?>()
        val failed = e.run(listOf("a1", "b2", "c3", "d4", "e5"), { got.putAll(it) })
        assertTrue(failed.isEmpty())
        assertEquals(listOf("A1", "B2", "C3", "D4", "E5"), listOf("a1", "b2", "c3", "d4", "e5").map { got[it] })
        assertTrue(calls > 1)
    }

    @Test fun oversizeLineMovesOnWithoutDroppingTheEngine() = runBlocking {
        val e = PageEngine(listOf(engine("bing", 30) { it.uppercase() }, engine("google") { "G:" + it }))
        val got = HashMap<String, String?>()
        val long = "l".repeat(60)
        val failed = e.run(listOf("short", long)) { got.putAll(it) }
        assertTrue(failed.isEmpty())
        assertEquals("SHORT", got["short"])
        assertEquals("G:$long", got[long])
        assertEquals("bing", e.engineName)
    }

    @Test fun slowEngineIsDroppedWhenAnotherCanTakeOver() = runBlocking {
        val slow = LineEngine("bing", 1000, 40, timeoutMs = 50) { kotlinx.coroutines.delay(2000); it.uppercase() }
        val e = PageEngine(listOf(slow, engine("google") { "G:" + it }))
        val got = HashMap<String, String?>()
        assertTrue(e.run(listOf("un deux")) { got.putAll(it) }.isEmpty())
        assertEquals("G:un deux", got["un deux"])
        assertEquals("google", e.engineName)
    }

    @Test fun lastEngineHasNoTimeout() = runBlocking {
        val slow = LineEngine("bing", 1000, 40, timeoutMs = 20) { kotlinx.coroutines.delay(150); it.uppercase() }
        val e = PageEngine(listOf(slow))
        val got = HashMap<String, String?>()
        assertTrue(e.run(listOf("un deux")) { got.putAll(it) }.isEmpty())
        assertEquals("UN DEUX", got["un deux"])
    }

    @Test fun everyEngineFailingReturnsTheLines() = runBlocking {
        val e = PageEngine(listOf(engine("bing") { null }, engine("google") { null }))
        val failed = e.run(listOf("a1", "b2")) { }
        assertEquals(setOf("a1", "b2"), failed.toSet())
        assertEquals("none", e.engineName)
    }

    @Test fun markersDoNotCountAsText() {
        assertTrue(PageTranslatePolicy.translatable("<a0>Sushi (</a0> <a1>Begriffsklärung</a1> <a2>)Bitte schauen Sie hier nach</a2>"))
        assertFalse(PageTranslatePolicy.translatable("<a0>12</a0> <a1>€</a1>"))
        assertEquals("Sushi ( Begriffsklärung", PageTranslatePolicy.plain("<a0>Sushi (</a0> <a1>Begriffsklärung</a1>"))
    }

    @Test fun englishTextIsLeftAlone() {
        assertTrue(PageTranslatePolicy.select(listOf("Please contact us and we will reply to you")).isEmpty())
        assertEquals(1, PageTranslatePolicy.select(listOf("Veuillez nous contacter pour une réservation")).size)
    }

    @Test fun languageAttributeDecidesFirst() {
        assertTrue(PageTranslatePolicy.looksForeign("The hotel is very nice and the room was clean and big", "de"))
        assertFalse(PageTranslatePolicy.looksForeign("Das Zimmer ist nicht gross und die Betten sind mit Stoff", "en-US"))
        assertTrue(PageTranslatePolicy.looksForeign("Das Zimmer ist nicht gross und die Betten sind mit Stoff bitte wir", ""))
        assertTrue(PageTranslatePolicy.looksForeign("営業時間は午前十一時から午後十時までです", "en"))
        assertFalse(PageTranslatePolicy.looksForeign("anything at all here in text", "x-default"))
    }

    @Test fun anotherReadersLanguage() {
        assertFalse(PageTranslatePolicy.looksForeign("Das Zimmer ist nicht gross und die Betten sind mit Stoff", "de", "de"))
        assertTrue(PageTranslatePolicy.looksForeign("Please contact us and we will reply to you", "en", "de"))
        assertTrue(PageTranslatePolicy.looksForeign("Please contact us and we will reply to you", "", "ja"))
        assertEquals(1, PageTranslatePolicy.select(listOf("Please contact us and we will reply to you"), "de").size)
    }

    @Test fun googleReplyIsItsJoinedSegments() {
        val reply = """[[["Our Brunch is back! ","Notre Brunch est de retour ! ",null,null,3],["Remember to book.","Pensez a reserver.",null,null,3]],null,"fr"]"""
        assertEquals("Our Brunch is back! Remember to book.", PageTranslation.parseGoogle(reply))
        assertNull(PageTranslation.parseGoogle("not json"))
    }
}
