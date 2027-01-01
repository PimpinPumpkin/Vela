package org.maplibre.android.location

import app.vela.ui.map.paintAtOnce
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory

/**
 * The drive's arrow drawn by the map itself, in MapLibre's location indicator layer (SPEC 4.7, The
 * drive's arrow). The layer and its properties are package-private to `org.maplibre.android.location`,
 * which is why this file is in that package.
 *
 * The position, the bearing and the camera of one main-thread tick reach the render thread in one
 * update, so the arrow and the road under it are always drawn from the same frame. A view over the
 * map is composed by the app's own renderer and lands a frame or more ahead of the map.
 *
 * The layer is looked up on each call and never kept: after a style reload a kept one points into a
 * style that is gone.
 */
object DriveArrowLayer {
    /** The layer [id] at the top of [style], drawing nothing until [show]. */
    fun create(id: String): org.maplibre.android.style.layers.Layer =
        LocationIndicatorLayer(id).apply {
            paintAtOnce() // each value is the frame's own
            setProperties(
                // 1 keeps the arrow one width at any tilt and wherever it is on screen, as the
                // overlay did; 0 would shrink it toward the horizon.
                LocationPropertyFactory.perspectiveCompensation(1f),
                LocationPropertyFactory.accuracyRadius(0f),
                PropertyFactory.visibility(Property.NONE),
            )
        }

    /** Draws [image] (a name on the style) at the point, [bearing] degrees from north, [size] times
     *  the image's own size. False when the style has no such layer. */
    fun show(style: Style, id: String, lat: Double, lng: Double, bearing: Double, image: String, size: Float): Boolean {
        val layer = style.getLayer(id) as? LocationIndicatorLayer ?: return false
        layer.setProperties(
            LocationPropertyFactory.location(arrayOf(lat, lng, 0.0)),
            LocationPropertyFactory.bearing(bearing),
            LocationPropertyFactory.bearingImage(image),
            LocationPropertyFactory.bearingImageSize(size),
            PropertyFactory.visibility(Property.VISIBLE),
        )
        return true
    }

    /** Moves the shown arrow. */
    fun move(style: Style, id: String, lat: Double, lng: Double, bearing: Double) {
        (style.getLayer(id) as? LocationIndicatorLayer)?.setProperties(
            LocationPropertyFactory.location(arrayOf(lat, lng, 0.0)),
            LocationPropertyFactory.bearing(bearing),
        )
    }

    fun hide(style: Style, id: String) {
        style.getLayer(id)?.setProperties(PropertyFactory.visibility(Property.NONE))
    }
}
