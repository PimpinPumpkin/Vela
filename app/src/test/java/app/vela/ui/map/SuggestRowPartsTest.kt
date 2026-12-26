package app.vela.ui.map

import androidx.compose.ui.graphics.Color
import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SuggestRowPartsTest {
    private val davis = LatLng(38.5449, -121.7405)
    private val sacramento = LatLng(38.5816, -121.4944)

    @Test fun theTypedPartIsQuiet() {
        val t = suggestTitle("Davis Community Garden", "davis co", Color.Black, Color.Gray)
        assertEquals("Davis Community Garden", t.text)
        assertEquals(listOf(0 to 8), t.spanStyles.filter { it.item.color == Color.Gray }.map { it.start to it.end })
    }

    @Test fun aRowThatIsTheAnswerOrDoesNotMatchIsPlain() {
        assertTrue(suggestTitle("Davis", "davis", Color.Black, Color.Gray).spanStyles.isEmpty())
        assertTrue(suggestTitle("Davis", "zzz", Color.Black, Color.Gray).spanStyles.isEmpty())
    }

    @Test fun distanceOnlyBetweenTwoRealPoints() {
        assertEquals(21_800.0, suggestMeters(davis, false, sacramento)!!, 500.0)
        assertNull(suggestMeters(davis, true, sacramento))
        assertNull(suggestMeters(null, false, sacramento))
        assertNull(suggestMeters(davis, false, LatLng(0.0, 0.0)))
        assertNull(suggestMeters(davis, false, null))
    }
}
