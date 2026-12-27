package app.vela.core.guide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MichelinTest {
    private fun row(kind: String, name: String, lat: Double = 38.5449, lng: Double = -121.7405, ref: String = "Q1", year: String = "", since: String = "") =
        listOf(lat.toString(), lng.toString(), kind, year, since, ref, name).joinToString("\t")

    private fun entries(vararg rows: String) = Michelin.parse("# made-up rows\nasof\t2026-12\n" + rows.joinToString("\n")).entries

    @Test fun readsKindsYearsAndTheTableMonth() {
        val t = Michelin.parse(
            "asof\t2026-12\n" + row("2", "Alder Table|Alder", year = "2019", since = "1") + "\n" + row("bib", "B", ref = "node/7", year = "2025") +
                "\n" + row("star", "C") + "\n" + row("selected", "D") + "\n" + row("4", "too many stars") + "\nnot a row\n",
        )
        assertEquals("2026-12", t.asOf)
        assertEquals(4, t.entries.size)
        assertEquals(listOf("Alder Table", "Alder"), t.entries[0].names)
        assertEquals(2, t.entries[0].stars)
        assertTrue(t.entries[0].since)
        assertTrue(t.entries[1].bib)
        assertEquals(2025, t.entries[1].year)
        assertEquals(0, t.entries[2].stars)
        assertNull(t.entries[2].year)
        assertTrue(t.entries[3].selected)
    }

    @Test fun takesTheSameNameNearby() {
        val e = entries(row("1", "Alder Table"))
        assertEquals(1, Michelin.pick(listOf("Alder Table Restaurant"), 38.5452, -121.7405, e)?.stars)
    }

    @Test fun positionAloneNeverDecides() {
        val e = entries(row("3", "Alder Table"))
        assertNull(Michelin.pick(listOf("Corner Noodle"), 38.5449, -121.7405, e))
    }

    @Test fun aFarNamesakeIsAnotherPlace() {
        val e = entries(row("1", "Alder Table"))
        assertNull(Michelin.pick(listOf("Alder Table"), 38.5480, -121.7405, e))
    }

    @Test fun aSiblingVenueTakesNothing() {
        val e = entries(row("1", "Alder Table"))
        assertNull(Michelin.pick(listOf("Alder Table Bakery"), 38.5449, -121.7405, e))
    }

    @Test fun twoRowsThatDisagreeGiveNothing() {
        val e = entries(row("1", "Alder Table"), row("2", "Alder Table", ref = "Q2"))
        assertNull(Michelin.pick(listOf("Alder Table"), 38.5449, -121.7405, e))
        val same = entries(row("1", "Alder Table"), row("1", "Alder Table", lat = 38.5451, ref = "node/2"))
        assertEquals("Q1", Michelin.pick(listOf("Alder Table"), 38.5449, -121.7405, same)?.ref)
    }

    @Test fun linksTheEntryItComesFrom() {
        assertEquals("https://www.wikidata.org/wiki/Q42", Michelin.sourceUrl("Q42"))
        assertEquals("https://www.openstreetmap.org/way/9", Michelin.sourceUrl("way/9"))
        assertNull(Michelin.sourceUrl("javascript:x"))
    }

    @Test fun theShippedTableLoads() {
        val t = Michelin.table
        assertTrue(t.asOf.matches(Regex("20\\d\\d-\\d\\d")))
        assertTrue(t.entries.size > 1000)
        assertTrue(t.entries.any { it.stars == 3 })
        assertTrue(t.entries.any { it.bib })
        assertTrue(t.entries.any { Michelin.fromOpenStreetMap(it.ref) })
    }
}
