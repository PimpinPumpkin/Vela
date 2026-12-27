package app.vela.ui.nav

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp
import app.vela.core.model.ManeuverType

/**
 * The turn card's arrows, drawn for Vela from sizes measured on Google Maps' card (a 720 px wide phone, 1.75 px to a dp):
 * the ink's width and height, a 9.2 px stroke, a head of two arms at 45 degrees with rounded ends. No path or picture of
 * Google's is in them. Coordinates are those pixels from the ink's top left corner; each arrow sits in the middle of a
 * square of 72 dp, the card's arrow size, so there it has the measured size and elsewhere it scales as a whole.
 *
 * The step list, the notification and the car keep [maneuverIcon]. Which maneuver gets which picture starts from the same table
 * ([maneuverGlyph]); only the card parts a ramp, fork or keep from a slight turn ([rampShape]), as Google's card does, with the
 * road not taken at half strength. A roundabout stays the drawing made from its own geometry.
 */
internal object CardArrows {
    private class Shape(
        val w: Float, val h: Float, val stroked: List<Pair<String, Float>>, val filled: List<String>, val round: Boolean = false,
        // Where Google's card puts it off the middle of the box, in the same pixels; [mirrorDx] for the mirrored arrow.
        val dx: Float = 0f, val dy: Float = 0f,
        // The road not taken, at half strength, under the arrow.
        val faintStroked: List<Pair<String, Float>> = emptyList(), val faintFilled: List<String> = emptyList(),
        val mirrorDx: Float = dx,
    )

    /** 72 dp at 1.75 px to a dp. */
    private const val BOX = 126f
    /** The strength of the road not taken. */
    private const val FAINT = 0.5f

