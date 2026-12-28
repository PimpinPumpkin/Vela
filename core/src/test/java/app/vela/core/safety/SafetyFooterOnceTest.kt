package app.vela.core.safety

import org.junit.Assert.assertEquals
import org.junit.Test

/** The Tokyo footer names the police source once (twfix-1204). */
class SafetyFooterOnceTest {
    @Test fun tokyoAttributionIsNotRepeated() {
        val s = WorldAreaSources.fineLevels(SafetyFetcher(FakeHttp { null })).first { it.id == "tokyo-mpd" }
        val name = FineLevels.TOKYO_ATTRIBUTION
        assertEquals(1, Regex(Regex.escape(name)).findAll(s.attribution).count())
    }
}
