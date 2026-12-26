package app.vela

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Nothing runs with a half made object. Kotlin makes properties and runs `init` blocks from top to
 * bottom and tells only of direct reads: a coroutine started from an `init` block, or a function it
 * calls, meets every property declared below as null, and a `by lazy` one ends the app
 * ("getValue() on a null object reference").
 *
 * The rule is wider than the fault, so that it needs no search: an `init` block that starts work or
 * calls functions of its class stands below all properties that are made.
 */
class InitOrderTest {
    private val starts = Regex("""\b(launch|launchIn|async|stateIn|shareIn|thread|Thread|execute|submit|schedule\w*|post|postDelayed|register\w*|collect|follow)\b\s*[({]""")
    /** Null, zero and the like are what such a property holds before it is made. */
    private val plain = Regex("""=\s*(null|true|false|-?[\d_.]+[LfF]?|"[^"]*"|(Double|Float)\.NaN)\s*(//.*)?$|\bconst\b|\blateinit\b""")

    internal fun faults(name: String, text: String): List<String> {
        val lines = text.lines()
        fun pad(l: String) = l.length - l.trimStart().length
        fun note(l: String) = l.trimStart().let { it.startsWith("//") || it.startsWith("*") || it.startsWith("/*") }
        val out = ArrayList<String>()
        for ((i, l) in lines.withIndex()) {
            if (note(l)) continue
            val block = l.trimStart().startsWith("init {")
            val p = " ".repeat(pad(l))
            // A property whose own making starts work: `val job = scope.launch {`, `val x = flow.stateIn(`. A lazy or stored one does not run yet.
            val made = !block && p.isNotEmpty() && Regex("""^ +(?:[\w@()"]+ )*va[lr] \w+[^={]*= [\w.]*\b(launch|launchIn|async|thread)\b\s*[({]""").containsMatchIn(l) && lines.take(i).lastOrNull { it.isNotBlank() && !note(it) && pad(it) < pad(l) }?.contains(Regex("""\b(class|object)\b""")) == true
            if (!block && !made) continue
            val end = if (l.count { it == '{' } == l.count { it == '}' }) i else (i + 1 until lines.size).first { lines[it].startsWith("$p}") }
            val body = lines.subList(i, end + 1).filterNot(::note).joinToString("\n")
            val from = (i downTo 0).firstOrNull { lines[it].isNotBlank() && !note(lines[it]) && pad(lines[it]) < pad(l) && !lines[it].trimStart().startsWith(")") } ?: 0
            val to = (end + 1 until lines.size).firstOrNull { lines[it].isNotBlank() && !note(lines[it]) && pad(lines[it]) < pad(l) } ?: lines.size
            val fn = Regex("""^$p(?:[\w@()"]+ )*fun (\w+)\(""")
            val own = lines.subList(from, to).mapNotNull { fn.find(it)?.groupValues?.get(1) }.toSet()
            if (!made && !starts.containsMatchIn(body) && Regex("""(?<![\w.])(\w+)\(""").findAll(body).none { it.groupValues[1] in own }) continue
            val prop = Regex("""^$p(?:@?[\w.()"]+ )*va[lr] [^=]*?(=(?!=)|\bby\b)""")
            for (k in end + 1 until to) if (prop.containsMatchIn(lines[k]) && " get()" !in lines[k] && !plain.containsMatchIn(lines[k])) out += "$name: line ${i + 1} runs before line ${k + 1} is made: ${lines[k].trim().take(90)}"
        }
        return out
    }

    @Test
    fun whatStartsWorkStandsBelowWhatItCanReach() {
        val roots = listOf("app/src/main/java", "core/src/main/java").map { listOf(File(it), File("../$it")).first { f -> f.isDirectory } }
        val files = roots.flatMap { r -> r.walkTopDown().filter { it.extension == "kt" }.toList() }
        assertTrue(files.size > 500)
        assertEquals(emptyList<String>(), files.flatMap { faults(it.name, it.readText()) })
    }

    @Test
    fun thePatternIsSeen() {
        val bad = "class A {\n    init {\n        scope.launch(Dispatchers.IO) { read() }\n    }\n    private fun read() = trips.size\n    private val trips by lazy { load() }\n    private var n = 0\n}\n"
        assertEquals(listOf("A.kt: line 2 runs before line 6 is made: private val trips by lazy { load() }"), faults("A.kt", bad))
        assertEquals(1, faults("A.kt", bad.replace("scope.launch(Dispatchers.IO) { read() }", "read()")).size)
        val good = "class A {\n    private val trips by lazy { load() }\n    private fun read() = trips.size\n    init { read() }\n}\n"
        assertEquals(emptyList<String>(), faults("A.kt", good))
    }
}
