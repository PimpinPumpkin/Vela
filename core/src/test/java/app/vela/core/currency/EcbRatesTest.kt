package app.vela.core.currency

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.Locale

class EcbRatesTest {
    @get:Rule val tmp = TemporaryFolder()

    // A copy of the ECB's daily file as it was published (29 currencies against the euro).
    private val xml: String = javaClass.getResourceAsStream("/currency/eurofxref-daily.xml")!!.readBytes().toString(Charsets.UTF_8)
    private val rates = EcbRatesParser.parse(xml)!!

    @Test fun parsesTheDayAndEveryCurrency() {
        assertEquals("2026-12-03", rates.date)
        assertEquals(29, rates.perEuro.size)
        assertEquals(1.0827, rates.perEuro.getValue("USD"), 0.0)
        assertEquals(173.61, rates.perEuro.getValue("JPY"), 0.0)
        assertTrue(rates.has("EUR"))
        assertEquals(30, rates.codes.size)
    }

    @Test fun anErrorPageOrAnEmptyFileIsNotRates() {
        assertNull(EcbRatesParser.parse("<html>503 Service Unavailable</html>"))
        assertNull(EcbRatesParser.parse("<Cube time='2026-12-03'></Cube>"))
        assertNull(EcbRatesParser.parse(""))
    }

    @Test fun crossRatesRunThroughTheEuro() {
        assertEquals(12.0 * 1.0827, rates.convert(12.0, "EUR", "USD")!!, 1e-9)
        assertEquals(10.0 / 1.0827, rates.convert(10.0, "USD", "EUR")!!, 1e-9)
        assertEquals(10.0 / 1.0827 * 1.5439, rates.convert(10.0, "USD", "CAD")!!, 1e-9)
        assertEquals(1000.0 / 173.61 * 369.48, rates.convert(1000.0, "JPY", "HUF")!!, 1e-9)
        assertEquals(7.0, rates.convert(7.0, "CAD", "CAD")!!, 0.0)
    }

    @Test fun aCurrencyTheFileDoesNotCarryIsNotConverted() {
        assertFalse(rates.has("VND"))
        assertNull(rates.convert(50000.0, "VND", "USD"))
        assertNull(rates.convert(10.0, "USD", "VND"))
    }

    private fun store(fetch: () -> String?, now: () -> Long) = EcbRateStore(tmp.newFile().also { it.delete() }, fetch, now)

    @Test fun refreshFetchesOnceAndThenWaitsTwelveHours() {
        var calls = 0
        var now = 1_000_000L
        val s = store({ calls++; xml }, { now })
        assertEquals("2026-12-03", s.refresh()!!.rates.date)
        assertEquals(1, calls)
        now += 11 * 3_600_000L
        s.refresh()
        assertEquals(1, calls)
        now += 2 * 3_600_000L
        s.refresh()
        assertEquals(2, calls)
    }

    @Test fun savedRatesSurviveARestart() {
        val f = tmp.newFile().also { it.delete() }
        EcbRateStore(f, { xml }, { 5_000L }).refresh()
        val back = EcbRateStore(f, { null }, { 5_000L }).saved()
        assertNotNull(back)
        assertEquals(5_000L, back!!.fetchedAtMs)
        assertEquals(29, back.rates.perEuro.size)
    }

    @Test fun aFailedFetchUsesTheSavedRatesHoweverOldAndKeepsTheirDate() {
        val f = tmp.newFile().also { it.delete() }
        EcbRateStore(f, { xml }, { 0L }).refresh()
        val old = EcbRateStore(f, { null }, { 90L * 24 * 3_600_000L }).refresh()
        assertEquals("2026-12-03", old!!.rates.date)
        val junk = EcbRateStore(f, { "<html>no</html>" }, { 90L * 24 * 3_600_000L }).refresh()
        assertEquals("2026-12-03", junk!!.rates.date)
    }

    @Test fun noSavedRatesAndNoNetworkIsNothing() = assertNull(store({ null }, { 0L }).refresh())

    @Test fun anOlderDayNeverReplacesANewerOne() {
        val f = tmp.newFile().also { it.delete() }
        EcbRateStore(f, { xml }, { 0L }).refresh()
        val older = xml.replace("2026-12-03", "2026-11-28")
        assertEquals("2026-12-03", EcbRateStore(f, { older }, { 13 * 3_600_000L }).refresh()!!.rates.date)
    }

