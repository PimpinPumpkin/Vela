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

/** The second rates source for currencies the ECB file lacks (the Taiwan dollar first): parsing, the 24 hour cache and the rule that the ECB wins. */
class FallbackRatesTest {
    @get:Rule val tmp = TemporaryFolder()

    private val ecbXml: String = javaClass.getResourceAsStream("/currency/eurofxref-daily.xml")!!.readBytes().toString(Charsets.UTF_8)
    private val ecb = EcbRatesParser.parse(ecbXml)!!

    // The shape of the currency API's euro file: lowercase codes per euro, crypto tokens mixed in, the euro itself listed as 1.
    private val json = """{"date":"2026-12-04","eur":{"1inch":20.42,"ada":7.63,"eur":1,"jpy":999.0,"twd":35.6064304,"usd":9.99,"vnd":28463.71630453,"zzz":0.5,"aed":3.97009021,"bad":null,"nil":0}}"""

    private val lines = listOf("NT$360/20 pcs", "NT$420")
    private val found get() = PriceDetector.detect(lines, "TW", null)

    @Test fun parsesTheDayAndKeepsOnlyIsoCurrencies() {
        val fx = FallbackRatesParser.parse(json)!!
        assertEquals("2026-12-04", fx.date)
        assertEquals(35.6064304, fx.perEuro.getValue("TWD"), 0.0)
        assertEquals(28463.71630453, fx.perEuro.getValue("VND"), 0.0)
        assertEquals(3.97009021, fx.perEuro.getValue("AED"), 0.0)
        for (junk in listOf("1INCH", "ADA", "ZZZ", "BAD", "NIL", "EUR")) assertFalse(junk, fx.perEuro.containsKey(junk))
    }

    @Test fun anErrorPageOrAnEmptyFileIsNotRates() {
        assertNull(FallbackRatesParser.parse("<html>503 Service Unavailable</html>"))
        assertNull(FallbackRatesParser.parse("""{"date":"2026-12-04","eur":{}}"""))
        assertNull(FallbackRatesParser.parse("""{"date":"soon","eur":{"twd":35.6}}"""))
        assertNull(FallbackRatesParser.parse(""))
    }

    @Test fun theTaiwanDollarConvertsThroughTheSecondSource() {
        val rates = ecb.withFallback(FallbackRatesParser.parse(json)!!)
        assertTrue(rates.has("TWD"))
        assertEquals(360.0 / 35.6064304 * 1.5439, rates.convert(360.0, "TWD", "CAD")!!, 1e-9)
        val plan = PriceConverter.plan(lines, found, rates, "CAD", Locale.US)
        assertEquals(2, plan.priced)
        assertTrue(plan.missing.isEmpty())
        assertEquals(setOf("TWD"), plan.viaFallback)
        assertTrue(plan.patches.getValue(0).lineText.startsWith("≈ CA$"))
    }

    @Test fun euroDollarAndYenStillComeFromTheEcb() {
        val rates = ecb.withFallback(FallbackRatesParser.parse(json)!!) // the file above carries a wrong USD and JPY on purpose
        assertEquals(12.0 * 1.0827, rates.convert(12.0, "EUR", "USD")!!, 1e-9)
        assertEquals(1000.0 / 173.61 * 1.0827, rates.convert(1000.0, "JPY", "USD")!!, 1e-9)
        assertFalse(rates.fromFallback("USD"))
        assertFalse(rates.fromFallback("JPY"))
        assertFalse(rates.fromFallback("EUR"))
        assertTrue(rates.fromFallback("TWD"))
        val plan = PriceConverter.plan(listOf("¥1,000"), PriceDetector.detect(listOf("¥1,000"), "JP", null), rates, "USD", Locale.US)
        assertEquals(1, plan.priced)
        assertTrue(plan.viaFallback.isEmpty())
    }

    @Test fun withoutTheSecondSourceTheCurrencyStaysNotConverted() {
        assertFalse(ecb.has("TWD"))
        val plan = PriceConverter.plan(lines, found, ecb, "CAD", Locale.US)
        assertEquals(0, plan.priced)
        assertEquals(setOf("TWD"), plan.missing)
    }

    private fun store(fetch: () -> String?, now: () -> Long) = FallbackRateStore(tmp.newFile().also { it.delete() }, fetch, now)

    @Test fun aFailedFetchIsNotSavedAndKeepsTheNotConvertedAnswer() {
        var calls = 0
        val s = store({ calls++; null }, { 1_000_000L })
        assertNull(s.refresh())
        assertNull(s.saved())
        val garbage = store({ "<html>oops</html>" }, { 1_000_000L })
        assertNull(garbage.refresh())
        assertNull(garbage.saved())
        val plan = PriceConverter.plan(lines, found, ecb, "CAD", Locale.US)
        assertEquals(setOf("TWD"), plan.missing)
        assertEquals(1, calls)
    }

    @Test fun theSavedCopyIsUsedWithinADay() {
        var calls = 0
        var now = 1_000_000L
        val s = store({ calls++; json }, { now })
        assertEquals("2026-12-04", s.refresh()!!.rates.date)
        assertEquals(1, calls)
        now += 23 * 3_600_000L
        assertEquals(35.6064304, s.refresh()!!.rates.perEuro.getValue("TWD"), 0.0)
        assertEquals(1, calls)
        assertNotNull(s.saved())
        now += 2 * 3_600_000L
        s.refresh()
        assertEquals(2, calls)
    }

    @Test fun aFailureAfterADayKeepsTheSavedCopyAndNeverStepsBack() {
        var now = 1_000_000L
        var body: String? = json
        val s = store({ body }, { now })
        s.refresh()
        now += 25 * 3_600_000L
        body = null
        assertEquals("2026-12-04", s.refresh()!!.rates.date)
        body = json.replace("2026-12-04", "2026-12-01")
        assertEquals("2026-12-04", s.refresh()!!.rates.date)
        assertEquals(1_000_000L, s.saved()!!.fetchedAtMs)
    }

    @Test fun theCdnIsAskedFirstAndTheMirrorSecond() {
        assertTrue(FallbackRateClient.URLS[0].startsWith("https://cdn.jsdelivr.net/npm/@fawazahmed0/currency-api@latest/"))
        assertTrue(FallbackRateClient.URLS[1].startsWith("https://latest.currency-api.pages.dev/"))
        assertTrue(FallbackRateClient.URLS.all { it.endsWith("/v1/currencies/eur.json") })
    }
}
