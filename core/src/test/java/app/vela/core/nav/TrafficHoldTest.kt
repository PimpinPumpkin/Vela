package app.vela.core.nav

import app.vela.core.model.TrafficSpan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The congestion near the car holds steady across rechecks (SPEC 4.6, Rechecks and faster
 * routes): a stretch left out of one answer stays, a worse one shows at once, a lower one eases a
 * level at a time, and one left out twice in a row clears. Positions are meters along the line.
 */
class TrafficHoldTest {
    private val line = Any()

    private fun levelAt(spans: List<TrafficSpan>, m: Double): Int =
        spans.filter { m >= it.startMeters && m < it.startMeters + it.lengthMeters }.maxOfOrNull { it.level } ?: 0

    private fun span(level: Int, from: Double, to: Double) = TrafficSpan(level, from, to - from)

    /** One recheck from the car at [at] with the window [TrafficHold.NEAR_M] long. */
    private fun TrafficHold.at(at: Double, shown: List<TrafficSpan>, fresh: List<TrafficSpan>, slow: Boolean = false) =
        step(line, shown, fresh, at, at + TrafficHold.NEAR_M, if (slow) at + TrafficHold.CRAWL_M else at)

    // Google's answers a minute or so apart for one jam ahead of a car crawling 50 m between them:
    // 1, 2, 0, 3, 6, 1 and 5 stretches, each (level, from, to) in meters ahead of the car.
    private val flips = listOf(
        listOf(Triple(2, 0, 500)),
        listOf(Triple(1, 0, 150), Triple(3, 300, 600)),
        emptyList(),
        listOf(Triple(3, 50, 250), Triple(1, 400, 500), Triple(2, 700, 800)),
        listOf(Triple(1, 0, 100), Triple(2, 150, 250), Triple(1, 300, 350), Triple(2, 400, 450), Triple(1, 500, 550), Triple(3, 600, 700)),
        listOf(Triple(1, 700, 900)),
        listOf(Triple(2, 0, 100), Triple(1, 150, 200), Triple(2, 300, 400), Triple(1, 500, 600), Triple(3, 700, 800)),
    )

    private fun answer(k: Int): List<TrafficSpan> {
        val car = k * 50.0
        return flips[k].map { (l, a, b) -> span(l, car + a, car + b) }
    }

    /** The level 50 m ahead of the car after each recheck of [flips]. */
    private fun underTheCar(hold: TrafficHold?, slow: Boolean = false): List<Int> {
        var shown = emptyList<TrafficSpan>()
        return flips.indices.map { k ->
            val car = k * 50.0
            shown = hold?.at(car, shown, answer(k), slow)?.spans ?: answer(k)
            levelAt(shown, car + 50.0)
        }
    }

    @Test fun theFlipSequenceHoldsUnderTheCar() {
        assertEquals(listOf(1, 2, 0, 3, 6, 1, 5), flips.map { it.size })
        // Replaced whole, the road just ahead goes clear twice and drops two levels once.
        assertEquals(listOf(2, 1, 0, 3, 1, 0, 2), underTheCar(null))
        // Held: the empty answer changes nothing, 3 eases to 2, and the stretch left out by two
        // answers in a row clears.
        assertEquals(listOf(2, 1, 1, 3, 2, 0, 2), underTheCar(TrafficHold()))
        // With the car crawling, a stretch at its bumper is never left out.
        assertEquals(listOf(2, 1, 1, 3, 2, 3, 2), underTheCar(TrafficHold(), slow = true))
    }

    @Test fun anEmptyAnswerKeepsEveryStretchNearTheCarAndSaysSo() {
        val hold = TrafficHold()
        val first = hold.at(50.0, listOf(span(2, 50.0, 500.0)), answer(1))
        val empty = hold.at(100.0, first.spans, emptyList())
        assertEquals(listOf(span(1, 100.0, 200.0), span(3, 350.0, 650.0)), empty.spans)
        assertEquals(2, empty.held)
        assertEquals(0, empty.eased)
    }

    @Test fun aJamThatClearsGoesAfterTwoAnswersInARow() {
        val hold = TrafficHold()
        val shown = listOf(span(3, 200.0, 600.0))
        val once = hold.at(0.0, shown, emptyList())
        assertEquals(shown, once.spans)
        assertEquals(1, once.held)
        val twice = hold.at(40.0, once.spans, emptyList())
        assertEquals(emptyList<TrafficSpan>(), twice.spans)
        assertEquals(0, twice.held)
        assertEquals(emptyList<TrafficHold.Miss>(), twice.misses)
    }

