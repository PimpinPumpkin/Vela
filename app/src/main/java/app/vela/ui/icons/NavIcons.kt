package app.vela.ui.icons

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** Icons drawn by hand, beside the generated [Sym]. They share its 960 box with y up from the bottom. */
object NavIcons {
    /** The drive's power saving button: a battery with a plus in it. */
    val BatteryPlus: ImageVector by lazy {
        ImageVector.Builder(name = "NavIcons.BatteryPlus", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 960f, viewportHeight = 960f)
            .addGroup(translationY = 960f)
            .addPath(
                // The outline with its terminal, the hollow (wound the other way), the plus.
                pathData = addPathNodes(
                    "M305-820H380V-880H580V-820H655q80 0 80 80V-160q0 80 -80 80H305q-80 0 -80 -80V-740q0 -80 80 -80Z" +
                        "M335-740q-30 0 -30 30V-190q0 30 30 30H625q30 0 30 -30V-710q0 -30 -30 -30Z" +
                        "M440-580H520V-490H610V-410H520V-320H440V-410H350V-490H440Z",
                ),
                fill = SolidColor(Color.Black),
            )
            .clearGroup()
            .build()
    }
}
