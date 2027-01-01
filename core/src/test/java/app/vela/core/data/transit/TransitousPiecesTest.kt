package app.vela.core.data.transit

import app.vela.core.config.Calibration
import app.vela.core.config.CalibrationStore
import app.vela.core.data.OpenServiceDials
import app.vela.core.data.google.PolylineCodec
import app.vela.core.model.LatLng
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The piece rules for transit lines (SPEC 8, Lines on the map): one piece per line and stop pair,
 * the detour limit with its cut, and turn-backs. The two fixtures are `map/routes` replies for the
 * zoom-12 cells at 41.35,2.05 (west) and 41.35,2.10 (east) over Barcelona, captured 2026-12-15 and
 * trimmed to the pieces named in the tests.
 */
class TransitousPiecesTest {
    @After fun dialsBack() { OpenServiceDials.source = { CalibrationStore.latest } }

    private fun dials(vararg d: Pair<String, Double>) {
        val c = Calibration.DEFAULT.copy(tuning = d.toMap())
        OpenServiceDials.source = { c }
    }

    private fun fixture(name: String) = javaClass.getResourceAsStream("/transitous/$name")!!.bufferedReader().readText()
    private val west by lazy { fixture("routes-barcelona-west.json") }
    private val east by lazy { fixture("routes-barcelona-east.json") }
    private val westBox = doubleArrayOf(41.35, 2.05, 41.40, 2.10)
    private val eastBox = doubleArrayOf(41.35, 2.10, 41.40, 2.15)

    // Parent stations in the fixtures.
    private val tmb = "es-Transporte-metropolitano-de-Barcelona-(Bus-y-Metro)_P."
    private val santaEulaliaToMercatNou = "${tmb}6660118>${tmb}6660119"
    private val mercatNouToSantaEulalia = "${tmb}6660119>${tmb}6660118"
    private val universitatToCatalunya = "${tmb}6660125>${tmb}6660126"

    private fun dist(a: LatLng, b: LatLng): Double {
        val k = Math.cos(Math.toRadians(a.lat)) * 111_320.0
        return Math.hypot((a.lng - b.lng) * k, (a.lat - b.lat) * 111_320.0)
    }
    private fun longestHop(l: Transitous.MapLine) = (1 until l.points.size).maxOf { dist(l.points[it - 1], l.points[it]) }
    private fun l1(lines: List<Transitous.MapLine>) = lines.filter { l -> l.refs.any { it.name == "L1" } }
    private fun onPair(lines: List<Transitous.MapLine>, pair: String) = lines.filter { pair in it.pairs }

    @Test fun oneL1PiecePerStationPairAndNoRulerLine() {
        val lines = l1(Transitous.parseLines(east, eastBox))
        // As sent, Santa Eulalia to Mercat Nou is a 630 m piece and a 9.3 km one that jumps 3.2 km straight.
        for (pair in listOf(santaEulaliaToMercatNou, mercatNouToSantaEulalia)) {
            val piece = onPair(lines, pair).single()
            assertEquals(Transitous.REPAIR_NONE, piece.repair)
            assertTrue("${piece.pieceM}", piece.pieceM in 600.0..700.0)
        }
        for (l in lines) assertTrue("a ${longestHop(l)} m hop", longestHop(l) < 1000.0)
        // Universitat to Catalunya is in the reply only for its broken piece's hop across the cell;
        // cut down to its stops it lies east of the cell, which has nothing more to draw for it.
        assertTrue(onPair(lines, universitatToCatalunya).isEmpty())
    }

    @Test fun aPairWithOnlyABrokenPieceIsCutToTheTrackBetweenItsStops() {
        // Universitat to Catalunya, 435 m apart: the only piece is 16.3 km with a 6.6 km straight hop.
        val cut = onPair(Transitous.parseLines(east), universitatToCatalunya).single()
        assertEquals(Transitous.REPAIR_CUT, cut.repair)
        assertTrue("${cut.pieceM}", cut.pieceM in 400.0..600.0)
        assertTrue(longestHop(cut) < 1000.0)
        // The west cell has only the broken Santa Eulalia to Mercat Nou piece, which once cut lies
        // in the east cell.
        val westPiece = onPair(Transitous.parseLines(west), santaEulaliaToMercatNou).single()
        assertEquals(Transitous.REPAIR_CUT, westPiece.repair)
        assertTrue("${westPiece.pieceM}", westPiece.pieceM in 600.0..700.0)
        assertTrue(onPair(Transitous.parseLines(west, westBox), santaEulaliaToMercatNou).isEmpty())
    }

    @Test fun acrossCellsThePieceAsSentWins() {
        val both = l1(Transitous.pickPieces(Transitous.parseLines(west) + Transitous.parseLines(east)))
        for (pair in listOf(santaEulaliaToMercatNou, mercatNouToSantaEulalia)) {
            assertEquals(Transitous.REPAIR_NONE, onPair(both, pair).single().repair)
        }
        // Both cells hold the same broken Universitat to Catalunya piece: one copy is left once
        // equal stretches go (MapViewModel.publish).
        assertEquals(1, onPair(both, universitatToCatalunya).distinctBy { it.points }.size)
    }

