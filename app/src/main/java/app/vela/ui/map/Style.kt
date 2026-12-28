package app.vela.ui.map

import android.graphics.Bitmap
import java.lang.ref.WeakReference
import org.maplibre.android.maps.ImageContent
import org.maplibre.android.maps.ImageStretches
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.light.Light
import org.maplibre.android.style.sources.Source

internal typealias StyleBuilder = org.maplibre.android.maps.Style.Builder

/**
 * The map's style, safe to hold. MapLibre's own `Style` throws from every call once a newer one is
 * asked for ("Calling getLayer when a newer style is loading/has loaded") or its map is destroyed.
 * Whatever keeps one past the call that gave it (an effect, a delayed runnable, a job back from
 * another thread) can meet that after a switch to light, dark, satellite or another map look. Here
 * a style that is no longer the map's has no layers, sources or images, and takes none.
 *
 * The app uses this class; MapLibre's is named in this file alone (StyleGuardTest). [styleNow] and
 * [loadStyle] give it out, always the same object for the same style, so `===` tells two styles
 * apart. Main thread, like the map.
 *
 * What a replaced style did not take is not made up for here. Whoever remembers what it has put on
 * the map remembers for which style, or is reset when a new one has loaded.
 */
class Style private constructor(private val own: org.maplibre.android.maps.Style) {
    /** False from the moment a newer style is asked for, or the map is destroyed, and for good. */
    val isFullyLoaded: Boolean get() = own.isFullyLoaded

    private inline fun <T> now(gone: T, use: (org.maplibre.android.maps.Style) -> T): T =
        if (own.isFullyLoaded) use(own) else gone

    val layers: List<Layer> get() = now(emptyList()) { it.layers }
    fun getLayer(id: String): Layer? = now(null) { it.getLayer(id) }
    fun addLayer(layer: Layer) = now(Unit) { it.addLayer(layer) }
    fun addLayerAbove(layer: Layer, above: String) = now(Unit) { it.addLayerAbove(layer, above) }
    fun addLayerBelow(layer: Layer, below: String) = now(Unit) { it.addLayerBelow(layer, below) }
    fun addLayerAt(layer: Layer, index: Int) = now(Unit) { it.addLayerAt(layer, index) }
    fun removeLayer(id: String): Boolean = now(false) { it.removeLayer(id) }
    fun removeLayer(layer: Layer): Boolean = now(false) { it.removeLayer(layer) }

    val sources: List<Source> get() = now(emptyList()) { it.sources }
    fun getSource(id: String?): Source? = now(null) { it.getSource(id) }
    @Suppress("UNCHECKED_CAST") // as MapLibre's own
    fun <T : Source> getSourceAs(id: String): T? = getSource(id) as T?
    fun addSource(source: Source) = now(Unit) { it.addSource(source) }
    fun removeSource(id: String): Boolean = now(false) { it.removeSource(id) }
    fun removeSource(source: Source): Boolean = now(false) { it.removeSource(source) }

    fun getImage(id: String): Bitmap? = now(null) { it.getImage(id) }
    fun addImage(id: String, image: Bitmap) = now(Unit) { it.addImage(id, image) }
    fun addImage(id: String, image: Bitmap, sdf: Boolean) = now(Unit) { it.addImage(id, image, sdf) }
    fun addImage(id: String, image: Bitmap, stretchX: List<ImageStretches>, stretchY: List<ImageStretches>, content: ImageContent?) =
        now(Unit) { it.addImage(id, image, stretchX, stretchY, content) }

    val light: Light? get() = now(null) { it.light }

    internal companion object {
        /** Every style still held by someone. Weak: a style holds its map, and with it the screen. */
        private val held = ArrayList<WeakReference<Style>>(4)

        fun of(own: org.maplibre.android.maps.Style): Style {
            for (i in held.indices) held[i].get()?.let { if (it.own === own) return it }
            held.removeAll { it.get()?.isFullyLoaded != true }
            return Style(own).also { held += WeakReference(it) }
        }
    }
}

/** The map's style, or null while one is loading and on a map that is destroyed. */
internal val MapLibreMap.styleNow: Style? get() = style?.let { Style.of(it) }

/** Asks for a new style; the one before is gone at once. [then] runs when the new one is there,
 *  unless a still newer one was asked for or the map is destroyed. */
internal fun MapLibreMap.loadStyle(builder: StyleBuilder, then: (Style) -> Unit) =
    setStyle(builder) { then(Style.of(it)) }
