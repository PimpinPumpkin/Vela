package app.vela.ui.map

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.PropertyValue

/** A text size copied off a basemap layer: MapLibre's setter refuses the getter's raw JSON ("text-size value must be a number"). */
class CopiedTextSizeTest {
    @Suppress("UNCHECKED_CAST")
    private fun copied(value: Any) = PropertyValue("text-size", value) as PropertyValue<Float>

    @Test fun `a size that changes with the zoom goes back as an expression`() {
        val raw = JsonParser.parseString("""["interpolate",["linear"],["zoom"],8,9,12,10]""").asJsonArray
        val set = GooglePlaceLayers.takenSize(copied(raw))
        assertEquals("text-size", set.name)
        // What the setter looks at: it turns an Expression into what MapLibre reads, and passes everything else through.
        assertTrue(PropertyValue::class.java.getField("value").get(set) is Expression)
    }

    @Test fun `a plain size goes back as it came`() {
        val size = copied(14f)
        assertSame(size, GooglePlaceLayers.takenSize(size))
    }
}
