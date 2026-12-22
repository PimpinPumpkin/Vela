package app.vela.core.currency

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/**
 * The Taiwan dollar's prefix forms ("NT$130", "NT$ 1,280", the full-width "NT＄85", "NTD 120") and a price per quantity as a Taipei
 * gift-set menu prints it ("NT$360/20 pcs", as on a real menu). The ECB file has no Taiwan dollar, so
 * the plan reports the currency as missing instead of claiming the photo holds no prices.
 */
class PriceDetectorTaiwanDollarTest {
    private fun found(lines: List<String>, country: String? = "TW"): List<String> =
        PriceDetector.detect(lines, country, null).flatMap { lp ->
            lp.matches.map { m -> "${lp.line}:${m.currency}:${m.amounts.joinToString(m.joiner.ifEmpty { "," }) { a -> a.toString() }}" }
        }

    @Test fun prefixForms() {
        assertEquals(listOf("0:TWD:130.0"), found(listOf("NT$130")))
        assertEquals(listOf("0:TWD:1280.0"), found(listOf("NT$ 1,280")))
        assertEquals(listOf("0:TWD:85.0"), found(listOf("NT＄85")))
        assertEquals(listOf("0:TWD:120.0"), found(listOf("NTD 120")))
        assertEquals(listOf("0:TWD:120.0"), found(listOf("120 NTD")))
    }

    @Test fun theMarkNamesTheCurrencyWithoutTheCountry() {
        assertEquals(listOf("0:TWD:130.0"), found(listOf("NT$130"), null))
        assertEquals(listOf("0:TWD:85.0"), found(listOf("NT＄85"), "US"))
    }

    @Test fun aPricePerQuantityKeepsThePrice() {
        val menu = listOf(
            "(蝦肉韭菜 Shrimp, Pork and Chive)", "NT$360/20 pcs", "NT$300/20 pcs", "NT$420", "NT$126/3 pcs", "NT$252/6 pcs", "NT$480/10 pcs",
        )
        assertEquals(
            listOf("1:TWD:360.0", "2:TWD:300.0", "3:TWD:420.0", "4:TWD:126.0", "5:TWD:252.0", "6:TWD:480.0"),
            found(menu),
        )
        assertEquals(listOf("0:EUR:5.0"), found(listOf("€5/100 g"), "DE"))
    }

    @Test fun aSlashWithoutAQuantityIsStillNotAPrice() {
        assertEquals(emptyList<String>(), found(listOf("Open 12/05"), "TW"))
        assertEquals(listOf("0:TWD:12.0/14.0"), found(listOf("NT$12/14")))
    }

    @Test fun ratesWithoutTheTaiwanDollarReportItMissing() {
        val rates = EcbRates("2026-12-03", mapOf("USD" to 1.05, "CAD" to 1.47, "JPY" to 160.0))
        val lines = listOf("NT$360/20 pcs", "NT$420")
        val plan = PriceConverter.plan(lines, PriceDetector.detect(lines, "TW", null), rates, "CAD", Locale.US)
        assertEquals(0, plan.priced)
        assertTrue(plan.missing.contains("TWD"))
    }
}
