package app.vela.ui.map

import android.content.Context
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point
import android.graphics.RectF
import app.vela.R
import app.vela.core.airport.AirportIdentity
import app.vela.core.airport.WaitFigure
import app.vela.core.airport.WaitSeverity
import app.vela.ui.place.AirportWaits

/**
 * The "Security ~5 min" second line under an airport's name on the map (SPEC 5.6c).
 *
 * The basemap's own airport label (layer `airport`, `aerodrome_label` features, which carry the IATA code) is left
 * untouched: this is a separate symbol layer on a GeoJSON source of its own, placed right under the name, so no
 * data-driven paint touches a basemap layer. Each tick (while the app is in the foreground and the camera moved)
 * it reads which registry airports are drawn, asks [AirportWaits] for any without a recent answer (at most one
 * request per airport per [ASK_MS], and the repository's own cache sits under that), and draws a line for each
 * that has a fresh figure. Nothing is requested for an airport that is not on screen, and nothing offline, under
 * Low data or with the setting off.
 */
internal object AirportWaitChip {
    internal const val SRC = "vela-airport-wait-src"
    internal const val LAYER_PREFIX = "vela-airport-wait-"
    private const val BASEMAP_LAYER = "airport"
    private const val MIN_ZOOM = 9.5
    private const val TICK_MS = 1_200L
    private const val REQUERY_MS = 10_000L
    internal const val ASK_MS = 3 * 60_000L
    private const val NAME_SIZE_PX = 12f   // the basemap airport label's text-size
    private const val NAME_LINE_EM = 1.2f  // MapLibre's default line height
    private const val NAME_OFFSET_EM = 0.6f // the basemap label's text-offset
    private const val CHIP_SIZE_PX = 11f
    private const val CHAR_PX = 5.7f       // average advance of Noto Sans Regular (the basemap label font) at 12 px, spaces included
    private const val NAME_WRAP_PX = 108f  // text-max-width 9 em at 12 px
    private const val MAX_LINES = 3

    /** The glyph stack both glyph hosts carry: OpenFreeMap's and Vela's own font host serve only the Noto names. */
    internal const val FALLBACK_FONT = "Noto Sans Regular"

    /**
     * The chip's glyph stack: the basemap airport label's own, so the chip draws wherever that label does. The live
     * style asks for "Noto Sans Regular"; "Roboto Regular" (the bundled offline style's name) answers 404 on both
     * glyph hosts, and a symbol whose glyphs fail to load is dropped without a trace, which hid the chip on the
     * online map.
     */
    internal fun chipFont(basemapFont: Array<String>?): Array<String> =
        basemapFont?.takeIf { it.isNotEmpty() } ?: arrayOf(FALLBACK_FONT)

    /**
     * How many lines the basemap wraps [name] to, 1 to [MAX_LINES]. MapLibre balances its lines: it breaks into
     * ceil(total width / max width) lines of similar width, so the count follows the whole name's width, not a
     * greedy fill (a greedy count gave three lines for a name the map draws on two).
     */
    internal fun nameLines(name: String): Int {
        val chars = name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ").length
        return Math.ceil((chars * CHAR_PX / NAME_WRAP_PX).toDouble()).toInt().coerceIn(1, MAX_LINES)
    }

    /** The chip's text offset below its anchor point, in ems of the chip's own text size, for a name of [lines] lines. */
    internal fun offsetEm(lines: Int): Float =
        (NAME_OFFSET_EM * NAME_SIZE_PX + lines * NAME_SIZE_PX * NAME_LINE_EM + 1f) / CHIP_SIZE_PX

    /** The map color for a severity: Google's traffic green, amber and red; paler on dark and satellite grounds. */
    internal fun colorFor(severity: WaitSeverity, pale: Boolean): String = when (severity) {
        WaitSeverity.GREEN -> if (pale) "#81C995" else "#188038"
        WaitSeverity.AMBER -> "#E8923D"
        WaitSeverity.RED -> if (pale) "#F28B82" else "#D93838"
        WaitSeverity.UNKNOWN -> if (pale) "#ABABAB" else "#5F6368"
    }

