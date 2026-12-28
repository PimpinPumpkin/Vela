package app.vela.ui.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import org.maplibre.android.maps.ImageContent
import org.maplibre.android.maps.ImageStretches
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.PropertyValue

/**
 * The 3D drive view's street labels (SPEC 4.7c): the street the next turn enters and the exit to take stand in larger bubbles, light cyan
 * at night and violet by day, with the name shortened. The other streets' bubbles are left out: at this angle they pile up on the road ahead.
 */
internal object DriveLabels3d {
    /** On a callout's feature: the name shortened ("Oak St"), and the exit with its word ("Exit 14B"). */
    const val SHORT = "short"
    const val EXIT = "exit"

    const val TURN_TEXT_DP = 20f
    private const val EXIT_TEXT_DP = 19f
    /** From the text to the bubble's edge. */
    const val PAD_X_DP = 14f
    private const val PAD_Y_DP = 12f

    private const val W_DP = 52f
    private const val BODY_DP = 36f
    private const val TAIL_DP = 6f
    private const val R_DP = 12f
    private const val EDGE_DP = 1.5f

    fun fill(dark: Boolean) = if (dark) 0xFF70DCFF.toInt() else 0xFF382AF4.toInt()
    fun ink(dark: Boolean) = if (dark) 0xFF003545.toInt() else 0xFFFFFFFF.toInt()
    private fun edge(dark: Boolean) = if (dark) 0xFFE6F8FD.toInt() else 0xFFFFFFFF.toInt()

    private fun img(side: String, dark: Boolean) = "vela-nav-3d-bubble-$side-${if (dark) "d" else "l"}"

    fun images(style: Style, dark: Boolean, d: Float) {
        val near = 17 * d; val r = (R_DP + 1) * d; val w = W_DP * d; val c = w / 2
        for (side in listOf(TurnCallout.RIGHT, TurnCallout.LEFT, TurnCallout.CENTER)) style.addImage(
            img(side, dark), bubble(side, dark, d),
            when (side) {
                TurnCallout.RIGHT -> listOf(ImageStretches(near, w - r))
                TurnCallout.LEFT -> listOf(ImageStretches(r, w - near))
                else -> listOf(ImageStretches(r, c - 7 * d), ImageStretches(c + 7 * d, w - r))
            },
            listOf(ImageStretches(r, (BODY_DP - R_DP - 1) * d)),
            ImageContent(PAD_X_DP * d, PAD_Y_DP * d, w - PAD_X_DP * d, (BODY_DP - PAD_Y_DP) * d),
        )
    }

    /** The bubble reaching to [side] of its tail, whose tip is at the bottom corner on the other end, or in the middle. */
    private fun bubble(side: String, dark: Boolean, d: Float): Bitmap {
        val w = W_DP * d; val body = BODY_DP * d; val h = (BODY_DP + TAIL_DP) * d; val sw = EDGE_DP * d; val inset = sw / 2
        val bmp = Bitmap.createBitmap(w.toInt(), h.toInt(), Bitmap.Config.ARGB_8888)
        val p = Path().apply { addRoundRect(RectF(inset, inset, w - inset, body), R_DP * d, R_DP * d, Path.Direction.CW) }
        val tail = Path().apply {
            val base = body - 2 * d; val tip = h - inset
            when (side) {
                TurnCallout.RIGHT -> { moveTo(inset + 3 * d, base); lineTo(inset + 15 * d, base); lineTo(inset + 0.5f * d, tip) }
                TurnCallout.LEFT -> { moveTo(w - inset - 3 * d, base); lineTo(w - inset - 15 * d, base); lineTo(w - inset - 0.5f * d, tip) }
                else -> { moveTo(w / 2 - 6 * d, base); lineTo(w / 2 + 6 * d, base); lineTo(w / 2, tip) }
            }
            close()
        }
        p.op(tail, Path.Op.UNION)
        val c = Canvas(bmp)
        c.drawPath(p, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fill(dark) })
        c.drawPath(p, Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = sw; strokeJoin = Paint.Join.ROUND; color = edge(dark) })
        return bmp
    }

    /** From the tail's tip to the text, in em of a [textDp] text. */
    private fun up(textDp: Float) = -(PAD_Y_DP + TAIL_DP + 1f) / textDp
    private const val SIDE_EM = (PAD_X_DP - 1f) / TURN_TEXT_DP

    private fun hex(color: Int) = "#%06X".format(java.util.Locale.ROOT, color and 0xFFFFFF)

    /** The turn bubble's look, in place of the drive's own. */
    fun turn(dark: Boolean): Array<PropertyValue<*>> {
        val side = Expression.get("side")
        return arrayOf(
            PropertyFactory.textField(Expression.coalesce(Expression.get(SHORT), Expression.get("name"))),
            PropertyFactory.textFont(arrayOf("Noto Sans Regular")),
            PropertyFactory.textSize(TURN_TEXT_DP),
            PropertyFactory.textColor(hex(ink(dark))),
            PropertyFactory.iconImage(
                Expression.match(
                    side, Expression.literal(img(TurnCallout.CENTER, dark)),
                    Expression.stop(TurnCallout.RIGHT, img(TurnCallout.RIGHT, dark)), Expression.stop(TurnCallout.LEFT, img(TurnCallout.LEFT, dark)),
                ),
            ),
            PropertyFactory.textOffset(
                Expression.match(
                    side, Expression.literal(arrayOf(0f, up(TURN_TEXT_DP))),
                    Expression.stop(TurnCallout.RIGHT, Expression.literal(arrayOf(SIDE_EM, up(TURN_TEXT_DP)))),
                    Expression.stop(TurnCallout.LEFT, Expression.literal(arrayOf(-SIDE_EM, up(TURN_TEXT_DP)))),
                ),
            ),
        )
    }

    fun exit(dark: Boolean): Array<PropertyValue<*>> = arrayOf(
        PropertyFactory.textField(Expression.coalesce(Expression.get(EXIT), Expression.get("name"))),
        PropertyFactory.textSize(EXIT_TEXT_DP),
        PropertyFactory.textColor(hex(ink(dark))),
        PropertyFactory.iconImage(img(TurnCallout.CENTER, dark)),
        PropertyFactory.textOffset(arrayOf(0f, up(EXIT_TEXT_DP))),
    )

    /** What the other streets' bubbles are in this view. */
    fun others(in3d: Boolean): PropertyValue<String> = PropertyFactory.visibility(if (in3d) Property.NONE else Property.VISIBLE)
}
