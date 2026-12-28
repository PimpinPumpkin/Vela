package app.vela.ui.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import app.vela.core.data.DrivingConvention
import app.vela.core.gtiles.GBadge
import app.vela.core.gtiles.GRoadNumbers
import app.vela.core.gtiles.GTile
import app.vela.ui.AppTune
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.sinh
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer

/**
 * Road numbers where Google puts them ([GRoadNumbers]), from the first zoom Google's ground is drawn: which of them stands goes by the road's rank. Each
 * wears the road's own sign ([RoadBadges]); exit numbers and the boards of interchanges and station exits come with them. The basemap's numbers end while
 * Google's stand and fill the screen ([replaces]). Not in a drive. Dial `googleRoadNumbers` 0 turns it off.
 */
internal object GoogleNumbers {
    /** Coarse tiles are drawn to [CLOSE], close ones from there on. */
    private const val CLOSE = 16f
    private const val NEAR_ID = "vela-gstreet-badge"
    private const val FAR_ID = "vela-gstreet-badge-far"
    /** Boards take their room before the places, so they are layers of their own, higher up. */
    private const val NEAR_BOARDS = "vela-gboard"
    private const val FAR_BOARDS = "vela-gboard-far"
    /** A picture's name: `vela-gnum|<size>|<form>|<text>`. */
    const val PICTURE = "vela-gnum|"
    private const val EXIT = "exit"
    private const val INTERCHANGE = "ic"
    private const val STATION_EXIT = "gate"

    /** Google draws them larger close in: its plate for B51 is 31 px wide at its zoom 16 and 46 at 19, the interstate 27 at 17 and 41 at 19. The US
     *  highway's and the circle grow less ([round]), the letters less still, an exit's number least; the lines keep their width. */
    private class Size(val plate: Float, val round: Float, val letters: Float, val exit: Float)
    private val SIZES = mapOf("g1" to Size(1f, 1f, 1f, 1f), "g2" to Size(1.25f, 1.1f, 1.15f, 1.12f), "g3" to Size(1.5f, 1.37f, 1.3f, 1.25f))

    /** The sign of a letter style where the road's class and number do not tell it: Ontario's and Quebec's, Japan's national and prefectural roads. */
    private val SIGNS = mapOf(
        "CA" to mapOf(20120 to "chev.w", 20285 to "chev.w", 20288 to "trap.w", 20140 to "chev.g"),
        "JP" to mapOf(19300 to "tri.b", 19301 to "tri.b", 20270 to "tri.b", 20174 to "side.b", 19543 to "half.g"),
    )
    /** The color of a plain board by its letter style, read off Google's screens in Spain, Germany, Lithuania, Poland and Nepal: Spain's A-333 is green,
     *  A-339 red and A-4154 yellow, all three of one class and prefix. A form with an outline of its own stays the table's. */
    private val PLAIN = mapOf(19287 to "r", 20046 to "g", 19065 to "g", 20185 to "y", 20045 to "y", 19386 to "y", 20191 to "y", 19667 to "b", 19069 to "b")
    private const val INTERSTATE_INK = 20195
    private const val US_INK = 20164
    private const val STATE_INK = 20196
    private const val COUNTY_INK = 20165
    private const val EXIT_INK = 5938

    fun enabled() = AppTune.on("googleRoadNumbers", true)

    /** The sign of [b] in a tile whose middle lies in [iso]; null: none. */
    internal fun badge(b: GBadge, iso: String): RoadBadges.Badge? = when (b.ink) {
        EXIT_INK -> RoadBadges.Badge(EXIT, b.text)
        GRoadNumbers.INTERCHANGE_INK -> RoadBadges.Badge(INTERCHANGE, b.text)
        GRoadNumbers.STATION_EXIT_INK, GRoadNumbers.STATION_EXIT_INK_2 -> RoadBadges.Badge(STATION_EXIT, b.text)
        INTERSTATE_INK -> RoadBadges.of(iso, "us-interstate", b.cls, null, b.text)
        US_INK -> RoadBadges.of(iso, "us-highway", b.cls, null, b.text)
        STATE_INK -> RoadBadges.of(iso, "us-state", b.cls, null, b.text)
        COUNTY_INK -> RoadBadges.of("US", "us-state", b.cls, null, "CR " + b.text)
        else -> SIGNS[iso]?.get(b.ink)?.let { RoadBadges.Badge(it, b.text) }
            ?: RoadBadges.of(iso, null, b.cls, null, b.text)?.let { r -> if (r.form.length == 1) r.copy(form = PLAIN[b.ink] ?: r.form) else r }
    }

    /** What names the pictures of a tile's numbers, by the country its middle lies in; null when switched off. Worker. */
    fun namer(t: GTile): ((GBadge) -> String?)? {
        if (!enabled()) return null
        val iso by lazy {
            val n = (1L shl t.z).toDouble()
            DrivingConvention.countryAt(Math.toDegrees(atan(sinh(PI * (1 - 2 * (t.y + 0.5) / n)))), (t.x + 0.5) / n * 360 - 180)
        }
        return { b -> badge(b, iso)?.let { "${it.form}|${it.text}" } }
    }

