package app.vela.ui.nav

import app.vela.ui.map.RoadBadges
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CardBadgeTest {
    @Test
    fun `an Interstate of two digits is wider than one of one`() {
        assertTrue(cardBadge("int.b", "80").minWidth > cardBadge("int.b", "5").minWidth)
    }

    @Test
    fun `other signs stay the map's badge`() {
        assertEquals(CardBadgeSize(1.45f, RoadBadges.SP, 0f), cardBadge("round.w", "99"))
    }
}
