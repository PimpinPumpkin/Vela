package app.vela.core.phototext

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The lines are those of test menus in ten languages (foreign-only layout, a 1200 px wide photo shown
 * at 1,680 px tall: the Thai source line is 188 px by 42 px, the Vietnamese one 332 px by 42 px; 11 sp is 32 px at 466 dpi).
 */
class PhotoOverlayFitTest {
    private val measure = { s: String, px: Float -> s.length * px * 0.5f }
    private val nominal = 42f * 0.88f // the size the layout takes from a 42 px line
    private val minPx = 32f
    private val floor = PhotoOverlayFit.floorPx(nominal, minPx)

    private val thai = "steamed rice topped with chicken" // Thai row: foreign-only layout, source quad 188 x 42 px
    private val vietnamese = "Hanoi Bun Cha (grilled pork with vermicelli)" // Vietnamese row, source quad 332 x 42 px

    @Test fun floorIsSeventyPercentOrElevenSpAndNeverAboveTheSourcesOwnSize() {
        assertEquals(32f, PhotoOverlayFit.floorPx(36.96f, 32f), 0.01f) // 11 sp wins over 70 percent (25.9)
        assertEquals(25.87f, PhotoOverlayFit.floorPx(36.96f, 0f), 0.01f)
        assertEquals(20f, PhotoOverlayFit.floorPx(20f, 32f), 0.01f) // a source already smaller than 11 sp is never shrunk
        assertEquals(40f, PhotoOverlayFit.floorPx(50f, 20f, absoluteMinPx = 40f), 0.01f)
    }

    @Test fun textThatFitsKeepsTheSourceSize() {
        val f = PhotoOverlayFit.fit("Chicken rice", nominal, floor, 300f, 0f, 42f, 0f, measure)
        assertEquals(listOf("Chicken rice"), f.lines)
        assertEquals(nominal, f.sizePx, 0.01f)
        assertFalse(f.ellipsized)
    }

    @Test fun shrinksOnlyDownToTheFloorBeforeAnythingElse() {
        // 20 characters: 370 px at the source size, 320 px at the floor: fits 330 px at about 33 px, one line.
        val f = PhotoOverlayFit.fit("a".repeat(20), nominal, floor, 330f, 0f, 42f, 0f, measure)
        assertEquals(1, f.lines.size)
        assertTrue(f.sizePx >= floor - 0.01f && f.sizePx < nominal)
    }

    @Test fun thaiLineWrapsBelowWhenTheFreeSpaceAllows() {
        val f = PhotoOverlayFit.fit(thai, nominal, floor, 250f, 0f, 42f, 100f, measure)
        assertTrue(f.lines.size >= 2)
        assertFalse(f.ellipsized)
        assertTrue(f.sizePx >= floor - 0.01f)
        assertEquals(thai, f.lines.joinToString(" "))
        assertTrue(f.lines.all { measure(it, f.sizePx) <= 250.5f })
        // The wrapped block never reaches past the free space under the line.
        assertTrue(f.lines.size * f.sizePx * PhotoOverlayFit.LINE_HEIGHT_EM <= 42f + 100f + 0.01f)
        assertTrue(f.extraBelowPx >= 0f)
    }

    @Test fun noRoomBelowAndNoPaperBesideEllipsizesAtTheFloorAndKeepsTheFullText() {
        val f = PhotoOverlayFit.fit(vietnamese, nominal, floor, 332f, 36f, 42f, 0f, measure)
        assertTrue(f.ellipsized)
        assertEquals(floor, f.sizePx, 0.01f)
        assertEquals(vietnamese, f.fullText)
        assertTrue(f.lines.single().endsWith("…"))
        assertTrue(measure(f.lines.single(), f.sizePx) <= 332f + 36f + 0.5f)
    }

    @Test fun theBoxGrowsOverPaperBesideItBeforeItEllipsizes() {
        val f = PhotoOverlayFit.fit("a".repeat(20), nominal, floor, 300f, 60f, 42f, 0f, measure)
        assertFalse(f.ellipsized)
        assertEquals(1, f.lines.size)
        assertTrue(f.growWidthPx > 0f && f.growWidthPx <= 60f)
        assertTrue(f.sizePx >= floor - 0.01f)
    }

    @Test fun wrappingComesBeforeGrowing() {
        val f = PhotoOverlayFit.fit(vietnamese, nominal, floor, 332f, 36f, 42f, 100f, measure)
        assertFalse(f.ellipsized)
        assertTrue(f.lines.size >= 2)
        assertEquals(0f, f.growWidthPx, 0f)
    }

    @Test fun nothingIsEverDrawnBelowTheFloor() {
        val texts = listOf(thai, vietnamese, "a", "word ".repeat(30).trim(), "Pad Thai with fresh shrimp")
        for (t in texts) for (w in listOf(60f, 188f, 332f, 700f)) for (g in listOf(0f, 36f)) for (free in listOf(0f, 30f, 120f)) {
            val f = PhotoOverlayFit.fit(t, nominal, floor, w, g, 42f, free, measure)
            assertTrue("$t w=$w g=$g free=$free size=${f.sizePx}", f.sizePx >= floor - 0.01f)
            assertTrue(f.sizePx <= nominal + 0.01f)
        }
    }
}