    /** The layers of one level on its source; [near]: the close tiles'. */
    fun install(style: Style, source: String, near: Boolean, drive: Boolean) {
        if (!enabled()) return
        for (boards in listOf(false, true)) {
            val id = if (boards) (if (near) NEAR_BOARDS else FAR_BOARDS) else if (near) NEAR_ID else FAR_ID
            if (style.getLayer(id) != null) continue
            val l = SymbolLayer(id, source)
            val board = Expression.has(GRoadNumbers.BOARD)
            l.setFilter(
                Expression.all(
                    Expression.eq(Expression.get("c"), Expression.literal(GRoadNumbers.KIND)), if (boards) board else Expression.not(board),
                    Expression.lte(Expression.get(GRoadNumbers.FROM), Expression.product(Expression.literal(10), Expression.zoom())),
                ),
            )
            l.minZoom = if (near) CLOSE else GoogleAreasPlan.MIN_ZOOM.toFloat()
            if (!near) l.maxZoom = CLOSE
            fun of(size: String) = Expression.concat(Expression.literal("$PICTURE$size|"), Expression.get("b"))
            l.setProperties(
                PropertyFactory.iconImage(Expression.step(Expression.zoom(), of("g1"), Expression.stop(17f, of("g2")), Expression.stop(18f, of("g3")))),
                PropertyFactory.symbolSortKey(Expression.get(GRoadNumbers.FROM)), PropertyFactory.iconPadding(2f),
                PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_VIEWPORT), PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_VIEWPORT),
            )
            style.place(l, if (boards) MapLayerOrder.googleBoards(StyleStack(style)) else MapLayerOrder.exitShields(StyleStack(style)))
        }
        paint(style, drive)
    }

    fun paint(style: Style, drive: Boolean) {
        val on = PropertyFactory.visibility(if (!drive && enabled()) Property.VISIBLE else Property.NONE)
        for (id in listOf(FAR_ID, NEAR_ID, FAR_BOARDS, NEAR_BOARDS)) style.getLayer(id)?.setProperties(on)
    }

    fun drop(style: Style) { for (id in listOf(FAR_ID, NEAR_ID, FAR_BOARDS, NEAR_BOARDS)) style.getLayer(id)?.let { style.removeLayer(it) } }

    /** A layer of the basemap whose numbers Google's stand in for. */
    fun replaces(id: String) = id in MapLayerOrder.BASEMAP_SHIELDS || id == MapLayerOrder.EXIT_SHIELD

    /** The picture a name of ours asks for. */
    fun picture(id: String, d: Float, dark: Boolean): Bitmap? {
        val (size, form, text) = id.removePrefix(PICTURE).split('|', limit = 3).takeIf { it.size == 3 } ?: return null
        val of = SIZES[size] ?: return null
        return when (form) {
            EXIT -> exitSign(text, d * of.exit)
            // 86 x 48 px with two lines and 27 with one at 1.75 px a dp, on Google's screen.
            INTERCHANGE -> board(text, d, 0xFF569536.toInt(), 0xFF497D38.toInt(), 0xFFFFFFFF.toInt(), 10f, 2.6f, 15.7f, 11.7f)
            STATION_EXIT -> board(text, d, if (dark) 0xFFFFD600.toInt() else 0xFFFDD663.toInt(), if (dark) 0xFFC5A501.toInt() else 0xFFF5B338.toInt(), 0xFF3C4043.toInt(), 12f, 6.3f, 22.3f, 14.3f)
            else -> {
                if (!RoadBadges.known(form)) return null
                val s = if (form.substringBefore('.') in setOf("us", "round")) of.round else of.plate
                RoadBadges.bitmap(RoadBadges.Badge(form, text), if (dark) RoadBadges.Look.NIGHT else RoadBadges.Look.DAY, d * s, rim = 1 / s, letters = of.letters / s)
            }
        }
    }

    /** A freeway exit's number: 48 x 28 px with its white line on Google's screen at 1.75 px a dp. */
    private fun exitSign(text: String, d: Float): Bitmap {
        val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); textSize = 9.6f * d; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); textAlign = Paint.Align.CENTER }
        val bmp = RoadShields.pill(ink.measureText(text) / d + 7f, d, 17f, fill = 0xFF53B181.toInt(), edge = 0xFFFFFFFF.toInt(), rDp = 0.5f)
        Canvas(bmp).drawText(text, bmp.width / 2f, bmp.height / 2f - (ink.ascent() + ink.descent()) / 2f, ink)
        return bmp
    }

    /** A square board with a line of text or several: [sp] the letters, [side] dp beside them, [one] dp high with one line and [step] more with each other. */
    private fun board(text: String, d: Float, fill: Int, edge: Int, ink: Int, sp: Float, side: Float, one: Float, step: Float): Bitmap {
        val lines = text.split('\n')
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = sp * d; textAlign = Paint.Align.CENTER }
        val w = Math.ceil(lines.maxOf { paint.measureText(it) } + 2.0 * side * d).toInt(); val h = Math.round((one + step * (lines.size - 1)) * d)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(edge)
        val rim = maxOf(1f, Math.round(d * 0.6f).toFloat())
        c.drawRect(rim, rim, w - rim, h - rim, Paint().apply { color = fill })
        paint.color = ink
        lines.forEachIndexed { i, l -> c.drawText(l, w / 2f, (one / 2 + step * i) * d - (paint.ascent() + paint.descent()) / 2f, paint) }
        return bmp
    }
}
