package app.vela.ui.map

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.vector.PathParser
import app.vela.core.data.transit.Transitous
import app.vela.core.gtiles.GNameKind
import app.vela.core.model.LatLng
import app.vela.core.model.MapLabel
import app.vela.core.model.Place
import app.vela.core.model.distanceTo
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.geojson.Feature

/**
 * What the stations and car parks of Google's tiles wear: the marks of a station's operators and the plain rounded square in one row, in the order
 * the tile gives them ("mark-rail+train+mark-underground"), a larger badge for an airport's terminals, and a round P for a car park. The marks are
 * drawn here after the operators' own signs, so that a station is known by the sign over its door; one look in both themes. Sizes are px at 1.74 px
 * per dp, as in [PlacePins], and grow with the zoom.
 */
internal object StationBadges {
    const val LOT = "vela-gstop-lot"
    const val TERMINAL = "vela-gstop-terminal"
    private const val TERMINAL_SIGN = 55
    /** Look of `GPlaces` to its sign: a letter of the icon font, or a drawing of [PoiGlyphs]. */
    private val SIGNS = mapOf("tram" to 0xe571, "subway" to 0xe56f, "train" to 0xe570, "ferry" to 50, "monorail" to 51, "funicular" to 52, "gondola" to 53, "metro" to 54, "terminal" to TERMINAL_SIGN)

    fun has(look: String): Boolean = look.split('+').all { it in SIGNS || it in ART }

    /** Whether [label]'s station takes Google's sign for its system: it has a picture, and Vela only the plain badge for it
     *  (the marks Vela draws itself, and rows of several, stay). */
    fun signed(label: MapLabel): Boolean = label.pic.isNotEmpty() && '+' !in label.look && !label.look.startsWith("mark-")

    /**
     * The row each stop of [stops] wears on the stop layer, null for its plain badge. A station of Google's in [places] is not drawn beside such a
     * stop ([GooglePlaces.withoutDoubles]), so where it has operators' marks a rail stop near it takes them. Google lists a tube station and the
     * railway station over it apart, and either can lie nearer to the other's stop: a row with a railway's mark goes to a train stop and any other
     * to a metro stop where one is in reach, the nearest pairs first.
     */
    fun rows(stops: List<Transitous.MapStop>, places: List<Place>): List<String?> = worn(stops, places, signs = false).map { it?.look }

    /** [rows] as the station's whole label, and with [signs] also the stations that wear only Google's sign ([signed]). */
    fun worn(stops: List<Transitous.MapStop>, places: List<Place>, signs: Boolean): List<MapLabel?> {
        val kinds = stops.map { stopKind(it.modes) }
        class Near(val station: Int, val stop: Int, val label: MapLabel, val otherKind: Boolean, val m: Double)
        val near = places.flatMapIndexed { i, p ->
            val label = p.mapLabel?.takeIf { it.kind == GNameKind.STATION.name && has(it.look) && ("mark-" in it.look || signs && signed(it)) }
                ?: return@flatMapIndexed emptyList()
            val wants = if (label.look.split('+').any { it in RAILWAYS }) "train" else "metro"
            stops.indices.filter { kinds[it] != "bus" }
                .map { Near(i, it, label, kinds[it] != wants, p.location.distanceTo(LatLng(stops[it].lat, stops[it].lon))) }
                .filter { it.m < GooglePlaces.STATION_TWIN_M }
        }
        val out = MutableList<MapLabel?>(stops.size) { null }
        val placed = HashSet<Int>()
        for (n in near.sortedWith(compareBy({ it.otherKind }, { it.m }))) if (out[n.stop] == null && placed.add(n.station)) out[n.stop] = n.label
        return out
    }
    private val RAILWAYS = setOf("mark-rail", "mark-overground", "mark-elizabeth", "mark-jr", "mark-amtrak", "train")

    /** `icon-image` of the stop layer: Google's sign where a feature has one, else its row, else [plain]. That layer begins at
     *  zoom 15, the rows' last step. */
    fun stopImage(plain: Expression): Expression = Expression.switchCase(
        Expression.has("sign"), Expression.concat(Expression.get("sign"), Expression.literal("@3")),
        Expression.has("st"), Expression.concat(Expression.literal(PREFIX), Expression.get("st"), Expression.literal("@3")),
        plain,
    )

    /** A mark on its own square of [size] units: colors and SVG paths, the lowest first. */
    private class Art(val size: Float, val paint: List<Pair<Int, String>>)

