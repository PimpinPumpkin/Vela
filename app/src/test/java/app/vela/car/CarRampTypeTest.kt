package app.vela.car

import androidx.car.app.navigation.model.Maneuver as CarManeuver
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import org.junit.Assert.assertEquals
import org.junit.Test

class CarRampTypeTest {
    private fun nativeType(type: ManeuverType, offRamp: Boolean, text: String): Int {
        val step = Maneuver(type, text, LatLng(38.54, -121.74), 250.0, 15.0, offRamp = offRamp)
        return ManeuverMapper.carManeuver(step).type
    }

    @Test fun `a directional exit uses the native off ramp type even without an exit number`() {
        assertEquals(CarManeuver.TYPE_OFF_RAMP_NORMAL_LEFT, nativeType(ManeuverType.RAMP_LEFT, true, "Take the exit"))
        assertEquals(CarManeuver.TYPE_OFF_RAMP_NORMAL_RIGHT, nativeType(ManeuverType.RAMP_RIGHT, true, "Take exit 9"))
    }

    @Test fun `entrances forks and a ramp without a side keep their native types`() {
        assertEquals(CarManeuver.TYPE_ON_RAMP_NORMAL_LEFT, nativeType(ManeuverType.RAMP_LEFT, false, "Take the ramp"))
        assertEquals(CarManeuver.TYPE_ON_RAMP_NORMAL_RIGHT, nativeType(ManeuverType.RAMP_RIGHT, false, "Take exit 9"))
        assertEquals(CarManeuver.TYPE_FORK_LEFT, nativeType(ManeuverType.FORK_LEFT, false, "Keep left past exit 9"))
        assertEquals(CarManeuver.TYPE_MERGE_SIDE_UNSPECIFIED, nativeType(ManeuverType.MERGE, true, "Take the exit"))
    }
}
