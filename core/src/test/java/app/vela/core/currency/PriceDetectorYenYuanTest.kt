package app.vela.core.currency

import org.junit.Assert.assertEquals
import org.junit.Test

/** Yen, yuan and won written after the figure, full-width figures, and the Taiwan dollar written with the yuan character. */
class PriceDetectorYenYuanTest {
    private fun found(lines: List<String>, country: String?, language: String? = null): List<String> =
        PriceDetector.detect(lines, country, language).flatMap { lp ->
            lp.matches.map { m -> "${lp.line}:${m.currency}:${m.amounts.joinToString(m.joiner.ifEmpty { "," }) { a -> a.toString() }}" }
        }

    @Test fun yenAfterTheFigureInEveryShape() {
        for (s in listOf("1,680円 (税込)", "1,680円（税込）", "1,680円(税込)", "1,680円", "1,680 円")) {
            assertEquals(s, listOf("0:JPY:1680.0"), found(listOf(s), "JP"))
        }
        assertEquals(listOf("0:JPY:680.0"), found(listOf("680円"), "JP"))
        assertEquals(listOf("0:JPY:1680.0"), found(listOf("1680円"), "JP"))
    }

    @Test fun fullWidthFiguresAndSeparators() {
        assertEquals(listOf("0:JPY:1680.0"), found(listOf("１，６８０円"), "JP"))
        assertEquals(listOf("0:JPY:1680.0"), found(listOf("１６８０円（税込）"), "JP"))
    }

    @Test fun yenSignBeforeTheFigure() {
        assertEquals(listOf("0:JPY:1680.0"), found(listOf("¥1,680"), "JP"))
        assertEquals(listOf("0:JPY:1680.0"), found(listOf("￥1,680"), "JP"))
    }

    @Test fun spanCoversFigureAndUnit() {
        val text = "日替わり 1,680円（税込）"
        val m = PriceDetector.detect(listOf(text), "JP").single().matches.single()
        assertEquals("1,680円", text.substring(m.start, m.end))
    }

    @Test fun yuanCharacterFollowsThePlacesCountry() {
        assertEquals(listOf("0:CNY:28.0"), found(listOf("宫保鸡丁 28元"), "CN"))
        assertEquals(listOf("0:CNY:28.0"), found(listOf("28元"), null))
        assertEquals(listOf("0:TWD:280.0"), found(listOf("滷肉飯 280元"), "TW"))
        assertEquals(listOf("0:TWD:280.0"), found(listOf("NT$280"), "TW"))
    }

    @Test fun wonWithTextGluedBehindIt() {
        assertEquals(listOf("0:KRW:8900.0"), found(listOf("8,900원(부가세 포함)"), "KR"))
    }

    @Test fun aWordThatStartsWithTheCharacterIsNotAPrice() {
        assertEquals(emptyList<String>(), found(listOf("5元気"), "JP"))
    }
}
