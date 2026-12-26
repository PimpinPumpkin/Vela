package app.vela.core.currency

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/** The 12-05 review fixes for photo price conversion: a glued prefix mark after a figure, and a home currency the rates file lacks. */
class PhotoPriceFixesTest {
    private val rates = EcbRatesParser.parse(
        javaClass.getResourceAsStream("/currency/eurofxref-daily.xml")!!.readBytes().toString(Charsets.UTF_8),
    )!!

    private fun found(lines: List<String>, country: String?): List<String> =
        PriceDetector.detect(lines, country, null).flatMap { lp ->
            lp.matches.map { m -> "${lp.line}:${m.currency}:${m.amounts.joinToString(m.joiner.ifEmpty { "," }) { a -> a.toString() }}" }
        }

    @Test fun aPrefixMarkGluedToTheFigureSurvivesAFigureBeforeIt() {
        assertEquals(listOf("0:USD:12.5"), found(listOf("Combo 1 $12.50"), "US"))
    }

    @Test fun twoDollarPricesOnOneLineBothConvert() {
        assertEquals(listOf("0:USD:8.5", "0:USD:12.0"), found(listOf("$8.50 $12.00"), "US"))
    }

    @Test fun aMarkBehindThePreviousFigureIsStillThatFiguresOwn() {
        assertEquals(listOf("0:EUR:12.5", "0:EUR:14.0"), found(listOf("12,50 € 14,00 €"), "IT"))
    }

    @Test fun aHomeCurrencyNotInTheFileWithNoPricesReportsNothingMissing() {
        val plan = PriceConverter.plan(listOf("Opening hours", "Mon to Fri"), emptyList(), rates, "VND", Locale.US)
        assertTrue(plan.missing.isEmpty())
        assertEquals(0, plan.priced)
    }

    @Test fun aHomeCurrencyNotInTheFileWithOnlyHomePricesReportsNothingMissing() {
        val lines = listOf("Pizza 50.000")
        val onlyHome = listOf(LinePrices(0, listOf(PriceMatch(6, 12, listOf(50000.0), "VND", ""))))
        val plan = PriceConverter.plan(lines, onlyHome, rates, "VND", Locale.US)
        assertTrue(plan.missing.isEmpty())
    }

    @Test fun aHomeCurrencyNotInTheFileWithAPriceStillReportsTheHome() {
        val lines = listOf("Pizza 12 €")
        val plan = PriceConverter.plan(lines, PriceDetector.detect(lines, "IT"), rates, "VND", Locale.US)
        assertEquals(setOf("VND"), plan.missing)
    }
}