    @Test fun aStretchReportedAgainStartsItsCountOver() {
        val hold = TrafficHold()
        val shown = listOf(span(2, 200.0, 600.0))
        val left = hold.at(0.0, shown, emptyList())
        val back = hold.at(20.0, left.spans, shown)
        assertEquals(emptyList<TrafficHold.Miss>(), back.misses)
        val leftAgain = hold.at(40.0, back.spans, emptyList())
        assertEquals(shown, leftAgain.spans)
        assertEquals(1, leftAgain.held)
    }

    @Test fun aJamThatWorsensShowsAtOnce() {
        val hold = TrafficHold()
        val worse = hold.at(0.0, listOf(span(1, 200.0, 600.0)), listOf(span(3, 250.0, 700.0)))
        assertEquals(listOf(span(1, 200.0, 250.0), span(3, 250.0, 700.0)), worse.spans)
        // The 50 m the answer left out is held at its level; nothing was eased.
        assertEquals(1, worse.held)
        assertEquals(0, worse.eased)
        val fresh = hold.at(0.0, listOf(span(1, 200.0, 600.0)), listOf(span(3, 200.0, 600.0)))
        assertEquals(listOf(span(3, 200.0, 600.0)), fresh.spans)
        assertEquals(0, fresh.held + fresh.eased)
    }

    @Test fun aStretchReportedLowerEasesALevelPerRecheck() {
        val hold = TrafficHold()
        val severe = listOf(span(3, 200.0, 600.0))
        val moderate = listOf(span(1, 200.0, 600.0))
        val first = hold.at(0.0, severe, moderate)
        assertEquals(listOf(span(2, 200.0, 600.0)), first.spans)
        assertEquals(1, first.eased)
        val second = hold.at(20.0, first.spans, moderate)
        assertEquals(moderate, second.spans)
        assertEquals(0, second.eased)
    }

    @Test fun aStretchPartlyHeldAndPartlyEasedCountsAsHeld() {
        // Severe then heavy; the answer has the severe part as moderate and leaves the rest out.
        val step = TrafficHold().at(0.0, listOf(span(3, 200.0, 400.0), span(2, 400.0, 600.0)), listOf(span(1, 200.0, 400.0)))
        assertEquals(listOf(span(2, 200.0, 600.0)), step.spans)
        assertEquals(1, step.held)
        assertEquals(0, step.eased)
    }

    @Test fun theCarMovingPastAStretchLeavesNothingBehindInTheWindow() {
        val hold = TrafficHold()
        val shown = listOf(span(2, 200.0, 400.0))
        val left = hold.at(0.0, shown, emptyList())
        assertEquals(shown, left.spans)
        // The car is inside it: the part ahead stays held, cut at the car.
        val inside = hold.at(300.0, left.spans, emptyList(), slow = true)
        assertEquals(listOf(span(2, 300.0, 400.0)), inside.spans)
        // Past it: the window starts at the car and the miss behind it is forgotten.
        val past = hold.at(500.0, inside.spans, emptyList())
        assertEquals(emptyList<TrafficSpan>(), past.spans)
        assertEquals(emptyList<TrafficHold.Miss>(), past.misses)
    }

    @Test fun aCrawlKeepsTheStretchAtTheBumperButNotFurtherOn() {
        val hold = TrafficHold()
        val shown = listOf(span(2, 0.0, 200.0), span(3, 800.0, 1000.0))
        var spans = shown
        repeat(3) { spans = hold.at(0.0, spans, emptyList(), slow = true).spans }
        assertEquals(listOf(span(2, 0.0, 200.0)), spans)
        // The car moves on: the stretch it crawled in clears after two more misses.
        spans = hold.at(0.0, spans, emptyList()).spans
        assertEquals(listOf(span(2, 0.0, 200.0)), spans)
        spans = hold.at(0.0, spans, emptyList()).spans
        assertEquals(emptyList<TrafficSpan>(), spans)
    }

    @Test fun anotherLineStartsOver() {
        val hold = TrafficHold()
        val shown = listOf(span(2, 200.0, 600.0))
        hold.step(line, shown, emptyList(), 0.0, 1500.0)
        // The same spans on a new line: its first miss is a first miss.
        val other = hold.step(Any(), shown, emptyList(), 0.0, 1500.0)
        assertEquals(shown, other.spans)
        assertEquals(1, other.held)
    }

    @Test fun missesPastTheWindowAreKeptAsTheyWere() {
        val m = TrafficHold.Miss(900.0, 1200.0, 1)
        val step = TrafficHold.merge(emptyList(), emptyList(), listOf(m), 0.0, 1000.0)
        assertEquals(listOf(TrafficHold.Miss(1000.0, 1200.0, 1)), step.misses)
        assertTrue(TrafficHold.merge(emptyList(), emptyList(), listOf(m), 0.0, 0.0).spans.isEmpty())
    }
}