    internal fun textFor(context: Context, f: WaitFigure): String =
        if (f.openEnded) context.getString(R.string.airport_security_short_open, f.minutes)
        else context.getString(R.string.airport_security_short, f.minutes)

    private class Shown(val iata: String, val lng: Double, val lat: Double, val name: String)

    suspend fun run(context: Context, map: MapLibreMap, style: Style, dark: Boolean, satellite: Boolean) {
        val asked = HashMap<String, Long>()
        var shown: List<Shown> = emptyList()
        var lastCam = ""
        var lastQueryMs = 0L
        var prevTickCam = "" // the camera one tick ago: the query runs only once the camera has held still a whole tick
        var lastPush = ""
        try {
            coroutineScope {
                while (isActive) {
                    val now = System.currentTimeMillis()
                    if (style.isFullyLoaded) runCatching {
                        val zoom = map.cameraPosition.zoom
                        if (!AirportWaits.allowed() || zoom < MIN_ZOOM || style.getLayer(BASEMAP_LAYER) == null) {
                            shown = emptyList()
                        } else {
                            val cp = map.cameraPosition
                            val cam = "%.2f/%.4f/%.4f".format(cp.zoom, cp.target?.latitude ?: 0.0, cp.target?.longitude ?: 0.0)
                            // A full-screen rendered query, at camera rest only: it can wait on a busy renderer. Until then the last answer stands.
                            val still = cam == prevTickCam
                            prevTickCam = cam
                            if (still && (cam != lastCam || now - lastQueryMs >= REQUERY_MS)) {
                                lastCam = cam
                                lastQueryMs = now
                                shown = visibleAirports(map)
                            }
                            for (a in shown) {
                                val fresh = AirportWaits.fresh(a.iata, now)
                                val stale = fresh == null || now - fresh.fetchedAtMs >= ASK_MS
                                if (stale && now - (asked[a.iata] ?: 0L) >= ASK_MS) {
                                    asked[a.iata] = now
                                    launch { AirportWaits.load(a.iata) }
                                }
                            }
                        }
                        lastPush = push(context, style, shown, now, dark, satellite, lastPush)
                    }
                    delay(TICK_MS)
                }
            }
        } finally {
            // This runs when the effect is cancelled, which a style reload does: the style held here is then no longer the loaded one.
            if (style.isFullyLoaded) runCatching { (1..MAX_LINES).forEach { style.removeLayer(LAYER_PREFIX + it) } }
            if (style.isFullyLoaded) runCatching { style.removeSource(SRC) }
        }
    }

    private fun visibleAirports(map: MapLibreMap): List<Shown> {
        val screen = RectF(0f, 0f, map.width, map.height)
        val seen = HashSet<String>()
        val out = ArrayList<Shown>()
        val style = map.style
        // Prefer Google's painted airport pin or selected airport pin when visible so the wait chip
        // sits directly under the airport label rather than an offset basemap aerodrome_label.
        val googleLayers = listOf("vela-selected-pin", "vela-ambient-pins", "vela-google-area")
            .filter { style?.getLayer(it) != null }
            .toTypedArray()
        if (googleLayers.isNotEmpty()) {
            val gRendered = runCatching { map.queryRenderedFeatures(screen, *googleLayers) }.getOrDefault(emptyList())
            for (f in gRendered) {
                val pt = f.geometry() as? Point ?: continue
                val name = runCatching { f.getStringProperty("name") ?: f.getStringProperty("title") }.getOrNull()?.trim().orEmpty()
                if (name.isEmpty()) continue
                val iata = AirportIdentity.iataFor(name, category = null, lat = pt.latitude(), lng = pt.longitude()) ?: continue
                if (!AirportWaits.repository.isSupported(iata) || !seen.add(iata)) continue
                out += Shown(iata, pt.longitude(), pt.latitude(), name)
            }
        }
        val rendered = map.queryRenderedFeatures(screen, BASEMAP_LAYER)
        for (f in rendered) {
            val iata = AirportIdentity.registered(runCatching { f.getStringProperty("iata") }.getOrNull()) ?: continue
            if (!AirportWaits.repository.isSupported(iata) || !seen.add(iata)) continue
            val pt = f.geometry() as? Point ?: continue
            val name = runCatching { f.getStringProperty("name_en") ?: f.getStringProperty("name") }.getOrNull().orEmpty()
            out += Shown(iata, pt.longitude(), pt.latitude(), name)
        }
        return out
    }

