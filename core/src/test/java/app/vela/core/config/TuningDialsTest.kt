package app.vela.core.config

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The tuning dials (SPEC 11.5): how [Calibration.tune] picks a value, and the SPEC table against
 * the keys the `:core` and `:app` sources read.
 */
class TuningDialsTest {
    @After fun noOverride() {
        TuneOverride.reader = null
    }

    private val bundle = Calibration.DEFAULT.copy(tuning = mapOf("a" to 2.0, "b" to Double.NaN))

    @Test fun withNoOverrideTheBundleThenTheDefault() {
        assertEquals(2.0, bundle.tune("a", 1.0), 0.0)
        assertEquals(1.0, bundle.tune("missing", 1.0), 0.0)
        assertEquals(1.0, bundle.tune("b", 1.0), 0.0) // not a number: the default
    }

    @Test fun theAdbOverrideComesFirst() {
        TuneOverride.reader = { key -> mapOf("a" to 5.0, "missing" to 7.0, "c" to Double.POSITIVE_INFINITY)[key] }
        assertEquals(5.0, bundle.tune("a", 1.0), 0.0)
        assertEquals(7.0, bundle.tune("missing", 1.0), 0.0)
        assertEquals(1.0, bundle.tune("b", 1.0), 0.0) // no override and the bundle's is not a number
        assertEquals(3.0, bundle.copy(tuning = mapOf("c" to 3.0)).tune("c", 1.0), 0.0) // an infinite override is skipped
    }

    // ---- The table ----

    private val root = listOf(File(".."), File(".")).first { File(it, "SPEC.md").exists() }

    private class Read(val key: String, val local: Boolean, val where: String)

    /**
     * Every dial read in the main sources. A read is a call of `tune`, `AppTune.value`, `.on`,
     * `.localOn`, `.local` or `.text`, or of a wrapper that forwards its key to one (`dial`,
     * `switch` and `ageMs` in the dial helpers, `tuneOn` in MapViewModel), with a string literal
     * for its key. A read whose key
     * is not a literal must be one of [forwarded]; anything else fails, so a new wrapper or a
     * built key is handled here on purpose.
     */
    private fun reads(): List<Read> {
        val call = Regex("""(?<![\w])(tune|dial|tuneOn|switch|ageMs|AppTune\.(?:value|on|localOn|local|text))\(\s*(?:"([^"]*)"|([^\s,)]+))""")
        val declaration = Regex("""fun\s+(?:[\w.<>]+\.)?$""")
        val out = mutableListOf<Read>()
        val unknown = mutableListOf<String>()
        for (module in listOf("core", "app")) {
            val src = File(root, "$module/src")
            val sets = src.listFiles { f -> f.isDirectory && f.name != "test" && f.name != "androidTest" }.orEmpty()
            for (file in sets.flatMap { it.walkTopDown().filter { f -> f.extension == "kt" || f.extension == "java" } }) {
                file.readLines().forEachIndexed { i, line ->
                    val t = line.trimStart()
                    if (t.startsWith("//") || t.startsWith("*") || t.startsWith("/*")) return@forEachIndexed
                    for (m in call.findAll(line)) {
                        if (declaration.containsMatchIn(line.substring(0, m.range.first))) continue
                        val reader = m.groupValues[1]
                        val local = reader.endsWith(".local") || reader.endsWith(".localOn") || reader.endsWith(".text")
                        val where = "${file.name}:${i + 1}"
                        val literal = m.groups[2]?.value
                        if (literal != null) {
                            out += Read(literal, local, where)
                            continue
                        }
                        val keys = forwarded(file, line, m.groupValues[3])
                        if (keys == null) unknown += "$where: ${t.take(120)}" else keys.forEach { out += Read(it, local, where) }
                    }
                }
            }
        }
        assertTrue("A dial read whose key is not a string literal. Pass the key as a literal, or handle it in " +
            "TuningDialsTest.forwarded:\n" + unknown.joinToString("\n"), unknown.isEmpty())
        return out
    }