    /** A left turn: 74 x 66 px. */
    private val TURN = Shape(
        75f, 66f,
        stroked = listOf(
            "M6.5,22.5L53.9,22.5C63,22.5 70.4,29.9 70.4,39L70.4,66" to 9.2f,
        ),
        filled = listOf(
            "M1.41,23.91Q-0.01,22.50 1.41,21.09L21.79,0.70Q23.20,-0.71 24.62,0.70L28.30,4.38Q29.71,5.80 28.30,7.21L13.01,22.50L28.30,37.79Q29.71,39.20 28.30,40.62L24.62,44.30Q23.20,45.71 21.79,44.30Z",
        ),
    )
    /** Slightly left, and a ramp, fork or keep to the left: 48 x 67 px. */
    private val SLIGHT = Shape(
        49f, 68f,
        stroked = listOf(
            "M4.6,4.6L37.4,37.4Q44.4,44.4 44.4,54.4L44.4,68" to 9.2f,
        ),
        filled = listOf(
            "M0.00,2.00Q0.00,0.00 2.00,0.00L32.00,0.00Q34.00,0.00 34.00,2.00L34.00,7.20Q34.00,9.20 32.00,9.20L9.20,9.20L9.20,32.00Q9.20,34.00 7.20,34.00L2.00,34.00Q0.00,34.00 0.00,32.00Z",
        ),
    )
    /** Sharp left: the turn's stroke and head on a bend of 135 degrees. */
    private val SHARP = Shape(
        66.2f, 66f,
        stroked = listOf(
            "M61.6,66L61.6,15.6A11,11 0 0 0 42.8,7.8L4.6,46" to 9.2f,
        ),
        filled = listOf(
            "M0.00,48.60Q0.00,50.60 2.00,50.60L31.00,50.60Q33.00,50.60 33.00,48.60L33.00,43.40Q33.00,41.40 31.00,41.40L9.20,41.40L9.20,19.60Q9.20,17.60 7.20,17.60L2.00,17.60Q0.00,17.60 0.00,19.60Z",
        ),
    )
    /** A U-turn: 49 x 61 px, a thinner stroke with round ends. */
    private val UTURN = Shape(
        49f, 61f,
        stroked = listOf(
            "M45.65,57.65L45.65,20A16.7,16.7 0 0 0 12.25,20L12.25,40.5" to 6.7f,
            "M3.6,33L12.25,41.65L20.9,33" to 6.7f,
        ),
        filled = emptyList(),
        round = true,
        dx = -6f, dy = 5f,
    )
    /** Straight on: the turn's head over one stem. */
    private val STRAIGHT = Shape(
        46f, 66f,
        stroked = listOf(
            "M23,6.5L23,66" to 9.2f,
        ),
        filled = listOf(
            "M24.41,1.41Q23.00,-0.01 21.59,1.41L0.70,22.29Q-0.71,23.70 0.70,25.12L4.38,28.80Q5.80,30.21 7.21,28.80L23.00,13.01L38.79,28.80Q40.20,30.21 41.62,28.80L45.30,25.12Q46.71,23.70 45.30,22.29Z",
        ),
    )
    /** The first step: straight on with a dashed tail, 46 x 67 px. */
    private val DEPART = Shape(
        46f, 67f,
        stroked = listOf(
            "M23,6.5L23,43.5" to 9.2f,
        ),
        filled = listOf(
            "M24.41,1.41Q23.00,-0.01 21.59,1.41L0.70,22.29Q-0.71,23.70 0.70,25.12L4.38,28.80Q5.80,30.21 7.21,28.80L23.00,13.01L38.79,28.80Q40.20,30.21 41.62,28.80L45.30,25.12Q46.71,23.70 45.30,22.29Z",
            "M18.4,48h9.2V55h-9.2Z",
            "M18.4,60h9.2V67h-9.2Z",
        ),
    )
    /** A merge: two legs into one stem, 47 x 67 px, a 10 px stroke. */
    private val MERGE = Shape(
        47f, 67f,
        stroked = listOf(
            "M23.5,7.1L23.5,30" to 10f,
            "M23.5,28C23.5,42 5.5,47 5.5,62L5.5,67" to 10f,
            "M23.5,28C23.5,42 41.5,47 41.5,62L41.5,67" to 10f,
        ),
        filled = listOf(
            "M24.91,1.44Q23.50,0.03 22.09,1.44L1.37,22.16Q-0.04,23.57 1.37,24.99L5.61,29.23Q7.03,30.64 8.44,29.23L23.50,14.17L38.56,29.23Q39.97,30.64 41.39,29.23L45.63,24.99Q47.04,23.57 45.63,22.16Z",
        ),
    )
    /** A Y fork to the left, the other branch at half strength: a keep, a fork or an exit where the road runs on; 61 x 68 px. */
    private val FORK = Shape(
        61f, 68f,
        stroked = listOf(
            "M4.6,4.6L22.7,22.7Q35.6,35.6 35.6,53.8L35.6,68" to 9.2f,
        ),
        filled = listOf(
            "M0.00,2.00Q0.00,0.00 2.00,0.00L32.00,0.00Q34.00,0.00 34.00,2.00L34.00,7.20Q34.00,9.20 32.00,9.20L9.20,9.20L9.20,32.00Q9.20,34.00 7.20,34.00L2.00,34.00Q0.00,34.00 0.00,32.00Z",
        ),
        faintStroked = listOf(
            "M35.6,53.8Q35.6,35.6 48.5,22.7L57.5,13.7" to 9.2f,
        ),
        faintFilled = emptyList(),
        dx = 0.5f, mirrorDx = -0.5f,
    )
    /** An exit that turns off, to the right: the bent arrow beside the road that goes on, at half strength; 66 x 70 px. */
    private val EXIT = Shape(
        66f, 70f,
        stroked = listOf(
            "M4.6,70L4.6,60C4.6,38 23,27 57.5,16.8" to 9.4f,
        ),
        filled = listOf(
            "M65.66,16.29Q66.61,14.53 64.89,13.50L43.48,0.78Q41.76,-0.24 40.73,1.47L37.95,6.10Q36.92,7.82 38.63,8.85L53.79,18.07L44.51,35.70Q43.58,37.47 45.35,38.41L50.11,40.95Q51.88,41.89 52.82,40.13Z",
        ),
        faintStroked = emptyList(),
        faintFilled = listOf(
            "M0,2H9V70H0Z",
        ),
        dx = 3f, dy = -1f, mirrorDx = -3f,
    )
    /** The arrival, destination on the left: the pin with a road beside it, 82 x 75 px. */
    private val DEST = Shape(
        82f, 75f,
        stroked = listOf(
            "M22.5,57C12,46 3.85,34 3.85,22.5A18.65,18.65 0 0 1 41.15,22.5C41.15,34 33,46 22.5,57Z" to 7.7f,
        ),
        filled = listOf(
            "M17,22.5a5.5,5.5 0 1,0 11,0a5.5,5.5 0 1,0 -11,0Z",
            "M48,37H72L82,75H32L39,56ZM54.4,37V44.6H61.9V37ZM54.4,52.4V60H61.9V52.4ZM54.4,67V75H61.9V67Z",
        ),
        dx = -1f, dy = -4f,
    )
    /** The arrival when the side is not known: the pin alone, 60 x 75 px. */
    private val PIN = Shape(
        60f, 75f,
        stroked = listOf(
            "M30,69.5C18,58.5 4,46 4,30A26,26 0 0 1 56,30C56,46 42,58.5 30,69.5Z" to 8f,
        ),
        filled = listOf(
            "M22.5,30a7.5,7.5 0 1,0 15,0a7.5,7.5 0 1,0 -15,0Z",
        ),
    )

