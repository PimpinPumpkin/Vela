package app.vela.ui.place

import app.vela.core.phototext.PhotoLine
import app.vela.core.phototext.PhotoQuad
import app.vela.core.phototext.PhotoText
import app.vela.core.phototext.PhotoTextAlignment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.min

/** A plain red menu of 1000 x 1000 px with names left and prices right (invented dishes). */
class PhotoMenuLayoutTest {
    private val paper = 0xFFC62828.toInt()
    private val measure = MenuMeasure { s, bold, narrow -> s.length * (if (bold) 0.55f else 0.5f) * (if (narrow) 0.88f else 1f) }

    private fun line(p: Int, l: Float, y: Float, w: Float, original: String, translated: String) =
        PhotoLine(PhotoQuad((l + w / 2) / 1000f, y / 1000f, w / 1000f, 0.022f, 0f), original, translated, 0L, 0L, PhotoTextAlignment.LEFT, paragraph = p)

    @Test fun aTiltedPhotoIsLeveledAndPutBack() {
        val tilted = PhotoText(List(4) { line(it, 100f, 100f + 60 * it, 300f, "\u559C\u9D72\u5831\u6625", "Soup").let { l -> l.copy(quad = l.quad.copy(angleDegrees = 6f)) } }, "zh", "en")
        val f = MenuFrame.of(tilted, 1000, 800)
        assertEquals(6f, f.tilt, 0f)
        assertEquals(0f, f.level(tilted).lines[0].quad.angleDegrees, 0.001f)
        val p = f.inFrame(300f, 200f).let { f.onPhoto(it[0], it[1]) }
        assertEquals(300f, p[0], 0.1f); assertEquals(200f, p[1], 0.1f)
    }

    private val names = listOf(
        "Magpies herald the arrival of spring (seafood soup)", "Prosperous Market (with black moss and dried oysters)", "Moonlit Golden Scales (osmanthus fish fillets)",
        "Braised pork knuckle with fermented bean curd", "Steamed minced pork with salted egg",
    )

    private fun plan(pitch: Float): MenuPlan {
        val lines = ArrayList<PhotoLine>()
        names.forEachIndexed { i, n ->
            lines += line(2 * i, 30f, 100f + pitch * i, 280f, "\u559C\u9D72\u5831\u6625\u8FCE\u65B0\u6B72\u6D77\u9BAE\u7FB9", n)
            lines += line(2 * i + 1, 340f, 100f + pitch * i, 70f, if (i == 0) "\$26.00/\u4EFD" else "\$39.95", if (i == 0) "\$26.00/each" else "")
        }
        return PhotoMenuLayout(MenuPixels(IntArray(1_000_000) { paper }, 1000, 1000), 2.4f, measure).plan(PhotoText(lines, "zh", "en"))
    }

    private fun over(a: FloatArray, b: FloatArray) = a[0] < b[2] - 2 && b[0] < a[2] - 2 && a[1] < b[3] - 2 && b[1] < a[3] - 2

    @Test fun noNameIsCutAndNoneCoversAPriceOrAnotherName() {
        for (pitch in listOf(40f, 70f)) {
            val p = plan(pitch)
            val texts = p.items.filter { it.kind == MenuKind.TEXT }
            assertEquals(names.size, texts.count { it.row == 0 })
            assertTrue(texts.none { it.level >= 5 || it.rows.any { r -> "\u2026" in r } })
            assertTrue("at most 1 sp apart in a column", texts.maxOf { it.sizePx } - texts.minOf { it.sizePx } <= 1.01f * 2.4f)
            assertTrue("8 sp, or the print's own height", texts.all { it.sizePx >= min(6f * 2.4f, it.type / 1.03f) })
            // Every text begins where the print it replaces began; it may run on over the free paper.
            for (t in texts) assertTrue(t.rect[0] >= t.tap[0] - 1)
            for (t in texts) assertTrue(p.kept.none { over(t.rect, it.bounds) })
            for (a in texts) for (b in texts) if (a !== b) assertTrue(!over(a.rect, b.rect))
            assertTrue(texts.all { it.contrast >= 4.5f })
        }
    }

