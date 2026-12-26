package app.vela.ui.map

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * The glyphs of the Browse cameras chips (SPEC 4.9c), the same pictures the map pins of the categories carry: the street camera for
 * Traffic, buildings, a wave, a plane, a train, a lens, and a play mark for Live video. One 24 unit grid and one stroke (2.4 units,
 * about 1.8 dp at the chips' 18 dp) so they weigh the same; drawn in the chip's own text ink by `Icon`.
 */
internal object CameraChipIcons {
    val Street: ImageVector by lazy { chip("Street", "M7.88 4.77 Q8.21 3.51 9.47 3.85 L17.39 5.97 Q18.64 6.31 18.31 7.56 L17.32 11.23 Q16.99 12.49 15.73 12.15 L7.81 10.03 Q6.56 9.69 6.89 8.44 Z M18.36 7.37 L21.45 8.2 L20.36 12.25 L17.27 11.43 Z M8.68 10.56 L3.5 10.56 L3.5 20.5", null) }
    val City: ImageVector by lazy { chip("City", "M4 20V3h7v17Z M11 20V9h9v11Z", "M6.6 7a0.9 0.9 0 1 0 1.8 0a0.9 0.9 0 1 0 -1.8 0Z M6.6 11a0.9 0.9 0 1 0 1.8 0a0.9 0.9 0 1 0 -1.8 0Z M6.6 15a0.9 0.9 0 1 0 1.8 0a0.9 0.9 0 1 0 -1.8 0Z M14.6 13.5a0.9 0.9 0 1 0 1.8 0a0.9 0.9 0 1 0 -1.8 0Z M14.6 17a0.9 0.9 0 1 0 1.8 0a0.9 0.9 0 1 0 -1.8 0Z") }
    val Wave: ImageVector by lazy { chip("Wave", "M3 9q2.25-3.5 4.5 0t4.5 0t4.5 0t4.5 0 M3 16q2.25-3.5 4.5 0t4.5 0t4.5 0t4.5 0", null) }
    val Plane: ImageVector by lazy { chip("Plane", "M12 3l1.4 3v4l7.6 4.5v2l-7.6-2v4l2.1 2v1l-3.5-1l-3.5 1v-1l2.1-2v-4l-7.6 2v-2l7.6-4.5V6Z", null) }
    val Train: ImageVector by lazy { chip("Train", "M7 3h10q2 0 2 2v11q0 2-2 2H7q-2 0-2-2V5q0-2 2-2Z M8 19.5l-1.5 2.5 M16 19.5l1.5 2.5", "M8.2 6.6h7.6v4H8.2Z M7.8 14a1 1 0 1 0 2 0a1 1 0 1 0 -2 0Z M14.2 14a1 1 0 1 0 2 0a1 1 0 1 0 -2 0Z") }
    val Lens: ImageVector by lazy { chip("Lens", "M5 12a7 7 0 1 0 14 0a7 7 0 1 0-14 0Z", "M9.5 12a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0 -5 0Z") }
    val Live: ImageVector by lazy { chip("Live", "M8 5.5l10 6.5l-10 6.5Z", null) }

    private fun chip(name: String, stroke: String, fill: String?): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            addPath(
                pathData = addPathNodes(stroke), stroke = SolidColor(Color.Black), strokeLineWidth = 2.4f,
                strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
            )
            if (fill != null) addPath(pathData = addPathNodes(fill), fill = SolidColor(Color.Black))
        }.build()
}
