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
// Google Maps lays out its own: a rounded box with a slanted tail from its lower corner, the blue street
// panel, and a tile past it that holds the light or stop sign. Google rings both signs in white and outlines the ring: the light's
// 57 px housing has a white ring about 5 px wide (0.09 of it) inside a near-black line about 1.75
// px wide (0.03), and the stop sign's 55 px red field a white ring about 5 px wide (0.09) inside a
// dark red line about 2.5 px wide (0.04). The bubble draws the map's own art with the same rings.

/** The light's dark housing or the stop sign's red field. The white ring and its outline come on top, so the whole sign
 *  is about 20 dp. */
internal const val TURN_CARD_GLYPH_DP = 18f
/** The largest the `turnCardGlyphDp` dial makes it: the outlined stop sign, 1.26 times as tall,
 *  still fits the callout. */
internal const val TURN_CARD_GLYPH_MAX_DP = 18f
/** The size the callout's measures are given at: the sign is drawn this much larger than [TURN_CARD_GLYPH_DP], so its light
 *  housing is about 21 dp, the 57 px of Google's at density 2.625. The `turnCardScale` dial sets another. */
internal const val TURN_CARD_SCALE = 1.3f
internal const val TURN_CARD_SCALE_MIN = 0.8f
internal const val TURN_CARD_SCALE_MAX = 1.8f
// The callout's measures, dp at [TURN_CARD_SCALE], read off Google's drive bubble at a light on a moto g (1.75 px a dp).
/** The box's height for a name on one line, and its corner. */
private const val TURN_CARD_HEIGHT_DP = 37f
private const val TURN_CARD_RADIUS_DP = 15f
/** The frame left round the name's panel. */
private const val TURN_CARD_EDGE_DP = 2f
/** From the box's edge to the name. */
private const val TURN_CARD_SIDE_DP = 11.6f
private const val TURN_CARD_TEXT_DP = 17.3f
/** The sign's tile past the name's panel, and the sign's middle from where the panel ends. */
private const val TURN_CARD_TILE_DP = 36f
private const val TURN_CARD_SIGN_DP = 16f
// The tail grows out of the box's lower corner on the turn's side: it leaves the side this far up, reaches this far out and
// down to its tip, and meets the bottom this far in.
private const val TAIL_SIDE_DP = 8.8f
private const val TAIL_OUT_DP = 5.5f
private const val TAIL_DOWN_DP = 4.9f
private const val TAIL_FOOT_DP = 7.7f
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
internal fun turnBubbleInk(dark: Boolean): Int = (if (dark) 0xFF013747 else 0xFFFFFFFF).toInt()

/** The box of [width] by [height] px with the tail at its lower left, its corners and tail at [k] px a dp. The tail's tip is
 *  [TAIL_OUT_DP] left of the box and [TAIL_DOWN_DP] under it. */
private fun turnCardOutline(width: Float, height: Float, k: Float): Path {
    val r = TURN_CARD_RADIUS_DP * k
    fun corner(cx: Float, cy: Float) = RectF(cx - r, cy - r, cx + r, cy + r)
    return Path().apply {
        moveTo(TAIL_FOOT_DP * k, height)
        arcTo(corner(width - r, height - r), 90f, -90f)
        arcTo(corner(width - r, r), 0f, -90f)
        arcTo(corner(r, r), 270f, -90f)
        lineTo(0f, height - TAIL_SIDE_DP * k)
        lineTo(-TAIL_OUT_DP * k, height + TAIL_DOWN_DP * k)
        close()
    }
}

/**
 * The whole bubble for a turn at [control] ([TurnCallout.LIGHT] or [TurnCallout.STOP]) onto
 * [label], as one image at density [d], laid out as Google Maps' own: a rounded box whose lower corner on the turn's side
 * grows into a slanted tail, the name's panel ([turnBubbleFill], [turnBubbleInk]) and, at the tail's end ([turnTileLeft]),
 * the sign, [glyphDp] dp tall in a tile. The tail is at the lower left, or at the lower right for [TurnCallout.LEFT], and
 * its tip is that corner of the image inside the shadow's room, where the map anchors it. The name is centered, broken into
 * balanced lines past [maxEm] em of [textDp], in the app language's direction ([rtl]). The frame is white on a light map
 * and a pale blue on a dark one ([dark]), with a soft dark shadow around it. The image keeps [TURN_CARD_SHADOW_ROOM_DP] of
 * clear room on every side for the shadow. Every size of the callout itself is multiplied by [scale]; the room is not.
 */