    @Test fun thePriceStaysPrintedAndOnlyItsUnitIsTranslated() {
        val p = plan(70f)
        assertEquals(listOf("/portion"), p.items.filter { it.kind == MenuKind.PER }.map { it.rows.joinToString(" ") })
        assertEquals(names.size, p.kept.size)
    }

    @Test fun aParagraphStaysInItsLinesOrStaysAsPrinted() {
        fun page(text: String) = PhotoText(List(3) { k -> line(0, 100f, 100f + 24f * k, 400f, "\uC62C\uB9AC\uBE0C\uAE30\uB984\uC5D0\uB294 \uC218\uC0B0", if (k == 0) text else "") }, "ko", "en")
        val layout = { t: PhotoText -> PhotoMenuLayout(MenuPixels(IntArray(1_000_000) { paper }, 1000, 1000), 2.4f, measure).plan(t) }
        val fits = layout(page("Olive oil holds much linoleic acid and guards the heart and vessels of those who eat it daily."))
        assertTrue(fits.items.size in 1..3 && fits.items.map { it.row } == fits.items.indices.toList())
        for ((k, i) in fits.items.withIndex()) { assertEquals(100f + 24f * k, (i.rect[1] + i.rect[3]) / 2, 14f); assertTrue(i.rect[2] <= 1000f) }
        val long = layout(page(List(60) { "nourishing" }.joinToString(" ")))
        assertEquals(0, long.items.size); assertEquals(1, long.left.size)
        assertTrue(long.rows.any { it.text.startsWith("nourishing", ignoreCase = true) })
    }

    @Test fun aLineRunsOnOnlyOverPlainFreeGround() {
        val px = IntArray(1_000_000) { paper }
        for (y in 60..140) for (x in 700..760) px[y * 1000 + x] = 0xFF2E7D32.toInt() + (x * 7 + y * 13) % 90 // a picture on the page
        val pix = MenuPixels(px, 1000, 1000); val line = MenuBox(200f, 100f, 200f, 20f, 0f)
        assertEquals("up to the picture", 398f, pix.open(line, 1, 900f, paper, emptyList(), 8f, 20f), 6f)
        assertEquals("8 px of air before the next print", 191f, pix.open(line, 1, 900f, paper, listOf(MenuBox(550f, 100f, 100f, 20f, 0f)), 8f, 20f), 3f)
        assertEquals("not to the photo's edge", 80f, pix.open(line, -1, 900f, paper, emptyList(), 8f, 20f), 2f)
    }

    @Test fun aColumnWhosePriceWasNotReadKeepsItsPrint() {
        fun up(p: Int, x: Float, tr: String) = PhotoLine(PhotoQuad(x, 0.2f, 0.03f, 0.2f, 0f), "\u9752\u7ACB\u9C7C", tr, 0L, 0L, PhotoTextAlignment.LEFT, paragraph = p)
        fun price(p: Int, x: Float) = PhotoLine(PhotoQuad(x, 0.32f, 0.04f, 0.02f, 0f), "68\u5143", "", 0L, 0L, PhotoTextAlignment.LEFT, paragraph = p)
        val lines = (0..3).map { up(it, 0.1f + 0.1f * it, "Fish") } + (0..2).map { price(10 + it, 0.1f + 0.1f * it) }
        val p = PhotoMenuLayout(MenuPixels(IntArray(1_000_000) { paper }, 1000, 1000), 2.4f, measure).plan(PhotoText(lines, "zh", "en"))
        assertEquals(3, p.items.count { it.kind == MenuKind.TEXT })
        assertEquals(4, p.rows.count { it.text == "Fish" })
    }

    @Test fun theListHasEveryWholeNameWithItsOwnPriceColumnByColumn() {
        val rows = plan(40f).rows
        assertEquals(names, rows.map { it.text })
        assertEquals(listOf("\$26.00 per portion") + List(4) { "\$39.95" }, rows.map { it.prices.single().printed })
        // A headline across the page, then the left column, then the right one.
        fun box(l: Float, t: Float, r: Float) = floatArrayOf(l, t, r, t + 20f)
        val page = listOf(box(10f, 100f, 300f), box(400f, 100f, 700f), box(10f, 130f, 280f), box(400f, 130f, 650f), box(100f, 20f, 600f))
        assertEquals(listOf(4, 0, 2, 1, 3), PhotoMenuList.order(page.indices.toList(), page, 20f))
    }
}
