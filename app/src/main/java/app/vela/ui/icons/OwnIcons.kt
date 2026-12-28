package app.vela.ui.icons

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** The few icons that are not in the generated [Sym]. */
object OwnIcons {
    /** The star of every rating line: five points with short cuts at the tips. Drawn for Vela on a 40 unit grid. */
    val RatingStar: ImageVector by lazy {
        icon(
            "RatingStar", 40f,
            "M19.61,4.39Q20.04,3.2 20.47,4.39L23.92,13.89Q24.38,15.14 25.71,15.19L35.8,15.53Q37.07,15.58 36.07,16.36L28.11,22.57Q27.06,23.39 27.43,24.67" +
            "L30.22,34.38Q30.57,35.6 29.51,34.89L21.14,29.23Q20.04,28.49 18.94,29.23L10.57,34.89Q9.51,35.6 9.86,34.38L12.65,24.67Q13.02,23.39 11.97,22.57" +
            "L4.01,16.36Q3.01,15.58 4.28,15.53L14.37,15.19Q15.7,15.14 16.16,13.89Z",
        )
    }

    /** The Directions pill's sign, a little larger in its box than Material Symbols': "directions" of Material Icons (Apache License 2.0). */
    val DirectionsPill: ImageVector by lazy {
        icon(
            "DirectionsPill", 24f,
            "M21.71 11.29l-9-9c-.39-.39-1.02-.39-1.41 0l-9 9c-.39.39-.39 1.02 0 1.41l9 9c.39.39 1.02.39 1.41 0l9-9c.39-.38.39-1.01 0-1.41zM14 14.5V12h-4v3H8v-4" +
            "c0-.55.45-1 1-1h5V7.5l3.5 3.5-3.5 3.5z",
        )
    }

    private fun icon(name: String, grid: Float, path: String): ImageVector =
        ImageVector.Builder(name = "OwnIcons.$name", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = grid, viewportHeight = grid)
            .addPath(pathData = addPathNodes(path), fill = SolidColor(Color.Black))
            .build()
}