    private fun disc(c: Float, r: Float) = "M${c - r},${c}a$r,$r 0 1,1 ${2 * r},0a$r,$r 0 1,1 ${-2 * r},0z"
    private fun box(a: Float, b: Float, r: Float) = (b - a - 2 * r).let { w ->
        "M${a + r},${a}h${w}a$r,$r 0 0,1 $r,${r}v${w}a$r,$r 0 0,1 ${-r},${r}h${-w}a$r,$r 0 0,1 ${-r},${-r}v${-w}a$r,$r 0 0,1 $r,${-r}z"
    }
    private fun square(size: Float, corner: Float, vararg paint: Pair<Int, String>) = Art(size, listOf(0xFFFFFF to box(0f, size, corner)) + paint)
    private fun roundel(ring: Int, bar: Int) = Art(33f, listOf(0xFFFFFF to disc(16.5f, 16.5f),
        ring to "M4,16.5a12.5,12.5 0 1,1 25,0a12.5,12.5 0 1,1 -25,0zM8,16.5a8.5,8.5 0 1,0 17,0a8.5,8.5 0 1,0 -17,0z", bar to "M1.5,13.5H31.5V19.5H1.5z"))

    private val ART: Map<String, Art> = mapOf(
        "mark-underground" to roundel(0xE41F1F, 0x353C92), "mark-overground" to roundel(0xF58025, 0x1C3F94), "mark-elizabeth" to roundel(0x60399E, 0x1C3F94),
        "mark-rail" to square(33f, 5f, 0xDE433E to "M1.5,11.8H31.5V14.8H1.5zM1.5,17.7H31.5V20.9H1.5z", 0xDE433E to "M7.6,6.9H14.8L24,11.8V14.3L16.8,18V20.9L26.3,25.9H19L9.6,20.9V17.7L16.6,14.8V11.8z"),
        "mark-jr" to square(36f, 5f, 0x028848 to "M4.2,16.4H8.2V20.6C8.2,22 8.8,22.4 10,22.4H12.8C14.1,22.4 14.7,22 14.7,20.6V10.4H28C30.7,10.4 31.8,11.6 31.8,13.8V16.6C31.8,18.9 30.6,20 28.4,20.2L31.8,25.9H27.2L20.3,16.4H26.6C27.7,16.4 28,16 28,15.3C28,14.6 27.7,14.1 26.6,14.1H18.9V20.6C18.9,24.3 17.3,26 13.8,26H9.2C5.8,26 4.2,24.3 4.2,20.6z"),
        "mark-tokyometro" to square(28f, 2.6f, 0x0099CC to box(1.5f, 26.5f, 1.6f), 0xFFFFFF to "M4.4,8.8H8C10.2,8.8 12.3,10.9 14,13C15.7,10.9 17.8,8.8 20,8.8H23.6C24.7,8.8 25,9.8 25,11.4C25,16.4 23.2,20 21.6,21.8H18.4C19,20 20.9,17 21,13C21,12 20.5,11.6 19.7,11.6C18.2,11.6 16.9,12.7 15.4,14.6C17,16.2 17.7,18.2 17.6,20.8H10.4C10.3,18.2 11,16.2 12.6,14.6C11.1,12.7 9.8,11.6 8.3,11.6C7.5,11.6 7,12 7,13C7.1,17 9,20 9.6,21.8H6.4C4.8,20 3,16.4 3,11.4C3,9.8 3.3,8.8 4.4,8.8z", 0x0099CC to "M14,15.8C15.2,16.6 15.7,17.6 15.7,18.8H12.3C12.3,17.6 12.8,16.6 14,15.8z"),
        "mark-toei" to square(36f, 5f, 0x199332 to "M2.2,18C2.2,8.6 9,2 18,2C27,2 33.8,8.6 33.8,18C27,18.6 20.4,23.5 19,34H17C15.6,23.5 9,18.6 2.2,18z"),
        "mark-path" to square(26f, 3.6f, 0x008AC4 to box(1.8f, 24.2f, 2.4f), 0xFFFFFF to "M5,8.8L6.8,6.8H22L20.4,15H9.2L8.4,19.6L4.6,15.4z", 0x008AC4 to "M10.4,8.4H16.6L15.6,13.6H9.4z"),
        "mark-amtrak" to square(36f, 5f, 0x04507C to box(1.4f, 34.6f, 3.8f), 0xFFFFFF to "M3.4,15L13.5,14L20,13.4L13,15.8L7.4,17.2zM9.8,18.2L16,15.2L24.5,14.2L18.6,17.6L13.6,20.2zM15.8,21.2L22,16.2L32.6,13L27,17L21.6,23.2z"),
        "mark-mta" to Art(36f, listOf(0xFFFFFF to disc(18f, 18f), 0x0039A6 to disc(18f, 16.4f), 0xFFFFFF to "M3.6,9.2L9,9.6L10.6,16.8L12.2,9.8L16,10.2V26H13.6V16.5L11.6,26.5H8.6L6.4,16.5V27.6L3,28zM17.4,11.1L24,11.9V14.9L22.2,14.7V25.1L19.4,25.5V14.4L17.4,14.2zM25.8,12.6L28,12.9L29.4,23.8L27.9,24L27.6,21.7H25.8L25.5,24.4L23.9,24.6zM26.1,19.6H27.4L26.8,15.5z")),
    )

