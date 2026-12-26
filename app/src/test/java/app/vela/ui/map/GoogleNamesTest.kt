package app.vela.ui.map

import com.google.gson.JsonParser
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.PropertyValue

class GoogleNamesTest {
    @Test fun anExpressionReadBackGoesBackAsAnExpression() {
        val json = """["step",["zoom"],["literal",["Roboto Regular"]],15,["literal",["Roboto Medium"]]]"""
        val read = PropertyValue("text-font", JsonParser.parseString(json).asJsonArray)
        assertTrue(worn(read).value is Expression)
    }

    @Test fun aPlainValueIsLeftAsItIs() {
        val read = PropertyValue("text-font", arrayOf("Roboto Regular"))
        assertSame(read, worn(read))
    }
}