    @Test fun formatsInTheHomeCurrencyTheWayTheLocaleWritesIt() {
        val us = Locale.US
        assertEquals("$12.40", PriceConverter.format(12.4, "USD", us))
        assertEquals("CA$12.40", PriceConverter.format(12.4, "CAD", us))
        assertEquals("€12.40", PriceConverter.format(12.4, "EUR", us))
        assertEquals("¥2,083", PriceConverter.format(2083.32, "JPY", us))
        val huf = PriceConverter.format(1200.4, "HUF", us).replace(' ', ' ')
        assertTrue(huf, huf.contains("1,200") && !huf.contains("."))
    }

    @Test fun amountsOfAHundredUnitsOrMoreRoundToWholeUnits() {
        assertEquals("CA$126", PriceConverter.format(125.5, "CAD", Locale.US))
        assertEquals("$100", PriceConverter.format(99.99 + 0.02, "USD", Locale.US))
        assertEquals("$99.99", PriceConverter.format(99.99, "USD", Locale.US))
    }

    @Test fun planWritesTheApproximateAmountIntoTheLine() {
        val lines = listOf("Pizza 12 €", "Pasta 10 €")
        val found = PriceDetector.detect(lines, "IT")
        val plan = PriceConverter.plan(lines, found, rates, "CAD", Locale.US)
        assertEquals(2, plan.priced)
        assertEquals("Pizza ≈ CA$18.53", plan.patches.getValue(0).lineText)
        assertEquals(listOf("12 €" to "≈ CA$18.53"), plan.patches.getValue(0).swaps)
    }

    @Test fun twoSizesAndRangesConvertBothFigures() {
        val lines = listOf("Pizza 10/12 €", "Lunch €10-12")
        val plan = PriceConverter.plan(lines, PriceDetector.detect(lines, "IT"), rates, "USD", Locale.US)
        assertEquals("Pizza ≈ $10.83 / $12.99", plan.patches.getValue(0).lineText)
        assertEquals("Lunch ≈ $10.83 - $12.99", plan.patches.getValue(1).lineText)
    }

    @Test fun aPriceAlreadyInTheHomeCurrencyIsLeftAlone() {
        val lines = listOf("Pizza 12 €")
        val plan = PriceConverter.plan(lines, PriceDetector.detect(lines, "IT"), rates, "EUR", Locale.US)
        assertTrue(plan.patches.isEmpty())
        assertEquals(0, plan.priced)
    }

    @Test fun aSourceCurrencyNotInTheFileIsReportedAndNotConverted() {
        val found = listOf(LinePrices(0, listOf(PriceMatch(0, 6, listOf(50000.0), "VND", ""))))
        val plan = PriceConverter.plan(listOf("50.000"), found, rates, "USD", Locale.US)
        assertTrue(plan.patches.isEmpty())
        assertEquals(setOf("VND"), plan.missing)
    }

    @Test fun aHomeCurrencyNotInTheFileConvertsNothing() {
        val lines = listOf("Pizza 12 €")
        val plan = PriceConverter.plan(lines, PriceDetector.detect(lines, "IT"), rates, "VND", Locale.US)
        assertTrue(plan.patches.isEmpty())
        assertEquals(setOf("VND"), plan.missing)
    }

    @Test fun captionDateReadsAsDayAndMonth() {
        assertEquals("2 Dec.", PriceConverter.shortDay("2026-12-02"))
        assertEquals("15 May.", PriceConverter.shortDay("2026-05-15"))
        assertEquals("junk", PriceConverter.shortDay("junk"))
    }

    @Test fun countryCurrencyComesFromTheJvmTable() {
        assertEquals("CAD", CountryCurrency.of("ca"))
        assertEquals("JPY", CountryCurrency.of("JP"))
        assertEquals("EUR", CountryCurrency.of("DE"))
        assertNull(CountryCurrency.of(null))
        assertNull(CountryCurrency.of("ZZ"))
        assertEquals(0, CountryCurrency.fractionDigits("HUF"))
        assertEquals(0, CountryCurrency.fractionDigits("JPY"))
        assertEquals(2, CountryCurrency.fractionDigits("USD"))
    }
}
