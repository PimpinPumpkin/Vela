package app.vela.data

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** "Weather on the map" switched off and on again, with the map left where it is (Davis). */
class MapWeatherSwitchTest {
    @Test fun switchedBackOnItAsksForThePlaceOnScreen() = runBlocking {
        val davis = LatLng(38.54, -121.74)
        val before = MapWeather.on.value
        try {
            MapWeather.switched(false)
            MapWeather.refresh(davis) // the map settled while off: remembered, nothing sent
            assertEquals(davis, MapWeather.switched(true))
            assertNull(MapWeather.switched(false))
        } finally {
            MapWeather.on.value = before
        }
    }
}
