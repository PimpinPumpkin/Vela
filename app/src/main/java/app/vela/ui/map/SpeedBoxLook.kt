package app.vela.ui.map

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

/** Colors, thresholds and faces of the speed box (`SpeedWidget`), and the limit signs in it. */
internal object SpeedBoxLook {
    val OVER = Color(0xFFD93025)
    val WARN_DARK = Color(0xFFF89D00)
    val WARN_LIGHT = Color(0xFFE37400)
    /** The signs' white at night: a pure white plate glares beside a black box. */
    val PLATE_DARK = Color(0xFFE8EAED)
    val RING = Color(0xFFD93025)

    enum class State { UNDER, AT_LIMIT, OVER }

    /** The speed's color from the numbers on screen: orange from the limit up, red from 5 mph or 10 km/h above it, about
     *  where a camera or an officer would act. */
    fun state(speed: Int, limit: Int?, imperial: Boolean): State = when {
        limit == null || speed < limit -> State.UNDER
        speed >= limit + (if (imperial) 5 else 10) -> State.OVER
        else -> State.AT_LIMIT
    }

    /** Where a limit's digits stand in the 51 dp plate: their middle on the plate's (capitals are 0.714 of the size). */
    fun baselineDp(sp: Float): Float = 25.7f + 0.357f * sp

    /** The ring sign's digits: 24 sp in a 46 dp sign, 18 for three. */
    fun ringSp(digits: Int, diameterDp: Float): Float = (if (digits >= 3) 18f else 24f) * diameterDp / 46f

    val UNIT_WEIGHT = FontWeight(620)

    /** The bundled variable font at the weights the box uses; the app's own family pins only 400 to 700 in steps of 100. */
    @OptIn(ExperimentalTextApi::class)
    val FLEX: FontFamily = FontFamily(
        Font(app.vela.R.font.google_sans_flex, weight = FontWeight.Medium, variationSettings = FontVariation.Settings(FontVariation.weight(500))),
        Font(
            app.vela.R.font.google_sans_flex, weight = UNIT_WEIGHT,
            variationSettings = FontVariation.Settings(FontVariation.weight(620), FontVariation.width(90f)),
        ),
    )
}

/** The American limit sign: a white plate with a black line round it, and by night a light rim outside the line that sets it off
 *  the black box. [k] scales it for the coming limit beside it. */
@Composable
internal fun LimitPlate(limit: Int, dark: Boolean, k: Float = 1f) {
    val digits = "$limit"
    val sp = if (digits.length > 2) 18f else 26f
    val flex = app.vela.ui.AppFont.builtin.value
    Box(
        Modifier.size((45.9f * k).dp, (51f * k).dp).drawBehind {
            fun plate(inset: Float, r: Float, color: Color) = (inset * k * density).let { i ->
                drawRoundRect(color, Offset(i, i), Size(size.width - 2 * i, size.height - 2 * i), CornerRadius(r * k * density))
            }
            if (dark) plate(0f, 8f, SpeedBoxLook.PLATE_DARK)
            plate(1.55f, 7f, Color.Black)
            plate(4.1f, 4.6f, if (dark) SpeedBoxLook.PLATE_DARK else Color.White)
        },
        contentAlignment = Alignment.TopCenter,
    ) {
        Text(
            digits, fontSize = (sp * k).sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.5f * k).sp, color = Color.Black, maxLines = 1, softWrap = false,
            fontFamily = if (flex) SpeedBoxLook.FLEX else null, modifier = Modifier.baselineAt((SpeedBoxLook.baselineDp(sp) * k).dp),
        )
    }
}

/** The round sign with the red ring, everywhere but the US. */
@Composable
internal fun LimitRing(limit: Int, diameter: Dp, dark: Boolean) {
    Surface(
        shape = CircleShape,
        color = if (dark) SpeedBoxLook.PLATE_DARK else Color.White,
        border = BorderStroke(diameter * 0.115f, SpeedBoxLook.RING),
        modifier = Modifier.size(diameter),
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
            Text(
                "$limit", color = Color.Black, fontSize = SpeedBoxLook.ringSp("$limit".length, diameter.value).sp,
                letterSpacing = (-diameter.value / 46f).sp, fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false,
            )
        }
    }
}

/** Puts a one-line text's baseline [y] below the top of its box. */
internal fun Modifier.baselineAt(y: Dp): Modifier = layout { m, c ->
    val p = m.measure(c.copy(minWidth = 0, minHeight = 0))
    layout(p.width, p.height) { p.place(0, (y.toPx() - p[FirstBaseline]).roundToInt()) }
}