    /** The side of a mark at zoom 12 or less, 13, 14, and 15 or more. */
    internal fun sidePx(look: String, step: Int): Float = when (look) {
        "mark-underground" -> floatArrayOf(20f, 23f, 33f, 33f)
        "mark-rail", "mark-overground", "mark-elizabeth" -> floatArrayOf(17f, 19f, 23f, 33f)
        "mark-amtrak", "mark-mta", "mark-path" -> floatArrayOf(20f, 23f, 26f, 36f)
        "mark-jr" -> floatArrayOf(19f, 22f, 26f, 36f)
        "mark-tokyometro" -> floatArrayOf(21f, 24f, 29f, 29f)
        "mark-toei" -> floatArrayOf(23f, 26f, 36f, 36f)
        "train" -> floatArrayOf(BADGE, 31f, 41f, 41f)
        else -> floatArrayOf(BADGE, BADGE, BADGE, BADGE)
    }[step]
    private const val BADGE = 26.8f

    /** Between two of a row: a square keeps 3 px, two marks nearly touch. */
    private fun gapPx(a: String, b: String) = if (a in ART && b in ART) 0.6f else 3f

    internal fun widthPx(look: String, step: Int): Float = look.split('+').let { row ->
        row.sumOf { sidePx(it, step).toDouble() }.toFloat() + row.zipWithNext { a, b -> gapPx(a, b) }.sum()
    }

    /** Gives a map feature its [look] ([image]) and how far its name, [sp] large, stands from the middle of the row at each step ([gap]). */
    fun wear(f: Feature, look: String, sp: Float) {
        f.addStringProperty("st", look)
        for (i in 0..3) f.addNumberProperty("g$i", gapEm(widthPx(look, i), sp))
    }

    /** Google's sign at the steps of [image], px as [sidePx]: 20 px at its app's zoom 14, where the plain badge of Vela's has 27. */
    private val SIGN_SIDES = floatArrayOf(20f, 20f, 24f, 33f)
    fun signDp(step: Int): Float = SIGN_SIDES[step] / PX_PER_DP

    /** A feature that wears Google's sign instead of its row: its name keeps the same air beside the sign. */
    fun wearSign(f: Feature, sp: Float) {
        for (i in 0..3) f.addNumberProperty("g$i", gapEm(SIGN_SIDES[i], sp))
    }

    /** From the middle of a picture [width] px wide to the name, in ems of [sp]. */
    private fun gapEm(width: Float, sp: Float) = NAME_GAP_EM + (width - BADGE) / 2f / (sp * PX_PER_DP)

    /** Google's sign where a feature has one, else its row. MapLibre takes "zoom" only in the outermost step, so the choice is made in each of its stops. */
    fun image(): Expression = byZoom {
        Expression.switchCase(
            Expression.has("sign"), Expression.concat(Expression.get("sign"), Expression.literal("@$it")),
            Expression.concat(Expression.literal(PREFIX), Expression.get("st"), Expression.literal("@$it")),
        )
    }
    fun gap(): Expression = byZoom { Expression.toNumber(Expression.get("g$it")) }
    /** The image of [look] at [step]: what a sign's place holds until Google's picture is there. */
    fun row(look: String, step: Int): String = "$PREFIX$look@$step"
    private fun byZoom(at: (Int) -> Expression): Expression =
        Expression.step(Expression.zoom(), at(0), Expression.stop(13f, at(1)), Expression.stop(14f, at(2)), Expression.stop(15f, at(3)))
    private const val PREFIX = "vela-gst:"
    private const val NAME_GAP_EM = 1.4f
    private const val PX_PER_DP = 1.74f

    private var tf: Typeface? = null
    private var density = 1f
    private var densityDpi = 160
    private var night = false

