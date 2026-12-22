package app.vela.ui.place

import app.vela.core.currency.PricePatch
import app.vela.core.phototext.PhotoLine
import app.vela.core.phototext.PhotoQuad
import app.vela.core.phototext.PhotoText
import app.vela.core.phototext.PhotoTextAlignment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhotoCurrencyTest {
    private fun line(original: String, translated: String, paragraph: Int) = PhotoLine(
        PhotoQuad(0.5f, 0.5f, 0.4f, 0.05f, 0f), original, translated, 0xFF000000L, 0xFFFFFFFFL, PhotoTextAlignment.LEFT, paragraph = paragraph,
    )

    private val text = PhotoText(
        listOf(line("Pizza 12 €", "Pizza 12 €", 0), line("Vino della casa", "House wine", 1), line("Dolce 6 €", "Dessert 6 €", 2)),
        "it", "en",
    )
    private val patches = mapOf(
        0 to PricePatch("Pizza ≈ $13", listOf("12 €" to "≈ $13")),
        2 to PricePatch("Dolce ≈ $6", listOf("6 €" to "≈ $6")),
    )

    @Test fun currencyAloneDrawsOnlyThePriceLinesAsOwnBlocks() {
        val out = composePricedText(text, textOn = false, patches)!!
        assertEquals(listOf("Pizza ≈ $13", "", "Dolce ≈ $6"), out.lines.map { it.translated })
        assertEquals(listOf(-1, -1, -1), out.lines.map { it.paragraph })
    }

    @Test fun bothOnPutThePriceInsideTheTranslation() {
        val out = composePricedText(text, textOn = true, patches)!!
        assertEquals(listOf("Pizza ≈ $13", "House wine", "Dessert ≈ $6"), out.lines.map { it.translated })
        assertEquals(listOf(0, 1, 2), out.lines.map { it.paragraph })
    }

    @Test fun aTranslationWithoutTheFiguresFallsBackToTheLinesOwnText() {
        val t = text.copy(lines = listOf(line("Pizza 12 €", "Pizza twelve euros", 0)))
        assertEquals("Pizza ≈ $13", composePricedText(t, textOn = true, patches)!!.lines[0].translated)
        assertNull(swapPrices("Pizza twelve euros", patches.getValue(0)))
    }

    @Test fun noPatchesMeansTheTranslationAloneOrNothing() {
        assertEquals(text, composePricedText(text, textOn = true, null))
        assertNull(composePricedText(text, textOn = false, null))
        assertNull(composePricedText(null, textOn = true, patches))
    }
}
