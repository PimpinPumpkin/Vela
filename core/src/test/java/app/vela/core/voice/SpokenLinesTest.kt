package app.vela.core.voice

import app.vela.core.i18n.EnNavStrings
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The guidance lines of the pronunciation check (tools/pronunciation/guidance-lines.txt) as the
 * Piper voice is given them: [EnNavStrings.expandForSpeech], then [SpeechText.speechFragments],
 * then the semicolon PiperSynth.render puts after a fragment that ends in a letter or digit.
 * Writes build/pronunciation/spoken-lines.tsv for tools/pronunciation/listen_check.py: the line,
 * then each fragment and the pause after it (sentence, clause or end).
 */
class SpokenLinesTest {

    @Test fun `guidance lines reach the voice spelled out`() {
        val src = listOf(File("../tools/pronunciation/guidance-lines.txt"), File("tools/pronunciation/guidance-lines.txt"))
            .first { it.exists() }
        val lines = src.readLines().filter { it.isNotBlank() && !it.startsWith("#") }
        val out = File("build/pronunciation").apply { mkdirs() }.resolve("spoken-lines.tsv")
        val rows = lines.map { line ->
            val spoken = EnNavStrings.expandForSpeech(line)
            assertTrue(spoken, !ABBREVIATION.containsMatchIn(spoken))
            val frags = SpeechText.speechFragments(spoken, SENTENCE, CLAUSE).map { (text, gap) ->
                val said = if (text.lastOrNull()?.isLetterOrDigit() == true) "$text;" else text
                val pause = when (gap) { SENTENCE -> "sentence"; CLAUSE -> "clause"; else -> "end" }
                "$said\t$pause"
            }
            (listOf(line) + frags).joinToString("\t")
        }
        out.writeText(rows.joinToString("\n", postfix = "\n"))
    }

    private companion object {
        const val SENTENCE = 2f
        const val CLAUSE = 1f
        /** What the voice must never see: a road abbreviation, a route code, a clock time. */
        val ABBREVIATION = Regex("""\b(St|Ave|Blvd|Rd|Dr|Hwy|Pkwy|NW|NE|SW|SE|[A-Z]{1,2}-\d+)\b|\d:\d""")
    }
}