    /** The two single badges at [density], and the look of the rows; [night]: a dark map without a satellite picture. */
    fun addTo(style: Style, tf: Typeface, density: Float, densityDpi: Int, night: Boolean) {
        this.tf = tf; this.density = density; this.densityDpi = densityDpi; this.night = night
        put(style, TERMINAL, 48f, 48f) { badge(this, tf, TERMINAL_SIGN, night, 24f) }
        put(style, LOT, 48f, 48f) { lot(this, night) }
    }

    /** The pictures of [look] for every step, once a style; before the features that name them are uploaded. */
    fun ensure(style: Style, look: String) {
        val marks = look.split('+')
        for (step in 0..3) put(style, "$PREFIX$look@$step", widthPx(look, step) + 6f, marks.maxOf { sidePx(it, step) } + 6f) { row(this, marks, step) }
    }

    private fun put(style: Style, id: String, w: Float, h: Float, paint: Canvas.() -> Unit) {
        if (style.getImage(id) != null) return
        val unit = density / PX_PER_DP
        val bmp = Bitmap.createBitmap(Math.round(w * unit).coerceAtLeast(1), Math.round(h * unit).coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        bmp.density = densityDpi
        val canvas = Canvas(bmp)
        canvas.scale(unit, unit)
        canvas.paint()
        style.addImage(id, bmp)
    }

    /** 3 px stay free round the row for the squares' shadow. */
    private fun row(canvas: Canvas, marks: List<String>, step: Int) {
        val h = marks.maxOf { sidePx(it, step) } + 6f
        var x = 3f
        marks.forEachIndexed { i, m ->
            val side = sidePx(m, step)
            canvas.save()
            canvas.translate(x, (h - side) / 2f)
            val art = ART[m]
            if (art != null) {
                canvas.scale(side / art.size, side / art.size)
                for ((rgb, d) in art.paint) canvas.drawPath(PathParser().parsePathString(d).toPath().asAndroidPath(), Paint(Paint.ANTI_ALIAS_FLAG).apply { color = rgb or 0xFF000000.toInt() })
            } else tf?.let { face ->
                canvas.scale(side / BADGE, side / BADGE)
                badge(canvas, face, SIGNS[m] ?: 0xe570, night, BADGE / 2f)
            }
            canvas.restore()
            x += side + if (i < marks.lastIndex) gapPx(m, marks[i + 1]) else 0f
        }
    }

    private fun ink(hex: String) = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor(hex) }
    private fun shadow() = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x59000000; maskFilter = BlurMaskFilter(1.8f, BlurMaskFilter.Blur.NORMAL) }

    private fun badge(canvas: Canvas, tf: Typeface, sign: Int, night: Boolean, c: Float) {
        val terminal = sign == TERMINAL_SIGN // as large as a pin, and round at the top
        fun box(half: Float, corner: Float, dy: Float, paint: Paint) {
            if (!terminal) return canvas.drawRoundRect(c - half, c - half + dy, c + half, c + half + dy, corner, corner, paint)
            val r = if (half > 12f) 21f else 17.5f
            val foot = r * 0.56f
            canvas.drawPath(Path().apply { addRoundRect(c - r, c - r + dy, c + r, c + r + dy, floatArrayOf(r, r, r, r, foot, foot, foot, foot), Path.Direction.CW) }, paint)
        }
        box(13.4f, 9.5f, 1.2f, shadow())
        box(13.4f, 9.5f, 0f, ink(if (night) "#657085" else "#FFFFFF"))
        box(11.4f, 7.5f, 0f, ink(if (night) "#C8C8C8" else "#4A6276"))
        val text = ink(if (night) "#191A1C" else "#FFFFFF")
        if (PoiGlyphs.draw(canvas, sign, c, c, if (terminal) 1.75f else 1.2f, text.color)) return
        letter(canvas, text, tf, String(Character.toChars(sign)), 19f, c)
    }

    private fun lot(canvas: Canvas, night: Boolean) {
        val c = 24f
        canvas.drawCircle(c, c + 1.2f, 21.5f, shadow())
        canvas.drawCircle(c, c, 21.5f, ink(if (night) "#6D7B98" else "#FFFFFF"))
        canvas.drawCircle(c, c, 17.5f, ink("#B3C8FF"))
        letter(canvas, ink(if (night) "#191A1C" else "#4C3CFF"), Typeface.create(Typeface.DEFAULT, Typeface.BOLD), "P", 25f, c)
    }

    private fun letter(canvas: Canvas, paint: Paint, tf: Typeface, text: String, size: Float, c: Float) {
        paint.typeface = tf; paint.textSize = size; paint.textAlign = Paint.Align.CENTER
        val fm = paint.fontMetrics
        canvas.drawText(text, c, c - (fm.ascent + fm.descent) / 2f, paint)
    }
}