internal fun turnCardBitmap(
    label: String, control: String, side: String, rtl: Boolean, dark: Boolean, d: Float,
    textDp: Float, maxEm: Float, glyphDp: Float = TURN_CARD_GLYPH_DP, scale: Float = 1f,
): Bitmap {
    // The sign at [scale]; the callout's measures are given at [TURN_CARD_SCALE], so they go by the two's ratio.
    val s = d * scale
    val k = s / TURN_CARD_SCALE
    // Linear and subpixel text: the letters' widths are the font's own, not rounded to whole pixels.
    val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.LINEAR_TEXT_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textSize = TURN_CARD_TEXT_DP * k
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
    val glyph = glyphDp * s
    val edge = TURN_CARD_EDGE_DP * k
    val boxH = TURN_CARD_HEIGHT_DP * k + (text.lineCount - 1) * lineH
    val pillW = textW + 2 * (TURN_CARD_SIDE_DP - TURN_CARD_EDGE_DP) * k
    val tileW = TURN_CARD_TILE_DP * k
    val boxW = edge + pillW + tileW
    val room = TURN_CARD_SHADOW_ROOM_DP * d
    val out = TAIL_OUT_DP * k
    val w = ceil(2 * room + out + boxW).toInt()
    val h = ceil(2 * room + boxH + TAIL_DOWN_DP * k).toInt()
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val c = Canvas(bmp)
    val right = side != TurnCallout.LEFT
    val boxX = if (right) room + out else room
    val boxY = h - room - boxH - TAIL_DOWN_DP * k
    val frame = RectF(boxX, boxY, boxX + boxW, boxY + boxH)

    // The box and its tail, one path so the shadow runs around both.
    val outline = turnCardOutline(boxW, boxH, k)
    if (!right) outline.transform(android.graphics.Matrix().apply { setScale(-1f, 1f, boxW / 2, 0f) })
    outline.offset(boxX, boxY)
    c.drawPath(
        outline,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (dark) 0xFFE6F8FD.toInt() else 0xFFFFFFFF.toInt()
            setShadowLayer(TURN_CARD_SHADOW_DP * d, 0f, TURN_CARD_SHADOW_DY_DP * d, TURN_CARD_SHADOW_ALPHA shl 24)
        },
    )

    // The pill and the name, centered in it.
    val tileLeft = turnTileLeft(side, rtl)
    val pillX = if (tileLeft) frame.left + tileW else frame.left + edge
    val pill = RectF(pillX, frame.top + edge, pillX + pillW, frame.bottom - edge)
    // The panel's corners are round but one, the bottom one beside the sign (over the tail), as Google's.
    val r = (TURN_CARD_RADIUS_DP - TURN_CARD_EDGE_DP) * k
    val bl = if (tileLeft) 0f else r
    val br = r - bl
    val panel = Path().apply { addRoundRect(pill, floatArrayOf(r, r, r, r, br, br, bl, bl), Path.Direction.CW) }
    c.drawPath(panel, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = turnBubbleFill(dark) })
    c.save()
    c.translate(pill.centerX() - text.width / 2f, pill.centerY() - text.height / 2f)
    text.draw(c)
    c.restore()

    // The sign, in its tile past the panel's end.
    val cx = if (tileLeft) pill.left - TURN_CARD_SIGN_DP * k else pill.right + TURN_CARD_SIGN_DP * k
    val cy = frame.centerY()
    c.save()
    if (control == TurnCallout.LIGHT) {
        val a = glyph / LIGHT_HOUSING
        c.translate(cx - LIGHT_ART_W * a / 2, cy - LIGHT_ART_H * a / 2)
        c.scale(a, a)
        drawTrafficLight(c, LIGHT_CARD_RING, LIGHT_CARD_LINE)
    } else {
        val a = glyph / STOP_FIELD
        c.translate(cx - STOP_ART * a / 2, cy - STOP_ART * a / 2)
        c.scale(a, a)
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
