package app.vela.ui.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import kotlin.math.ceil

// The turn bubble of a turn at a light or a stop sign (SPEC 4.9, Street callouts), laid out the way
// Google Maps lays out its own: a white callout with the tail, a square tile at the tail's end that
// holds the light or stop sign, and the blue street pill beside it. Google's ratios, measured on
// its night drive frames (1080 px wide, density 2.625) and applied to Vela's pill: the frame's edge
// 0.16 of the pill from the sign (14 px on an 86 px pill), the pill 0.09 of it past the sign (8 px),
// and the frame 0.08 of it around the pill (7 px). A soft dark shadow rims the frame: the map beside
// it is about 12% darker at the top and sides and 37% darker under it, fading out over about 13 px
// below and 4 px elsewhere. Google rings both signs in white and outlines the ring: the light's
// 57 px housing has a white ring about 5 px wide (0.09 of it) inside a near-black line about 1.75
// px wide (0.03), and the stop sign's 55 px red field a white ring about 5 px wide (0.09) inside a
// dark red line about 2.5 px wide (0.04). The bubble draws the map's own art with the same rings.

/** The blue pill's height for one line: the plain turn bubble's blue body (50 px at density 2.625
 *  on the emulator), so a bubble keeps its pill when its turn has a light. */
internal const val TURN_CARD_PILL_DP = 19f
/** The light's dark housing or the stop sign's red field, 0.84 of the pill. The white ring and
 *  its outline come on top, so the whole sign is about 20 dp, 1.05 of the pill. */
internal const val TURN_CARD_GLYPH_DP = 16f
/** The largest the `turnCardGlyphDp` dial makes it: the outlined stop sign, 1.26 times as tall,
 *  still fits the 23 dp callout. */
internal const val TURN_CARD_GLYPH_MAX_DP = 18f
/** The callout of a turn at a light or a stop sign is drawn this much larger than the plain blue
 *  bubble, name and sign included, so the sign reads at a glance: its light housing is then about
 *  21 dp, the 57 px of Google's at density 2.625. The `turnCardScale` dial sets it. */
internal const val TURN_CARD_SCALE = 1.3f
internal const val TURN_CARD_SCALE_MIN = 0.8f
internal const val TURN_CARD_SCALE_MAX = 1.8f
private const val TURN_CARD_EDGE_GAP_DP = 3f
private const val TURN_CARD_PILL_GAP_DP = 2f
private const val TURN_CARD_MARGIN_DP = 2f
/** The name's padding inside the pill, each side. */
private const val TURN_CARD_PAD_DP = 7f
private const val TURN_CARD_PILL_R_DP = 8f
/** How far the tail reaches under the callout. */
private const val TURN_CARD_TAIL_DP = 7f
/** The frame's shadow, Google's faint dark rim: black at [TURN_CARD_SHADOW_ALPHA], blurred
 *  [TURN_CARD_SHADOW_DP], [TURN_CARD_SHADOW_DY_DP] down, so it is darkest under the callout. */
private const val TURN_CARD_SHADOW_DP = 3f
private const val TURN_CARD_SHADOW_DY_DP = 1.5f
private const val TURN_CARD_SHADOW_ALPHA = 0x80
/** Clear room the image keeps around the callout for its shadow, each side. The map offsets the
 *  image by it so the tail's tip still lands on the corner. */
internal const val TURN_CARD_SHADOW_ROOM_DP = 7f

/** The turn bubble's fill, as Google Maps': deep blue on a light map, light cyan on a dark one. */
internal fun turnBubbleFill(dark: Boolean): Int = (if (dark) 0xFF70DCFF else 0xFF0420D2).toInt()

/** The street name on it. */
internal fun turnBubbleInk(dark: Boolean): Int = (if (dark) 0xFF003545 else 0xFFFFFFFF).toInt()

/**
 * The whole bubble for a turn at [control] ([TurnCallout.LIGHT] or [TurnCallout.STOP]) onto
 * [label], reaching to [side] of its tail, as one image at density [d]. The sign is [glyphDp] dp
 * tall in a tile at the tail's end ([turnTileLeft]); the tail's tip is [tailDp] dp in from that end (the map anchors
 * it there), or under the middle for [TurnCallout.CENTER]. The name is the plain bubble's
 * ([turnBubbleFill], [turnBubbleInk]), bold, [textDp] dp, centered, broken into balanced lines past [maxEm] em, in the app language's
 * direction ([rtl]). The frame is white on a light map and a pale blue on a
 * dark one ([dark]), with a soft dark shadow around it. The image keeps
 * [TURN_CARD_SHADOW_ROOM_DP] of clear room on every side for the shadow. Every size of the callout
 * itself (pill, name, sign, gaps, tail) is multiplied by [scale]; the room and the tip's place are
 * not.
 */
