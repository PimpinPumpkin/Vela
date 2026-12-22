package app.vela.core.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** [scan] gives the same matches as findAll, so a parser can switch to the one-matcher read without changing its output. */
class RegexScanTest {
    private val rec = Regex("<(?:\\w+:)?situationRecord\\b([^>]*)>(.*?)</(?:\\w+:)?situationRecord>", RegexOption.DOT_MATCHES_ALL)

    @Test fun sameGroupsAsFindAll() {
        val body = (1..500).joinToString("\n") { i -> "<d:situationRecord id=\"r$i\" xsi:type=\"d:Accident\">\n<v>$i</v>\n</d:situationRecord>" }
        val a = rec.findAll(body).map { it.groupValues }.toList()
        val b = rec.scan(body).map { it.groupValues }.toList()
        assertEquals(500, b.size)
        assertEquals(a, b)
        assertEquals(rec.findAll(body).map { it.value }.toList(), rec.scan(body).map { it.value }.toList())
    }

    @Test fun optionalGroupThatDidNotTakePartIsEmpty() {
        val hits = Regex("(a)(b)?").scan("a ab").toList()
        assertEquals(listOf("a", "a", ""), hits[0].groupValues)
        assertEquals(listOf("ab", "a", "b"), hits[1].groupValues)
    }

    @Test fun noMatchIsEmpty() {
        assertTrue(rec.scan("nothing here").none())
    }
}
