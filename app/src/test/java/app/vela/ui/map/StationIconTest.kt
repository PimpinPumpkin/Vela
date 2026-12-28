package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.maplibre.android.style.expressions.Expression
import org.maplibre.geojson.Feature
import org.maplibre.geojson.Point

/** MapLibre refuses a whole property when "zoom" stands anywhere but as the input of the outermost step or interpolate, and the layer then draws no icon. */
class StationIconTest {
    private fun hasZoom(e: Any?): Boolean = e is Array<*> && (e.firstOrNull() == "zoom" || e.any(::hasZoom))

    private fun taken(e: Expression): Boolean {
        val a = e.toArray()
        // ["step", input, ...] and ["interpolate", curve, input, ...]
        val input = when (a[0]) { "step" -> 1; "interpolate" -> 2; else -> return !hasZoom(a) }
        return a.withIndex().all { (i, part) -> i == input || !hasZoom(part) }
    }

    @Test fun `every icon expression of the layers keeps zoom at the top`() {
        for (e in listOf(StationBadges.image(), StationBadges.gap(), StationBadges.stopImage(Expression.get("kind")), Expression.get("icon"), GooglePlaceLayers.PIN_OVERLAP)) {
            assertTrue(e.toString(), taken(e))
        }
        assertFalse(taken(Expression.switchCase(Expression.has("sign"), Expression.get("sign"), StationBadges.gap())))
    }

    @Test fun `every zoom step shows the sign where a station has one`() {
        val a = StationBadges.image().toArray()
        assertEquals("step", a[0])
        val outputs = (2 until a.size step 2).map { a[it] as Array<*> }
        assertEquals(4, outputs.size)
        outputs.forEachIndexed { step, o ->
            assertEquals("case", o[0])
            assertEquals(listOf("has", "sign"), (o[1] as Array<*>).toList())
            val sign = o[2] as Array<*> // the sign's own image of this step
            assertEquals("concat", sign[0])
            assertEquals(listOf("get", "sign"), (sign[1] as Array<*>).toList())
            assertEquals("@$step", sign[2])
        }
    }

    @Test fun `a sign has Google's size at each step, and its name keeps as clear of it as of a badge`() {
        assertEquals(listOf(20f, 20f, 24f, 33f).map { it / 1.74f }, (0..3).map(StationBadges::signDp))
        val f = Feature.fromGeometry(Point.fromLngLat(0.0, 0.0))
        StationBadges.wear(f, "subway", 12f)
        val badge = f.getNumberProperty("g0").toFloat()
        StationBadges.wearSign(f, 12f)
        // The gap grows and shrinks by half of what the sign has more or less than the 15.4 dp badge.
        for (i in 0..3) assertEquals(badge + (StationBadges.signDp(i) - 26.8f / 1.74f) / 2f / 12f, f.getNumberProperty("g$i").toFloat(), 0.001f)
    }
}
