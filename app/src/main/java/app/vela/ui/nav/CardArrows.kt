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
 * The step list, the notification and the car keep [maneuverIcon]; which maneuver gets which picture is the same table
 * ([maneuverGlyph]). A roundabout stays the drawing made from its own geometry.
 */
internal object CardArrows {
    private class Shape(val w: Float, val h: Float, val stroked: List<Pair<String, Float>>, val filled: List<String>)

    /** 72 dp at 1.75 px to a dp. */
    private const val BOX = 126f

    /** A left turn: 74 x 66 px. */
    private val TURN = Shape(
        74f, 66f,
        stroked = listOf(
            "M6.5,22.5L52.9,22.5C62,22.5 69.4,29.9 69.4,39L69.4,66" to 9.2f,
        ),
        filled = listOf(
            "M1.76,24.27Q-0.01,22.50 1.76,20.73L20.73,1.77Q22.50,-0.00 24.27,1.77L27.23,4.73Q29.00,6.50 27.23,8.27L13.01,22.50L27.23,36.73Q29.00,38.50 27.23,40.27L24.27,43.23Q22.50,45.00 20.73,43.23Z",
        ),
    )
    /** Slightly left, and a ramp, fork or keep to the left: 48 x 67 px. */
    private val SLIGHT = Shape(
        48f, 67f,
        stroked = listOf(
            "M4.6,4.6L36.4,36.4Q43.4,43.4 43.4,53.4L43.4,67" to 9.2f,
        ),
        filled = listOf(
            "M0.00,2.50Q0.00,0.00 2.50,0.00L30.50,0.00Q33.00,0.00 33.00,2.50L33.00,6.70Q33.00,9.20 30.50,9.20L9.20,9.20L9.20,30.50Q9.20,33.00 6.70,33.00L2.50,33.00Q0.00,33.00 0.00,30.50Z",
        ),
    )
    /** Sharp left: the turn's stroke and head on a bend of 135 degrees. */
    private val SHARP = Shape(
        66.2f, 66f,
        stroked = listOf(
            "M61.6,66L61.6,15.6A11,11 0 0 0 42.8,7.8L4.6,46" to 9.2f,
        ),
        filled = listOf(
            "M0.00,48.10Q0.00,50.60 2.50,50.60L29.50,50.60Q32.00,50.60 32.00,48.10L32.00,43.90Q32.00,41.40 29.50,41.40L9.20,41.40L9.20,21.10Q9.20,18.60 6.70,18.60L2.50,18.60Q0.00,18.60 0.00,21.10Z",
        ),
    )
    /** A U-turn: the same stroke and head. */
    private val UTURN = Shape(
        60.1f, 66f,
        stroked = listOf(
            "M55.5,66L55.5,21.1A16.5,16.5 0 0 0 22.5,21.1L22.5,50" to 9.2f,
        ),
        filled = listOf(
            "M24.27,54.74Q22.50,56.51 20.73,54.74L1.77,35.77Q-0.00,34.00 1.77,32.23L4.73,29.27Q6.50,27.50 8.27,29.27L22.50,43.49L36.73,29.27Q38.50,27.50 40.27,29.27L43.23,32.23Q45.00,34.00 43.23,35.77Z",
        ),
    )
    /** Straight on: the turn's head over one stem. */
    private val STRAIGHT = Shape(
        45f, 66f,
        stroked = listOf(
            "M22.5,6.5L22.5,66" to 9.2f,
        ),
        filled = listOf(
            "M24.27,1.76Q22.50,-0.01 20.73,1.76L1.77,20.73Q-0.00,22.50 1.77,24.27L4.73,27.23Q6.50,29.00 8.27,27.23L22.50,13.01L36.73,27.23Q38.50,29.00 40.27,27.23L43.23,24.27Q45.00,22.50 43.23,20.73Z",
        ),
    )
    /** The first step: straight on with a dashed tail, 46 x 67 px. */
    private val DEPART = Shape(
        45f, 67f,
        stroked = listOf(
            "M22.5,6.5L22.5,43.5" to 9.2f,
        ),
        filled = listOf(
            "M24.27,1.76Q22.50,-0.01 20.73,1.76L1.77,20.73Q-0.00,22.50 1.77,24.27L4.73,27.23Q6.50,29.00 8.27,27.23L22.50,13.01L36.73,27.23Q38.50,29.00 40.27,27.23L43.23,24.27Q45.00,22.50 43.23,20.73Z",
            "M17.9,48h9.2V55h-9.2Z",
            "M17.9,60h9.2V67h-9.2Z",
        ),
    )
    /** A merge: two legs into one stem, 46 x 66 px, a 10 px stroke. */
    private val MERGE = Shape(
        46f, 66f,
        stroked = listOf(
            "M23,7.1L23,33" to 10f,
            "M23,30C23,43 5,43 5,57L5,66" to 10f,
            "M23,30C23,43 41,43 41,57L41,66" to 10f,
        ),
        filled = listOf(
            "M24.77,1.80Q23.00,0.03 21.23,1.80L5.23,17.80Q3.46,19.56 5.23,21.33L8.77,24.87Q10.54,26.64 12.30,24.87L23.00,14.17L33.70,24.87Q35.46,26.64 37.23,24.87L40.77,21.33Q42.54,19.56 40.77,17.80Z",
        ),
    )
    /** The arrival, destination on the right: a road with the pin beside it, 82 x 75 px. */
    private val DEST = Shape(
        82f, 75f,
        stroked = listOf(
            "M63,52C56,42 49,32 49,21A14,14 0 0 1 77,21C77,32 70,42 63,52Z" to 7.7f,
        ),
        filled = listOf(
            "M57.5,21a5.5,5.5 0 1,0 11,0a5.5,5.5 0 1,0 -11,0Z",
            "M10,37H23L22,75H0Z",
            "M29,37H42L52,75H30Z",
            "M23.6,45h4.8v7h-4.8Z",
            "M23.4,61h5.3v8h-5.3Z",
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
    val DestinationRight: ImageVector by lazy { DEST.vector("DestinationRight") }
    val DestinationLeft: ImageVector by lazy { DEST.vector("DestinationLeft", mirror = true) }

    private fun Shape.vector(name: String, mirror: Boolean = false): ImageVector {
        val ink = SolidColor(Color.Black) // Icon()'s tint colors the whole vector
        val b = ImageVector.Builder("CardArrows.$name", 72.dp, 72.dp, BOX, BOX)
            .addGroup(scaleX = if (mirror) -1f else 1f, pivotX = w / 2f, translationX = (BOX - w) / 2f, translationY = (BOX - h) / 2f)
        for ((d, width) in stroked) {
            b.addPath(addPathNodes(d), stroke = ink, strokeLineWidth = width, strokeLineCap = StrokeCap.Butt, strokeLineJoin = StrokeJoin.Miter)
        }
        for (d in filled) b.addPath(addPathNodes(d), fill = ink)
        return b.clearGroup().build()
    }
}

/** The card's arrow for [type]. [arriveSide] is [app.vela.core.model.Maneuver.side]: the side the destination is on at an
 *  arrival, the right one when it is not known. */
internal fun cardArrow(type: ManeuverType, arriveSide: String? = null): ImageVector = when (maneuverGlyph(type)) {
    ManeuverGlyph.ORIGIN -> CardArrows.Depart
    ManeuverGlyph.FLAG -> if (arriveSide == "left") CardArrows.DestinationLeft else CardArrows.DestinationRight
    ManeuverGlyph.LEFT -> CardArrows.TurnLeft
    ManeuverGlyph.RIGHT -> CardArrows.TurnRight
    ManeuverGlyph.SLIGHT_LEFT -> CardArrows.SlightLeft
    ManeuverGlyph.SLIGHT_RIGHT -> CardArrows.SlightRight
    ManeuverGlyph.SHARP_LEFT -> CardArrows.SharpLeft
    ManeuverGlyph.SHARP_RIGHT -> CardArrows.SharpRight
    ManeuverGlyph.UTURN -> CardArrows.UTurn
    ManeuverGlyph.MERGE -> CardArrows.Merge
    ManeuverGlyph.STRAIGHT -> CardArrows.Straight
    ManeuverGlyph.ROUNDABOUT, ManeuverGlyph.UNKNOWN -> maneuverIcon(type)
}