    @Test fun aTurnBackAtAStopIsDropped() {
        // Gornal to Europa | Fira, 595 m apart, sent as 1,155 m: it runs 170 m past Europa and comes back.
        val gornal = Transitous.parseLines(east, eastBox).single { l -> l.refs.any { it.name == "L8" } }
        assertTrue("${gornal.pieceM}", gornal.pieceM < 900.0)
        assertEquals(7, gornal.refs.size)
        assertEquals(Transitous.Kind.METRO, gornal.kind)
        dials("transitLineTurnBack" to 0.0)
        val asSent = Transitous.parseLines(east, eastBox).single { l -> l.refs.any { it.name == "L8" } }
        assertTrue("${asSent.pieceM}", asSent.pieceM > 1100.0)
    }

    @Test fun withTheRulesOffTheBrokenPiecesAreBack() {
        // The turn-back rule alone also mends a jump that runs back along the line, so it goes too.
        dials("transitLinePieces" to 0.0, "transitLineDetour" to 0.0, "transitLineTurnBack" to 0.0)
        val lines = l1(Transitous.parseLines(east, eastBox))
        assertEquals(2, onPair(lines, santaEulaliaToMercatNou).size)
        assertTrue(lines.any { longestHop(it) > 3000.0 })
    }

    @Test fun withTheCutOffABrokenMetroPieceIsStraight() {
        dials("transitLineCutM" to 0.0)
        val straight = onPair(Transitous.parseLines(east), universitatToCatalunya).single()
        assertEquals(Transitous.REPAIR_STRAIGHT, straight.repair)
        assertEquals(2, straight.points.size)
    }

    // --- one piece, made up -----------------------------------------------------------------

    private fun enc(p: List<LatLng>) = PolylineCodec.encode(p).replace("\\", "\\\\")

    /** One route on one polyline between stops A and B, the way the service sends a stretch. */
    private fun piece(mode: String, p: List<LatLng>, source: String = "TIMETABLE"): String = """
      {"routes":[{"mode":"$mode","transitRoutes":[{"id":"1","shortName":"1","color":"d82233"}],"pathSource":"$source","segments":[{"from":0,"to":1,"polyline":0}]}],
       "polylines":[{"polyline":{"points":"${enc(p)}","precision":5},"routeIndexes":[0]}],
       "stops":[{"name":"A","stopId":"a1","parentId":"A","lat":${p.first().lat},"lon":${p.first().lng}},{"name":"B","stopId":"b1","lat":${p.last().lat},"lon":${p.last().lng}}]}
    """.trimIndent()

    private val a = LatLng(38.5449, -121.7405)
    private fun east(m: Double, from: LatLng = a) = LatLng(from.lat, from.lng + m / (111_320.0 * Math.cos(Math.toRadians(from.lat))))
    private fun north(m: Double, from: LatLng = a) = LatLng(from.lat + m / 111_320.0, from.lng)

    @Test fun aRealMetroShapeWithSparsePointsIsStillKept() {
        // #715: three points 1.4 km apart on a gentle bend; the spacing test would call it a chord.
        val shape = listOf(a, east(1400.0), north(300.0, east(2800.0)))
        val line = Transitous.parseLines(piece("SUBWAY", shape)).single()
        assertEquals(Transitous.REPAIR_NONE, line.repair)
        assertEquals(3, line.points.size)
        assertEquals(listOf("A>b1"), line.pairs) // B has no parent station: its own stop id
    }

    @Test fun aPieceThatWandersOffIsStraightForMetroAndLeftOutForTrains() {
        // 800 m between the stops, by way of a point 10 km off: no track to cut back to.
        val b = east(800.0)
        val shape = listOf(a, north(10_000.0, east(400.0)), b)
        val metro = Transitous.parseLines(piece("TRAM", shape)).single()
        assertEquals(Transitous.REPAIR_STRAIGHT, metro.repair)
        assertEquals(2, metro.points.size)
        assertTrue(dist(metro.points[0], a) < 1.0 && dist(metro.points[1], b) < 1.0)
        assertTrue(Transitous.parseLines(piece("REGIONAL_RAIL", shape)).isEmpty())
        // Inside the limit (2 times 800 m plus 500 m) a piece is drawn as sent.
        val bend = listOf(a, north(300.0, east(400.0)), b)
        assertEquals(Transitous.REPAIR_NONE, Transitous.parseLines(piece("REGIONAL_RAIL", bend)).single().repair)
    }

    @Test fun aRepairedPieceAwayFromTheBoxIsLeftOut() {
        // A piece that reached the box only through its stray point is all elsewhere once repaired.
        val shape = listOf(a, LatLng(0.0, 0.0), east(800.0))
        assertEquals(1, Transitous.parseLines(piece("SUBWAY", shape)).size)
        assertTrue(Transitous.parseLines(piece("SUBWAY", shape), doubleArrayOf(-1.0, -1.0, 1.0, 1.0)).isEmpty())
        assertEquals(1, Transitous.parseLines(piece("SUBWAY", shape), doubleArrayOf(38.0, -122.0, 39.0, -121.0)).size)
    }

