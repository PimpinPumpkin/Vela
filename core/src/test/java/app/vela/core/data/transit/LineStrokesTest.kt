package app.vela.core.data.transit

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which lines are drawn and where they lie. Meters east and north of a point near Davis; the stop distances are real lines'. */
class LineStrokesTest {
    private val k = 111_320.0
    private val kx = k * Math.cos(Math.toRadians(38.5))
    private fun line(name: String, color: String, metro: Boolean, gapM: Double, vararg p: Pair<Double, Double>) = Transitous.MapLine(
        p.map { LatLng(38.5 + it.second / k, -121.7 + it.first / kx) }, listOf(color), if (metro) Transitous.Kind.METRO else Transitous.Kind.TRAIN,
        refs = listOf(Transitous.LineRef(name, color, metro)), pieceM = gapM)
    private val red = line("A", "#ff0000", true, 900.0, 0.0 to 0.0, 900.0 to 0.0)
    private fun List<Transitous.MapLine>.colors() = flatMap { it.colors }.toSet()

    @Test fun colorsOnOneTrackLieSideBySideAtWholeSteps() {
        val out = LineStrokes.forDrawing(listOf(red, line("B", "#00ff00", true, 800.0, 0.0 to 4.0, 800.0 to 4.0), line("C", "#0000ff", true, 700.0, 0.0 to 8.0, 700.0 to 8.0)))
        assertEquals(setOf(0.0, 1.0, 2.0), out.map { Math.abs(it.slot) }.toSet())
        assertEquals(setOf("#ff0000", "#00ff00", "#0000ff"), out.colors())
        assertTrue("on the first line's track", out.all { l -> l.points.all { Math.abs((it.lat - 38.5) * k) < 0.5 } })
    }

    @Test fun aColorKeepsItsSideWhereTheTrackRunsTheOtherWay() {
        val back = line("A", "#ff0000", true, 900.0, 2200.0 to 0.0, 1300.0 to 0.0)
        val beside = line("B", "#00ff00", true, 900.0, 0.0 to 5.0, 860.0 to 5.0); val far = line("B", "#00ff00", true, 900.0, 1340.0 to 5.0, 2150.0 to 5.0)
        val slots = LineStrokes.forDrawing(listOf(red, back, beside, far)).filter { it.slot != 0.0 }
        // Told from the fixed heading: a stroke's side times the direction its own points run in.
        assertEquals(1, slots.map { Math.signum(it.slot) * Math.signum(it.points.last().lng - it.points.first().lng) }.toSet().size)
    }

    @Test fun bothBoresOfALineAreOneStrokeAndAnotherLineIsNot() {
        val west = line("A", "#ff0000", true, 900.0, 900.0 to 40.0, 0.0 to 40.0)
        assertEquals(1, LineStrokes.forDrawing(listOf(red, west)).size)
        assertEquals(2, LineStrokes.forDrawing(listOf(red, west.copy(colors = listOf("#0000ff"), refs = listOf(Transitous.LineRef("C", "#0000ff", true))))).size)
    }

    @Test fun trainsWithCloseStopsAreDrawnAndTheOthersOnlyWhereThereIsNothingElse() {
        val yamanote = line("JY", "#80c747", false, 1379.0, 0.0 to 300.0, 1379.0 to 300.0)
        val saikyo = line("JA", "#2dbc8f", false, 3676.0, 0.0 to 330.0, 3676.0 to 330.0)
        assertEquals(setOf("#ff0000", "#80c747"), LineStrokes.forDrawing(listOf(red, yamanote, saikyo)).colors())
        assertEquals(setOf("#2dbc8f"), LineStrokes.forDrawing(listOf(saikyo)).colors())
        assertEquals("metros switched off", setOf("#80c747"), LineStrokes.forDrawing(listOf(red, yamanote, saikyo), metro = false).colors())
        val through = line("TY", "#da0442", false, 900.0, 0.0 to 3.0, 900.0 to 3.0) // a railway's train on the metro's track
        val copy = line("9486711", "#9acd32", false, 1364.0, 0.0 to 335.0, 1364.0 to 335.0) // the same line from a feed of train numbers
        assertEquals(setOf("#ff0000", "#80c747"), LineStrokes.forDrawing(listOf(red, yamanote, through, copy)).colors())
    }
}