internal fun turnCardBitmap(
    label: String, control: String, side: String, rtl: Boolean, dark: Boolean, d: Float,
    textDp: Float, maxEm: Float, tailDp: Float, glyphDp: Float = TURN_CARD_GLYPH_DP, scale: Float = 1f,
): Bitmap {
    // The callout's body at [scale]; the shadow's room and the tail tip's place stay at [d], so the
    // layer's offsets still put the tip on the corner.
    val s = d * scale
    val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT_BOLD
        textSize = textDp * s
        color = turnBubbleInk(dark)
    }
    val wrapW = ceil(minOf(paint.measureText(label), maxEm * textDp * s)).toInt().coerceAtLeast(1)
    val text = StaticLayout.Builder.obtain(label, 0, label.length, paint, wrapW)
        .setAlignment(Layout.Alignment.ALIGN_CENTER)
        .setTextDirection(if (rtl) TextDirectionHeuristics.FIRSTSTRONG_RTL else TextDirectionHeuristics.FIRSTSTRONG_LTR)
        .setBreakStrategy(Layout.BREAK_STRATEGY_BALANCED)
        .setIncludePad(false)
        .build()
    val textW = ceil((0 until text.lineCount).maxOf { text.getLineWidth(it) })
    val lineH = text.height.toFloat() / text.lineCount
    val pillH = TURN_CARD_PILL_DP * s + (text.lineCount - 1) * lineH
    val pillW = textW + 2 * TURN_CARD_PAD_DP * s
    val m = TURN_CARD_MARGIN_DP * s
    val glyph = glyphDp * s
    // The sign's square is as wide as the outlined stop sign; a light stands in its middle.
    val box = glyph * STOP_OUTLINED / STOP_FIELD
    val tileW = (TURN_CARD_EDGE_GAP_DP + TURN_CARD_PILL_GAP_DP) * s + box
    val room = TURN_CARD_SHADOW_ROOM_DP * d
    val frame = RectF(room, room, room + tileW + pillW + m, room + pillH + 2 * m)
    val tip = frame.bottom + TURN_CARD_TAIL_DP * s
    val w = ceil(frame.right + room).toInt()
    val h = ceil(tip + room).toInt()
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val c = Canvas(bmp)

    // The callout and its tail, one path so the shadow runs around both.
    val r = TURN_CARD_PILL_R_DP * s
    val outline = Path().apply { addRoundRect(frame, r + m, r + m, Path.Direction.CW) }
    val base = frame.bottom - 2 * s
    val tail = Path().apply {
        when (side) {
            TurnCallout.RIGHT -> { val x = frame.left + tailDp * d; moveTo(x, base); lineTo(x + 9 * s, base); lineTo(x, tip) }
            TurnCallout.LEFT -> { val x = frame.right - tailDp * d; moveTo(x - 9 * s, base); lineTo(x, base); lineTo(x, tip) }
            else -> { val x = frame.centerX(); moveTo(x - 5.5f * s, base); lineTo(x + 5.5f * s, base); lineTo(x, tip) }
        }
        close()
    }
    outline.op(tail, Path.Op.UNION)
    c.drawPath(
        outline,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (dark) 0xFFE8F0FE.toInt() else 0xFFFFFFFF.toInt()
            setShadowLayer(TURN_CARD_SHADOW_DP * d, 0f, TURN_CARD_SHADOW_DY_DP * d, TURN_CARD_SHADOW_ALPHA shl 24)
        },
    )

    // The pill and the name, centered in it.
    val tileLeft = turnTileLeft(side, rtl)
    val pillX = if (tileLeft) frame.left + tileW else frame.left + m
    val pill = RectF(pillX, frame.top + m, pillX + pillW, frame.top + m + pillH)
    c.drawRoundRect(pill, minOf(r, pillH / 2), minOf(r, pillH / 2), Paint(Paint.ANTI_ALIAS_FLAG).apply { color = turnBubbleFill(dark) })
    c.save()
    c.translate(pill.left + TURN_CARD_PAD_DP * s + (textW - text.width) / 2f, pill.top + (pillH - text.height) / 2f)
    text.draw(c)
    c.restore()

    // The sign, centered on a square as wide as it is tall, the edge gap from the frame's end.
    val cx = if (tileLeft) frame.left + TURN_CARD_EDGE_GAP_DP * s + box / 2 else frame.right - TURN_CARD_EDGE_GAP_DP * s - box / 2
    val cy = frame.centerY()
    c.save()
    if (control == TurnCallout.LIGHT) {
        val k = glyph / LIGHT_HOUSING
        c.translate(cx - LIGHT_ART_W * k / 2, cy - LIGHT_ART_H * k / 2)
        c.scale(k, k)
        drawTrafficLight(c, LIGHT_CARD_RING, LIGHT_CARD_LINE)
    } else {
        val k = glyph / STOP_FIELD
        c.translate(cx - STOP_ART * k / 2, cy - STOP_ART * k / 2)
        c.scale(k, k)
        drawStopSign(c, STOP_CARD_RING, STOP_CARD_LINE)
    }
    c.restore()
    return bmp
}

