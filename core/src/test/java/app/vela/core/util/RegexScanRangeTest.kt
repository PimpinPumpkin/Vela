package app.vela.core.util

import org.junit.Assert.assertEquals
import org.junit.Test

/** The hit's [RegexHit.range] equals MatchResult.range, so a caller that cuts the input between matches can switch to [scan]. */
class RegexScanRangeTest {
    @Test fun rangeMatchesFindAll() {
        val re = Regex("'(W\\d+)'\\s*:\\s*\\{")
        val body = "x 'W25':{ aaa 'W26' : { bbb 'W27':{"
        assertEquals(re.findAll(body).map { it.range }.toList(), re.scan(body).map { it.range }.toList())
    }
}
