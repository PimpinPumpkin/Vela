package app.vela.core.currency

import org.junit.Assert.assertEquals
import org.junit.Test

/** Won signs, dot thousands on currencies with no minor unit, and the Korean "13.9 won" shorthand. */
class PriceDetectorKoreanTest {
    private fun found(lines: List<String>, country: String?, language: String? = null): List<String> =
        PriceDetector.detect(lines, country, language).flatMap { lp ->
            lp.matches.map { m -> "${lp.line}:${m.currency}:${m.amounts.joinToString(m.joiner.ifEmpty { "," }) { a -> a.toString() }}" }
        }

    @Test fun wonSignWithSpaceAndDotThousands() = assertEquals(listOf("0:KRW:23900.0"), found(listOf("평일점심 ₩ 23.900"), "KR"))

    @Test fun wonSignGluedAndCommaThousands() = assertEquals(listOf("0:KRW:28900.0"), found(listOf("₩28,900"), "KR"))

    @Test fun wonWordAfterTheFigure() = assertEquals(listOf("0:KRW:23900.0"), found(listOf("23,900원"), "KR"))

    @Test fun wonCodeBeforeAndAfter() {
        assertEquals(listOf("0:KRW:23900.0"), found(listOf("KRW 23.900"), "KR"))
        assertEquals(listOf("0:KRW:23900.0"), found(listOf("23 900 KRW"), "KR"))
    }

    @Test fun apostropheThousands() = assertEquals(listOf("0:KRW:23900.0"), found(listOf("₩ 23'900"), "KR"))

    @Test fun dotThousandsSurviveOtherFiguresUsingTheDotForDecimals() {
        val lines = listOf("평일점심 ₩ 23.900", "평일저녁 ₩ 28.900", "주말 ₩ 28.900", "초등학생 13.9 won")
        assertEquals(listOf("0:KRW:23900.0", "1:KRW:28900.0", "2:KRW:28900.0", "3:KRW:13900.0"), found(lines, "KR"))
    }

    @Test fun otherNoMinorCurrenciesReadDotAsThousands() {
        assertEquals(listOf("0:VND:125000.0"), found(listOf("Pho 125.000 ₫"), "VN"))
        assertEquals(listOf("0:IDR:25000.0"), found(listOf("Nasi Rp 25.000"), "ID"))
        assertEquals(listOf("0:HUF:1200.0", "1:HUF:9.5"), found(listOf("Gulyas 1.200 Ft", "Leves 9.5 Ft"), "HU"))
        assertEquals(listOf("0:JPY:1200.0", "1:JPY:9.5"), found(listOf("Ramen ¥1.200", "Tea 9.5 ¥"), "JP"))
    }

    @Test fun euroDotWithThreeDigitsStaysAmbiguousNextToDecimalDots() =
        assertEquals(listOf("1:EUR:12.5"), found(listOf("Steak 1.200 €", "Pasta 12.50 €"), "FR"))

    @Test fun shorthandWonMeansThousandsWhenOtherPricesAreThousands() {
        val lines = listOf("₩ 23.900", "13.9 won", "6.9원", "7.5천원")
        assertEquals(listOf("0:KRW:23900.0", "1:KRW:13900.0", "2:KRW:6900.0", "3:KRW:7500.0"), found(lines, "KR"))
    }

    @Test fun shorthandSpanCoversTheFigureAndTheWord() {
        val text = "36개월-7세 6.9 won"
        val m = PriceDetector.detect(listOf("₩ 23.900", text), "KR").first { it.line == 1 }.matches.single()
        assertEquals("6.9 won", text.substring(m.start, m.end))
    }

    @Test fun shorthandIsLeftAloneWithoutAThousandsPrice() {
        assertEquals(emptyList<String>(), found(listOf("13.9 won", "6.9 won"), "KR"))
        assertEquals(emptyList<String>(), found(listOf("We won 3.5 won"), "US"))
    }

    @Test fun shorthandIsLeftAloneWhenAnotherWonPriceIsUnderAThousand() =
        assertEquals(listOf("0:KRW:500.0", "1:KRW:23900.0"), found(listOf("껌 ₩500", "₩ 23.900", "13.9 won"), "KR"))
}
