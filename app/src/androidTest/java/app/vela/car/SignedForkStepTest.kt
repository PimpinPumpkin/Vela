package app.vela.car

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.vela.core.i18n.NavStringsRegistry
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.replay.TripLog
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SignedForkStepTest {
    @Test fun carCueTracksTheHeadingOnTheCurrentStep() {
        val locale = NavStringsRegistry.current().locale
        try {
            NavStringsRegistry.setLocale(Locale.US)
            for ((type, side) in listOf(ManeuverType.FORK_LEFT to "left", ManeuverType.KEEP_RIGHT to "right")) {
                var step = Maneuver(type, "Take 5", LatLng(38.5449, -121.7405), 200.0, 30.0, road = "5", ref = "I-5")
                for (heading in listOf("N", "N", "S", null)) {
                    step = step.copy(refHeading = heading)
                    val expected = "Keep $side onto I-5" + heading?.let { " $it" }.orEmpty()
                    assertEquals(expected, ManeuverMapper.carStep(step, lanes = false).cue.toString())
                    val route = Route(listOf(step.location, LatLng(38.5449, -121.7382)),
                        listOf(RouteLeg(200.0, 30.0, null, listOf(step))), 200.0, 30.0, null)
                    val saved = TripLog.parse(TripLog.encodeRoute(route)).route!!.maneuvers.single()
                    assertEquals(expected, ManeuverMapper.carStep(saved, lanes = false).cue.toString())
                }
            }
        } finally {
            NavStringsRegistry.setLocale(locale)
        }
    }

    @Test fun carCueNamesTheSelectedForkInsteadOfABareNumber() {
        val locale = NavStringsRegistry.current().locale
        try {
            NavStringsRegistry.setLocale(Locale.US)
            val fork = Maneuver(ManeuverType.FORK_LEFT, "Take 5", LatLng(38.5449, -121.7405),
                200.0, 30.0, road = "5", ref = "I-5 N")
            assertEquals("Keep left onto I-5 N", ManeuverMapper.carStep(fork, lanes = false).cue.toString())
            val keep = fork.copy(type = ManeuverType.KEEP_RIGHT, ref = "I-5 S")
            assertEquals("Keep right onto I-5 S", ManeuverMapper.carStep(keep, lanes = false).cue.toString())
        } finally {
            NavStringsRegistry.setLocale(locale)
        }
    }
}
