package app.vela.ui.map

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.maplibre.geojson.Feature
import org.maplibre.geojson.Point

/** Street turn bubbles and cross-street callouts carry a "name" property on a Point feature;
 *  tapping them during navigation must never treat them as a POI stop candidate. */
class NavTapFilterTest {

    @Test fun `turn bubble features are excluded from POI taps`() {
        val turnBubble = Feature.fromGeometry(Point.fromLngLat(-121.7405, 38.5468)).apply {
            addStringProperty("name", "5th Street")
            addStringProperty("side", "l")
            addStringProperty("card", "vela-nav-turn-card-l")
        }
        assertTrue(isNavCalloutFeature(turnBubble))
    }

    @Test fun `cross-street callout features are excluded from POI taps`() {
        val crossStreet = Feature.fromGeometry(Point.fromLngLat(-121.7405, 38.5468)).apply {
            addStringProperty("name", "4th Street")
            addNumberProperty("atM", 120.0)
        }
        assertTrue(isNavCalloutFeature(crossStreet))
    }

    @Test fun `ordinary POI features remain tappable`() {
        val poi = Feature.fromGeometry(Point.fromLngLat(-121.7405, 38.5450)).apply {
            addStringProperty("name", "Baskin-Robbins")
            addStringProperty("class", "ice_cream")
        }
        assertFalse(isNavCalloutFeature(poi))
    }
}