/** The traffic light's artwork, [LIGHT_ART_W] by [LIGHT_ART_H] units from the canvas origin: a dark
 *  housing in a white [ring] (2 units on the map), and with a [line] a near-black outline around the
 *  ring, as Google draws its light. A ring or line past 2 units reaches out of the art's box. */
internal fun drawTrafficLight(c: Canvas, ring: Float = 2f, line: Float = 0f) {
    val w = LIGHT_ART_W
    val h = LIGHT_ART_H
    fun around(by: Float, paint: Paint) = c.drawRoundRect(3f - by, 3f - by, w - 3f + by, h - 3f + by, 6f + by, 6f + by, paint)
    if (line > 0f) around(ring + line, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF1C1C22.toInt() })
    around(ring, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }) // white rim for contrast on any basemap
    around(0f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF263238.toInt() }) // dark housing
    val cx = w / 2f
    val r = 6f
    c.drawCircle(cx, h * 0.26f, r, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFE53935.toInt() })
    c.drawCircle(cx, h * 0.50f, r, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFB300.toInt() })
    c.drawCircle(cx, h * 0.74f, r, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF43A047.toInt() })
}

/** The stop sign's artwork, [STOP_ART] units square from the canvas origin: a red field in a white
 *  [ring] (about 2.8 units across on the map), and with a [line] a thin dark red outline around the
 *  ring, as Google draws its stop sign. Both are measured across the octagon's sides. */
internal fun drawStopSign(c: Canvas, ring: Float = STOP_MAP_RING, line: Float = 0f) {
    val s = STOP_ART
    val cx = s / 2f
    val cy = s / 2f
    fun octagon(radius: Float) = Path().apply {
        for (k in 0 until 8) {
            val a = Math.toRadians(22.5 + k * 45)
            val x = cx + radius * Math.cos(a).toFloat()
            val y = cy + radius * Math.sin(a).toFloat()
            if (k == 0) moveTo(x, y) else lineTo(x, y)
        }
        close()
    }
    val field = cx - 4f
    if (line > 0f) c.drawPath(octagon(field + (ring + line) / COS_22_5), Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFB0353A.toInt() })
    c.drawPath(octagon(field + ring / COS_22_5), Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }) // rim
    c.drawPath(octagon(field), Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFD32F2F.toInt() }) // red field
    val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt(); textSize = 11f; textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }
    c.drawText("STOP", cx, cy + 4f, label)
}

internal const val LIGHT_ART_W = 30
internal const val LIGHT_ART_H = 60
internal const val STOP_ART = 46
/** The light's dark housing, in art units. */
private const val LIGHT_HOUSING = 54f
private const val COS_22_5 = 0.9238795f
/** The stop sign's red field, flat side to flat side, in art units. */
private const val STOP_FIELD = 2 * (STOP_ART / 2f - 4f) * COS_22_5
/** The map's stop sign: a white rim 3 units out at the corners. */
private const val STOP_MAP_RING = 3f * COS_22_5
/** The bubble's rings, as Google's: white 0.09 of the housing or field, the outline 0.03 of the
 *  light's housing and 0.04 of the stop sign's field. */
private const val LIGHT_CARD_RING = 0.09f * LIGHT_HOUSING
private const val LIGHT_CARD_LINE = 0.03f * LIGHT_HOUSING
private const val STOP_CARD_RING = 0.09f * STOP_FIELD
private const val STOP_CARD_LINE = 0.04f * STOP_FIELD
/** The bubble's stop sign outline to outline, art units. */
private const val STOP_OUTLINED = STOP_FIELD + 2 * (STOP_CARD_RING + STOP_CARD_LINE)