    val TurnLeft: ImageVector by lazy { TURN.vector("TurnLeft") }
    val TurnRight: ImageVector by lazy { TURN.vector("TurnRight", mirror = true) }
    val SlightLeft: ImageVector by lazy { SLIGHT.vector("SlightLeft") }
    val SlightRight: ImageVector by lazy { SLIGHT.vector("SlightRight", mirror = true) }
    val SharpLeft: ImageVector by lazy { SHARP.vector("SharpLeft") }
    val SharpRight: ImageVector by lazy { SHARP.vector("SharpRight", mirror = true) }
    val UTurn: ImageVector by lazy { UTURN.vector("UTurn") }
    val Straight: ImageVector by lazy { STRAIGHT.vector("Straight") }
    val Depart: ImageVector by lazy { DEPART.vector("Depart") }
    val Merge: ImageVector by lazy { MERGE.vector("Merge") }
    val ForkLeft: ImageVector by lazy { FORK.vector("ForkLeft") }
    val ForkRight: ImageVector by lazy { FORK.vector("ForkRight", mirror = true) }
    val ExitRight: ImageVector by lazy { EXIT.vector("ExitRight") }
    val ExitLeft: ImageVector by lazy { EXIT.vector("ExitLeft", mirror = true) }
    val DestinationLeft: ImageVector by lazy { DEST.vector("DestinationLeft") }
    val DestinationRight: ImageVector by lazy { DEST.vector("DestinationRight", mirror = true) }
    val Destination: ImageVector by lazy { PIN.vector("Destination") }

    private fun Shape.vector(name: String, mirror: Boolean = false): ImageVector {
        val ink = SolidColor(Color.Black) // Icon()'s tint colors the whole vector
        val b = ImageVector.Builder("CardArrows.$name", 72.dp, 72.dp, BOX, BOX)
            .addGroup(scaleX = if (mirror) -1f else 1f, pivotX = w / 2f, translationX = (BOX - w) / 2f + (if (mirror) mirrorDx else dx), translationY = (BOX - h) / 2f + dy)
        for ((d, width) in faintStroked) {
            b.addPath(addPathNodes(d), stroke = ink, strokeAlpha = FAINT, strokeLineWidth = width, strokeLineCap = StrokeCap.Butt)
        }
        for (d in faintFilled) b.addPath(addPathNodes(d), fill = ink, fillAlpha = FAINT)
        for ((d, width) in stroked) {
            b.addPath(
                addPathNodes(d), stroke = ink, strokeLineWidth = width,
                strokeLineCap = if (round) StrokeCap.Round else StrokeCap.Butt,
                strokeLineJoin = if (round) StrokeJoin.Round else StrokeJoin.Miter,
            )
        }
        for (d in filled) b.addPath(addPathNodes(d), fill = ink)
        return b.clearGroup().build()
    }
}

