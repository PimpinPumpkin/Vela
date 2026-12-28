package app.vela.ui.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.runtime.mutableStateOf
import app.vela.core.model.LatLng
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

/** The way to the place a drive offers as a stop, on the map while the card is up (SPEC 4.11). */
internal object StopOfferPreview {
    /** Published once per offer by the view model, and cleared with it. */
    val line = mutableStateOf<List<LatLng>>(emptyList())

    /** A finger is on the map: the card's clock waits. */
    val touched = mutableStateOf(false)

    private const val SRC = "vela-stop-preview-src"
    private const val LINE_LAYER = "vela-stop-preview"
    private const val EDGE_LAYER = "vela-stop-preview-edge"
    private const val MARK_LAYER = "vela-stop-preview-a"
    private const val MARK_IMG = "vela-stop-preview-a-img"
    private const val MARK_PROP = "stopA"

    /** Draws [pts] in the colors of an alternate route ([altColor], `fill|edge`), under the route's
     *  own line, and a white disc with an "A" at its end. The source is made with the first offer,
     *  so a map that never shows one pays nothing. */
    fun draw(style: Style, pts: List<LatLng>, altColor: String, width: Expression, edgeWidth: Expression, edgeGap: Expression, density: Float) {
        if (style.getSource(SRC) == null) {
            if (pts.size < 2) return
            addLayers(style, width, edgeWidth, edgeGap, density)
        }
        style.getLayer(LINE_LAYER)?.setProperties(PropertyFactory.lineColor(altColor.substringBefore('|')))
        style.getLayer(EDGE_LAYER)?.setProperties(PropertyFactory.lineColor(altColor.substringAfter('|')))
        val feats = if (pts.size < 2) emptyList() else listOf(
            Feature.fromGeometry(LineString.fromLngLats(pts.map { Point.fromLngLat(it.lng, it.lat) })),
            Feature.fromGeometry(Point.fromLngLat(pts.last().lng, pts.last().lat)).apply { addBooleanProperty(MARK_PROP, true) },
        )
        style.getSourceAs<GeoJsonSource>(SRC)?.setGeoJson(FeatureCollection.fromFeatures(feats))
    }

    private fun addLayers(style: Style, width: Expression, edgeWidth: Expression, edgeGap: Expression, density: Float) {
        style.addImage(MARK_IMG, mark(density))
        style.addSource(GeoJsonSource(SRC))
        val fill = LineLayer(LINE_LAYER, SRC).withProperties(
            PropertyFactory.lineWidth(width),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        )
        style.place(fill, MapLayerOrder.alternates(StyleStack(style)))
        val edge = LineLayer(EDGE_LAYER, SRC).withProperties(
            PropertyFactory.lineWidth(edgeWidth),
            PropertyFactory.lineGapWidth(edgeGap),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        )
        style.addLayerAbove(edge, LINE_LAYER)
        val a = SymbolLayer(MARK_LAYER, SRC).withFilter(Expression.has(MARK_PROP)).withProperties(
            PropertyFactory.iconImage(MARK_IMG),
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(true),
        )
        style.place(a, MapLayerOrder.besideResults(StyleStack(style)))
    }

    private fun mark(density: Float): Bitmap {
        val px = (20f * density).toInt().coerceAtLeast(8)
        val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val c = px / 2f
        val r = c - density
        canvas.drawCircle(c, c, r, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
        canvas.drawCircle(c, c, r, Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = density; color = Color.parseColor("#BDC1C6") })
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.DEFAULT_BOLD
            color = Color.parseColor("#202124")
            textSize = 11.5f * density
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText("A", c, c - (text.ascent() + text.descent()) / 2f, text)
        return bmp
    }
}