    /** A read whose key is not a literal: no keys for a wrapper that forwards its own parameter
     *  (its callers are matched as reads), the keys behind a named constant or a key builder, null
     *  for anything else. */
    private fun forwarded(file: File, line: String, arg: String): List<String>? = when {
        // AppTune's own readers, the dial helpers and MapViewModel's `tuneOn` pass their `key` on.
        arg == "key" && file.name == "AppTune.kt" -> emptyList()
        arg == "key" && file.name == "RecheckDials.kt" && "fun Calibration.dial(" in line -> emptyList()
        arg == "key" && file.name in DIAL_HELPERS &&
            Regex("""fun (Calibration|TuneRead)\.(dial|switch|ageMs)\(""").containsMatchIn(line) -> emptyList()
        arg == "key" && file.name == "MapViewModel.kt" && "fun tuneOn(" in line -> emptyList()
        // CarReadiness reads its switch through a constant.
        arg == "SWITCH" && file.name == "CarReadiness.kt" ->
            listOfNotNull(Regex("""const val SWITCH = "(\w+)"""").find(file.readText())?.groupValues?.get(1))
        // ModeEtaDials builds its key from the travel mode: the `modeEta` literals in its `key()`.
        arg.startsWith("key(") && file.name == "MapAskDials.kt" ->
            Regex(""""(modeEta\w+)"""").findAll(file.readText()).map { it.groupValues[1] }.distinct().toList()
        // FixAge.ageMs is a fix's age, not a dial.
        "FixAge.ageMs(" in line -> emptyList()
        else -> null
    }

    private val DIAL_HELPERS = setOf("DirectionsDials.kt", "FanoutDials.kt", "OpenServiceDials.kt", "MapAskDials.kt", "VoiceDials.kt", "NamingDials.kt", "StartJoin.kt", "PoorStart.kt")

    private class Row(val key: String, val reach: String, val line: String)

    private fun table(): List<Row> {
        val spec = File(root, "SPEC.md").readLines()
        val at = spec.indexOfFirst { it.startsWith("### 11.5 ") }
        assertTrue("SPEC.md has no section 11.5", at >= 0)
        val head = (at until spec.size).first { spec[it].startsWith("| Key |") }
        return spec.drop(head + 2).takeWhile { it.startsWith("|") }.map { line ->
            val cells = line.trim().removePrefix("|").removeSuffix("|").split("|").map { it.trim() }
            assertEquals("SPEC 11.5 row needs 6 cells: $line", 6, cells.size)
            val key = Regex("""^`(\w+)`$""").find(cells[0])?.groupValues?.get(1)
            assertTrue("SPEC 11.5 row's key is not one `name`: $line", key != null)
            Row(key!!, cells[3], line)
        }
    }

    @Test fun everyDialReadIsInTheSpecTableAndEveryRowIsRead() {
        val reads = reads().groupBy { it.key }
        val rows = table()
        assertTrue("found no dial reads; did the source layout move?", reads.size > 50)
        val problems = mutableListOf<String>()
        for (k in (reads.keys - rows.map { it.key }.toSet()).sorted()) {
            problems += "no row in SPEC 11.5 for `$k`, read at ${reads.getValue(k).joinToString { it.where }}"
        }
        for (k in (rows.map { it.key }.toSet() - reads.keys).sorted()) problems += "nothing reads SPEC 11.5's row `$k`"
        for (r in rows) {
            val read = reads[r.key] ?: continue
            // remote+adb when any read takes the bundle; adb-only when every read is AppTune.local, localOn or text.
            val want = if (read.any { !it.local }) "remote+adb" else "adb-only"
            if (r.reach != want) problems += "SPEC 11.5's Reach for `${r.key}` is ${r.reach}, the code says $want"
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    @Test fun theSpecTableIsSortedByKeyWithOneRowEach() {
        val keys = table().map { it.key }
        assertEquals("SPEC 11.5 has a key twice", keys.size, keys.toSet().size)
        val sorted = keys.sortedWith(String.CASE_INSENSITIVE_ORDER)
        val first = keys.indices.firstOrNull { keys[it] != sorted[it] }
        assertTrue("SPEC 11.5 rows are sorted by key with case ignored: `${first?.let { keys[it] }}` is out of place", first == null)
    }
}