    @Test fun aPieceThatRunsOnAndJumpsBackIsCut() {
        // Stops 600 m apart on a straight track; the piece runs on 3 km and jumps back to B.
        val b = east(600.0)
        val shape = (0..18).map { east(it * 200.0) } + b
        val cut = Transitous.cutToEnds(shape, 50.0)!!
        assertEquals(a, cut.first())
        assertTrue(dist(cut.last(), b) < 1.0)
        assertTrue(cut.zipWithNext().sumOf { (p, q) -> dist(p, q) } < 610.0)
        val line = Transitous.parseLines(piece("SUBWAY", shape)).single()
        assertEquals(Transitous.REPAIR_CUT, line.repair)
        // And the other way round: a jump from A to the end, then the track back through A to B.
        val back = listOf(a) + (0..18).map { east(-3000.0 + it * 200.0) }
        val cutBack = Transitous.cutToEnds(back, 50.0)!!
        assertTrue(dist(cutBack.first(), a) < 1.0)
        assertTrue(cutBack.zipWithNext().sumOf { (p, q) -> dist(p, q) } < 610.0)
        // With no other pass the stretch is the whole piece, which the caller then measures.
        assertEquals(3, Transitous.cutToEnds(listOf(a, north(5000.0), east(600.0)), 50.0)!!.size)
    }

    @Test fun turnBacksGoAndCornersStay() {
        // Out 300 m the wrong way along the track and back past the stop.
        val spur = listOf(a, east(-150.0), east(-300.0), east(-150.0), east(100.0), east(400.0))
        assertEquals(listOf(a, east(100.0), east(400.0)), Transitous.withoutTurnBacks(spur, 160.0))
        // A right angle and a 150 degree hairpin are track.
        val corner = listOf(a, east(300.0), north(300.0, east(300.0)))
        assertEquals(corner, Transitous.withoutTurnBacks(corner, 160.0))
        val hairpin = listOf(a, east(300.0), LatLng(east(300.0).lat + 100.0 / 111_320.0, east(300.0).lng - 173.0 / (111_320.0 * Math.cos(Math.toRadians(a.lat)))))
        assertEquals(3, Transitous.withoutTurnBacks(hairpin, 160.0).size)
        assertEquals(listOf(a, east(10.0)), Transitous.withoutTurnBacks(listOf(a, a, east(10.0), east(10.0)), 160.0))
    }

    // --- picking ----------------------------------------------------------------------------

    private val red = Transitous.LineRef("A", "#d82233", Transitous.Tier.SUBWAY)
    private val blue = Transitous.LineRef("B", "#0039a6", Transitous.Tier.SUBWAY)
    private fun stretch(refs: List<Transitous.LineRef>, pairs: List<String>, m: Double, repair: Int = Transitous.REPAIR_NONE) =
        Transitous.MapLine(listOf(a, east(m)), refs.mapNotNull { it.color }, Transitous.Kind.METRO, refs.map { it.name to it.color!! }, refs, pairs, m, repair)

    @Test fun aSharedStretchKeepsTheLinesItIsBestFor() {
        val shared = stretch(listOf(red, blue), listOf("S>T"), 600.0)
        val redOwn = stretch(listOf(red), listOf("S>T"), 590.0)
        val picked = Transitous.pickPieces(listOf(shared, redOwn))
        assertEquals(2, picked.size)
        assertEquals(listOf(blue), picked[0].refs)
        assertEquals(listOf("#0039a6"), picked[0].colors)
        assertEquals(listOf("B" to "#0039a6"), picked[0].labels)
        assertEquals(redOwn, picked[1])
    }

    @Test fun anAsSentPieceBeatsARepairedOneAndTheShortestWins() {
        val cut = stretch(listOf(red), listOf("S>T"), 500.0, Transitous.REPAIR_CUT)
        val straight = stretch(listOf(red), listOf("S>T"), 450.0, Transitous.REPAIR_STRAIGHT)
        val sent = stretch(listOf(red), listOf("S>T"), 640.0)
        val longer = stretch(listOf(red), listOf("S>T"), 650.0)
        assertEquals(listOf(sent), Transitous.pickPieces(listOf(cut, straight, longer, sent)))
        assertEquals(listOf(cut), Transitous.pickPieces(listOf(straight, cut)))
        // The other direction, another line and a stretch with no pair are not in the contest.
        val back = stretch(listOf(red), listOf("T>S"), 700.0)
        val other = stretch(listOf(blue), listOf("S>T"), 700.0)
        val bare = stretch(listOf(red), emptyList(), 900.0)
        assertEquals(listOf(sent, back, other, bare), Transitous.pickPieces(listOf(sent, longer, back, other, bare)))
    }
}
