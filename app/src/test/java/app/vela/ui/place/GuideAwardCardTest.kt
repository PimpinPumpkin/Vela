package app.vela.ui.place

import app.vela.core.guide.GaultMillauAward
import app.vela.core.guide.LaListeAward
import app.vela.ui.place.GuideAwardCard.Guide
import app.vela.ui.place.GuideAwardCard.Honor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class GuideAwardCardTest {
    private fun gm(year: Int?, toques: Int = 3, mark: Double = 15.5, url: String? = "https://www.gaultmillau.com/restaurant/x") =
        GaultMillauAward(mark, toques, year, url)

    private fun ll(year: Int?, crown: String = "4", score: Double = 97.0, url: String? = "https://www.laliste.com/places/x") =
        LaListeAward(score, crown, year, url)

    // ---- which lines show ----

    @Test fun `neither guide matched gives no card`() {
        assertNull(GuideAwardCard.plan(null, null))
    }

    @Test fun `only the guides that matched make a line, in Gault and Millau then La Liste order`() {
        assertEquals(listOf(Guide.GAULT_MILLAU), GuideAwardCard.plan(gm(2027), null)!!.lines.map { it.guide })
        assertEquals(listOf(Guide.LA_LISTE), GuideAwardCard.plan(null, ll(2027))!!.lines.map { it.guide })
        assertEquals(listOf(Guide.GAULT_MILLAU, Guide.LA_LISTE), GuideAwardCard.plan(gm(2027), ll(2027))!!.lines.map { it.guide })
    }

    @Test fun `scores and honors read as the guides print them`() {
        val p = GuideAwardCard.plan(gm(2027, toques = 3, mark = 15.5), ll(2027, crown = "4", score = 97.0))!!
        assertEquals("15.5", p.lines[0].score)
        assertEquals(Honor.Toques(3), p.lines[0].honor)
        assertEquals("97.0", p.lines[1].score)
        assertEquals(Honor.Crowns(4), p.lines[1].honor)
        assertEquals("15", GuideAwardCard.plan(gm(null, mark = 15.0), null)!!.lines[0].score)
        assertEquals(Honor.GoldToques, GuideAwardCard.plan(gm(null, toques = 6), null)!!.lines[0].honor)
        assertNull(GuideAwardCard.plan(gm(null, toques = 0), null)!!.lines[0].honor)
        assertEquals(Honor.CrownsPlus, GuideAwardCard.plan(null, ll(null, crown = "5p"))!!.lines[0].honor)
        assertNull(GuideAwardCard.plan(null, ll(null, crown = "?"))!!.lines[0].honor)
    }

    @Test fun `a line is its title, honor and year joined by a middle dot`() {
        assertEquals("Gault&Millau 15.5/20 · 3 toques", GuideAwardCard.lineText("Gault&Millau 15.5/20", "3 toques", null))
        assertEquals("La Liste 97.0/100 · 4 crowns", GuideAwardCard.lineText("La Liste 97.0/100", "4 crowns", null))
        assertEquals("Gault&Millau 15.5/20 · 3 toques · 2026 guide", GuideAwardCard.lineText("Gault&Millau 15.5/20", "3 toques", "2026 guide"))
        assertEquals("La Liste 97.0/100 · 2027 guide", GuideAwardCard.lineText("La Liste 97.0/100", null, "2027 guide"))
        assertEquals("La Liste 97.0/100", GuideAwardCard.lineText("La Liste 97.0/100", null, null))
    }

    @Test fun `with Hide external links the lines keep their text and lose the link`() {
        val p = GuideAwardCard.plan(gm(2027), ll(2027), linksOn = false)!!
        assertTrue(p.lines.all { it.url == null })
        assertEquals(2, p.lines.size)
        assertNotNull(GuideAwardCard.plan(gm(2027), ll(2027))!!.lines[0].url)
    }

    // ---- the year rule ----

    @Test fun `two lines sharing a year share one footer and print no year themselves`() {
        val p = GuideAwardCard.plan(gm(2027), ll(2027))!!
        assertEquals(2027, p.footerYear)
        assertTrue(p.footerPlural)
        assertTrue(p.lines.all { it.year == null })
    }

    @Test fun `one line with a year gets a singular footer`() {
        val g = GuideAwardCard.plan(gm(2027), null)!!
        assertEquals(2027, g.footerYear)
        assertEquals(false, g.footerPlural)
        assertNull(g.lines[0].year)
        val l = GuideAwardCard.plan(null, ll(2027))!!
        assertEquals(2027, l.footerYear)
        assertEquals(false, l.footerPlural)
    }

    @Test fun `differing years go on each line and the footer is dropped`() {
        val p = GuideAwardCard.plan(gm(2026), ll(2027))!!
        assertNull(p.footerYear)
        assertEquals(listOf(2026, 2027), p.lines.map { it.year })
    }

    @Test fun `no year known means no year text at all`() {
        val both = GuideAwardCard.plan(gm(null), ll(null))!!
        assertNull(both.footerYear)
        assertTrue(both.lines.all { it.year == null })
        val one = GuideAwardCard.plan(gm(null), null)!!
        assertNull(one.footerYear)
        assertNull(one.lines[0].year)
    }

    @Test fun `one line with a year and one without keeps the year on its own line, no footer`() {
        val p = GuideAwardCard.plan(gm(2027), ll(null))!!
        assertNull(p.footerYear)
        assertEquals(listOf(2027, null), p.lines.map { it.year })
    }

    // ---- colors ----

    private fun channel(c: Int, shift: Int): Double {
        val v = ((c shr shift) and 0xFF) / 255.0
        return if (v <= 0.03928) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
    }

    private fun luminance(c: Int) = 0.2126 * channel(c, 16) + 0.7152 * channel(c, 8) + 0.0722 * channel(c, 0)

    private fun contrast(a: Int, b: Int): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    @Test fun `every text color reaches 4_5 to 1 on its fill in the light and the dark theme`() {
        for ((name, pal) in listOf("light" to GuideAwardCard.palette(false), "dark and AMOLED" to GuideAwardCard.palette(true))) {
            assertTrue("$name line text ${contrast(pal.text, pal.fill)}", contrast(pal.text, pal.fill) >= 4.5)
            assertTrue("$name footer text ${contrast(pal.footer, pal.fill)}", contrast(pal.footer, pal.fill) >= 4.5)
        }
    }

    @Test fun `the medal reaches 3 to 1 on its fill and the border is a visible edge`() {
        for ((name, pal) in listOf("light" to GuideAwardCard.palette(false), "dark and AMOLED" to GuideAwardCard.palette(true))) {
            assertTrue("$name icon ${contrast(pal.icon, pal.fill)}", contrast(pal.icon, pal.fill) >= 3.0)
            assertTrue("$name border ${contrast(pal.border, pal.fill)}", contrast(pal.border, pal.fill) >= 1.3)
        }
    }

    @Test fun `light and dark are different palettes and the light fill is the cream of the design`() {
        assertEquals(0xFFFBF3DF.toInt(), GuideAwardCard.light.fill)
        assertTrue(luminance(GuideAwardCard.dark.fill) < luminance(GuideAwardCard.dark.text))
        assertTrue(luminance(GuideAwardCard.light.fill) > luminance(GuideAwardCard.light.text))
    }
}
