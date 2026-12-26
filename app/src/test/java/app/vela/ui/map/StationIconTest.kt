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
        for (o in outputs) {
            assertEquals("case", o[0])
            assertEquals(listOf("has", "sign"), (o[1] as Array<*>).toList())
            assertEquals(listOf("get", "sign"), (o[2] as Array<*>).toList())
        }
    }

    @Test fun `a name keeps as clear of a sign as of a badge`() {
        val f = Feature.fromGeometry(Point.fromLngLat(0.0, 0.0))
        StationBadges.wear(f, "subway", 12f)
        val badge = f.getNumberProperty("g0").toFloat()
        StationBadges.wearSign(f, 12f)
        // Half of the 20 dp sign is farther from the middle than half of the 15.4 dp badge, and the gap grows by that much.
        val more = (GooglePictures.SIGN_DP - 26.8f / 1.74f) / 2f / 12f
        for (i in 0..3) assertEquals(badge + more, f.getNumberProperty("g$i").toFloat(), 0.001f)
    }
}