    /** Draws the chips for [shown] that have a fresh figure; returns the content key so an unchanged frame is skipped. */
    private fun push(context: Context, style: Style, shown: List<Shown>, now: Long, dark: Boolean, satellite: Boolean, lastKey: String): String {
        val pale = dark || satellite
        val features = ArrayList<Feature>()
        val key = StringBuilder()
        for (a in shown) {
            val wait = AirportWaits.fresh(a.iata, now) ?: continue
            val figure = AirportWaits.figure(a.iata, now) ?: continue
            val text = textFor(context, figure)
            val lines = nameLines(a.name)
            val f = Feature.fromGeometry(Point.fromLngLat(a.lng, a.lat))
            f.addStringProperty("text", text)
            f.addStringProperty("color", colorFor(wait.severity, pale))
            f.addNumberProperty("lines", lines)
            features += f
            key.append(a.iata).append(text).append(lines).append(';')
        }
        key.append(pale).append(satellite)
        val k = key.toString()
        if (k == lastKey && style.getSource(SRC) != null) return lastKey
        android.util.Log.i("VelaAirport", "chip push drawn=${features.size} onScreen=${shown.joinToString(",") { it.iata }}")
        val fc = FeatureCollection.fromFeatures(features)
        val src = style.getSourceAs<GeoJsonSource>(SRC)
        if (src != null) src.setGeoJson(fc) else style.addSource(GeoJsonSource(SRC, fc))
        ensureLayers(style, dark, satellite, show = features.isNotEmpty())
        return k
    }

    private fun ensureLayers(style: Style, dark: Boolean, satellite: Boolean, show: Boolean = false) {
        val halo = if (satellite) "#000000" else if (dark) "#1B2432" else "#FFFFFF"
        val vis = if (show) Property.VISIBLE else Property.NONE
        val font = chipFont(runCatching { (style.getLayer(BASEMAP_LAYER) as? SymbolLayer)?.textFont?.value }.getOrNull())
        for (lines in 1..MAX_LINES) {
            val id = LAYER_PREFIX + lines
            val existing = style.getLayer(id) as? SymbolLayer
            if (existing != null) {
                existing.setProperties(PropertyFactory.textHaloColor(halo), PropertyFactory.visibility(vis))
                continue
            }
            val layer = SymbolLayer(id, SRC).withProperties(
                PropertyFactory.textField(Expression.get("text")),
                PropertyFactory.textFont(font),
                PropertyFactory.textSize(CHIP_SIZE_PX),
                PropertyFactory.textColor(Expression.toColor(Expression.get("color"))),
                PropertyFactory.textHaloColor(halo),
                PropertyFactory.textHaloWidth(1f),
                PropertyFactory.textHaloBlur(0.5f),
                PropertyFactory.textAnchor(Property.TEXT_ANCHOR_TOP),
                PropertyFactory.textOffset(arrayOf(0f, offsetEm(lines))),
                PropertyFactory.textAllowOverlap(true),
                PropertyFactory.textIgnorePlacement(true),
                PropertyFactory.textPitchAlignment(Property.TEXT_PITCH_ALIGNMENT_VIEWPORT),
                PropertyFactory.textRotationAlignment(Property.TEXT_ROTATION_ALIGNMENT_VIEWPORT),
                PropertyFactory.visibility(vis),
            )
            layer.setFilter(Expression.eq(Expression.get("lines"), Expression.literal(lines)))
            layer.minZoom = 10f
            style.place(layer, MapLayerOrder.airportWaits(StyleStack(style)))
        }
    }
}