/** Which of Google's three arrows a ramp, fork or keep wears on the card: the thin diagonal of an entrance ramp, the bent arrow
 *  beside the road that goes on, or the Y. */
internal enum class RampShape { DIAGONAL, BENT, FORK }

private val FORKS = setOf(ManeuverType.FORK_LEFT, ManeuverType.FORK_RIGHT, ManeuverType.KEEP_LEFT, ManeuverType.KEEP_RIGHT)
private val EXIT_WORD = Regex("""\bexit\b""", RegexOption.IGNORE_CASE)

/** A fork or keep is the Y where the route's line runs on ([app.vela.core.nav.RampBend], [bendDeg]), else the bent arrow. A ramp
 *  that is an exit ([exitSign], or the step says "exit") goes by the same rule, "Take the ramp ..." is the Y, and a ramp onto a
 *  road ("merge onto ...") the diagonal. Every other maneuver, a slight turn among them, has no such choice. */
internal fun rampShape(type: ManeuverType, text: String?, exitSign: Boolean = false, bendDeg: Double? = null): RampShape {
    val runsOn = app.vela.core.nav.RampBend.isFork(bendDeg)
    if (type in FORKS) return if (runsOn) RampShape.FORK else RampShape.BENT
    if (type != ManeuverType.RAMP_LEFT && type != ManeuverType.RAMP_RIGHT) return RampShape.DIAGONAL
    val exit = exitSign || (text != null && EXIT_WORD.containsMatchIn(text))
    val takeRamp = text != null && text.trimStart().startsWith("Take the ramp", ignoreCase = true) && !text.contains("merge onto", ignoreCase = true)
    return when {
        exit -> if (runsOn) RampShape.FORK else RampShape.BENT
        takeRamp -> RampShape.FORK
        else -> RampShape.DIAGONAL
    }
}

/** The card's arrow for [type]. [arriveSide] is [app.vela.core.model.Maneuver.side]: the side the destination is on at an
 *  arrival; when it is not known the pin stands alone. [ramp] is [rampShape] of the step. */
internal fun cardArrow(type: ManeuverType, arriveSide: String? = null, ramp: RampShape = rampShape(type, null)): ImageVector = when (maneuverGlyph(type)) {
    ManeuverGlyph.ORIGIN -> CardArrows.Depart
    ManeuverGlyph.FLAG -> when (arriveSide) {
        "left" -> CardArrows.DestinationLeft
        "right" -> CardArrows.DestinationRight
        else -> CardArrows.Destination
    }
    ManeuverGlyph.LEFT -> CardArrows.TurnLeft
    ManeuverGlyph.RIGHT -> CardArrows.TurnRight
    ManeuverGlyph.SLIGHT_LEFT -> when (ramp) {
        RampShape.DIAGONAL -> CardArrows.SlightLeft
        RampShape.BENT -> CardArrows.ExitLeft
        RampShape.FORK -> CardArrows.ForkLeft
    }
    ManeuverGlyph.SLIGHT_RIGHT -> when (ramp) {
        RampShape.DIAGONAL -> CardArrows.SlightRight
        RampShape.BENT -> CardArrows.ExitRight
        RampShape.FORK -> CardArrows.ForkRight
    }
    ManeuverGlyph.SHARP_LEFT -> CardArrows.SharpLeft
    ManeuverGlyph.SHARP_RIGHT -> CardArrows.SharpRight
    ManeuverGlyph.UTURN -> CardArrows.UTurn
    ManeuverGlyph.MERGE -> CardArrows.Merge
    ManeuverGlyph.STRAIGHT -> CardArrows.Straight
    ManeuverGlyph.ROUNDABOUT, ManeuverGlyph.UNKNOWN -> maneuverIcon(type)
}
