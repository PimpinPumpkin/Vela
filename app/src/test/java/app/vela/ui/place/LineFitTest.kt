package app.vela.ui.place

import app.vela.core.model.TransitLine
import app.vela.core.model.TransitMode
import org.junit.Assert.assertEquals
import org.junit.Test

/** Which lines a trip's card shows on its one row. */
class LineFitTest {
    private fun s(name: String) = TransitLine(name, TransitMode.TRAIN, networkIcon = "https://maps.gstatic.com/s.svg")
    private fun names(vararg lines: TransitLine) = lineRuns(lines.toList()).map { run -> run.map { it.name } }

    @Test fun `a regional train and the S-Bahn are two badges`() =
        assertEquals(listOf(listOf("RE2"), listOf("S3", "S5")), names(TransitLine("RE2", TransitMode.TRAIN), s("S3"), s("S5")))

    @Test fun wrappingHonorsNameCountAndLetterLimit() {
        val lines = List(5) { s("S5") } + s("a".repeat(22)) + s("S2")
        assertEquals(listOf(4, 2, 1), lineRuns(lines, wrap = true).map { it.size })
        assertEquals(listOf(lines), lineRuns(lines))
    }

    /** 20 for a ride's mark, 30 for each line. */
    private fun fit(room: Int, vararg choices: Int) =
        fitLines(choices.toList(), room.toFloat()) { counts -> counts.sumOf { 20 + it * 30 }.toFloat() }

    @Test fun `everything shows when there is room`() = assertEquals(listOf(1, 5), fit(400, 1, 5))

    @Test fun `what does not fit is left out, last choices first`() = assertEquals(listOf(1, 2), fit(130, 1, 5))

    @Test fun `each ride gets a line before any gets a second`() = assertEquals(listOf(2, 1), fit(130, 4, 4))

    @Test fun `a ride with no room keeps its mark`() {
        assertEquals(listOf(1, 0), fit(75, 2, 2))
        assertEquals(listOf(0, 0), fit(10, 2, 2))
    }
}
