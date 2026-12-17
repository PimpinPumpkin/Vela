package app.vela.ui.map

import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection

/**
 * Hides a GeoJSON source's data without removing the source. A removed source loses its native peer while a
 * `setGeoJson` may still be parsing on the worker; the update's completion then runs against the gone peer
 * (SIGSEGV on the main thread in MapLibre 13.8.0's `GeoJSONSource::setAsync` callback, null at +8). The source
 * stays for the style's life and only its layers come and go, so every add path takes an existing source.
 */
internal fun emptyKeepingSource(src: GeoJsonSource) = src.setGeoJson(FeatureCollection.fromFeatures(emptyList<Feature>()))

/**
 * The per-style rule: a `Style` is valid only until the next style load (MapLibre throws "Calling getSource when a newer
 * style is loading/has loaded" on a stale one), and a source object belongs to the style it was added to. So both helpers
 * below take the style the caller holds NOW and do nothing once it is no longer the loaded one; they never keep a source
 * or a style between calls.
 */

/** Adds an empty GeoJSON source [id] unless the style already has it (a kept source, see [emptyKeepingSource]). */
internal fun org.maplibre.android.maps.Style.ensureEmptyGeoJson(id: String) {
    if (!isFullyLoaded) return
    if (getSource(id) == null) addSource(GeoJsonSource(id, FeatureCollection.fromFeatures(emptyList<Feature>())))
}

/** Empties the GeoJSON source [id] when the style has one (see [emptyKeepingSource]); a stale style is left alone. */
internal fun org.maplibre.android.maps.Style.emptyKeepingGeoJson(id: String) {
    if (!isFullyLoaded) return
    (getSource(id) as? GeoJsonSource)?.let { emptyKeepingSource(it) }
}
