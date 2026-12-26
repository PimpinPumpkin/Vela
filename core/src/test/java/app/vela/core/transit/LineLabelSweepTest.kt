package app.vela.core.transit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Names saved from one live snapshot of 24 sources (12 fixture-city Transitous replies, 12 catalog feeds on four continents, 2026-12-02;
 * columns: source, route_short_name, route_long_name, the badge the sweep rule gave). The rule must keep giving them, and no badge may be an identifier.
 */
class LineLabelSweepTest {
    private val rows = javaClass.getResource("/linelabel_sweep.tsv")!!.readText(Charsets.UTF_8).lines().filter { it.isNotBlank() }
        .map { it.split('\t').let { p -> listOf(p[0], p.getOrElse(1) { "" }, p.getOrElse(2) { "" }, p.getOrElse(3) { "" }) } }

    @Test fun badgeMatchesTheSweep() {
        assertTrue(rows.size >= 150)
        for ((src, short, long, want) in rows) assertEquals("$src '$short' '$long'", want, LineLabel.of(short, long))
    }

    @Test fun noSourceShowsAnIdentifier() {
        for ((src, short, long, _) in rows) assertTrue("$src '$short' -> '${LineLabel.of(short, long)}'", !LineLabel.isIdLike(LineLabel.of(short, long)))
    }

    @Test fun twentyFourSources() = assertEquals(24, rows.map { it[0] }.toSet().size)

    @Test fun brandWithTrainNumberKeepsTheBrand() {
        assertEquals("TER", LineLabel.of("TER 891004"))
        assertEquals("EST 9106", LineLabel.of("EST 9106"))
        assertEquals("", LineLabel.of("XR215100"))
        assertEquals("Elizabeth", LineLabel.of("XR215100", "Elizabeth line"))
        assertEquals("", LineLabel.of("156021"))
    }
}
