package app.vela.core.weather

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AirQualityTest {
    @Test fun usBands() {
        assertEquals("Good" to 0xFF00E400L, AirQuality.usBand(24))
        assertEquals("Moderate" to 0xFFFFFF00L, AirQuality.usBand(61))
        assertEquals("Good" to 0xFF00E400L, AirQuality.usBand(49))
    }

    @Test fun canadaUsAqi() {
        assertEquals(2, AirQuality.aqhi(75.0, 3.6, 0.7))
        assertEquals("Low health risk" to 0xFF00E400L, AirQuality.aqhiBand(2))
        assertEquals(AqKind.US, AirQuality.kindFor(43.65, -79.38))
    }

    @Test fun europeBands() {
        assertEquals(1, AirQuality.euBand(22.0, 20.0, 40.0, 80.0))
        assertEquals(2, AirQuality.euBand(40.0, 20.0, 40.0, 80.0))
        assertEquals(AqKind.EAQI, AirQuality.kindFor(53.34, -6.25))
        assertEquals(AqKind.ATMO, AirQuality.kindFor(48.86, 2.35))
        assertEquals(AqKind.LQI, AirQuality.kindFor(52.52, 13.4))
        assertEquals(AqKind.ICA, AirQuality.kindFor(40.41, -3.70))
        assertEquals(AqKind.EAQI, AirQuality.kindFor(59.91, 10.75))
    }

    @Test fun dutchLki() {
        assertEquals(4, AirQuality.lki(25.0, 25.0, 35.0))
        assertEquals("Moderate" to 0xFFFFFF00L, AirQuality.lkiBand(4))
        assertEquals(AqKind.LKI, AirQuality.kindFor(52.37, 4.89))
    }

    @Test fun australiaAqc() {
        val (v, cat) = AirQuality.aqc(10.0, 20.0)
        assertEquals(40, v)
        assertEquals("Good", cat.first)
        assertEquals(AqKind.AQC, AirQuality.kindFor(-33.87, 151.21))
    }

    @Test fun hiddenRegions() {
        assertEquals(AqKind.HIDE, AirQuality.kindFor(-36.85, 174.76))
        assertEquals(AqKind.HIDE, AirQuality.kindFor(22.28, 114.15))
        assertNull(AirQuality.compute(AqKind.HIDE, 10.0, 20.0, 30.0, 40.0, 50))
    }

    @Test fun japanLevel() {
        assertEquals(3, AirQuality.jpLevel(40.0, 100.0))
        val aq = AirQuality.compute(AqKind.JP, 40.0, 20.0, 30.0, 100.0, null)!!
        assertEquals(3, aq.value)
        assertEquals("3 - Green", aq.category)
        assertEquals(AqKind.JP, AirQuality.kindFor(35.68, 139.69))
    }

    @Test fun koreaCai() {
        assertEquals(73, AirQuality.cai(24.0, 60.0))
        assertEquals("Moderate" to 0xFF00E400L, AirQuality.caiBand(73))
        assertEquals(AqKind.CAI, AirQuality.kindFor(37.56, 126.97))
    }

    @Test fun taiwanAqi() {
        assertEquals(56, AirQuality.pm25Aqi(12.0))
        assertEquals(50, AirQuality.pm25Aqi(9.05)) // between two printed bands
        assertEquals(500, AirQuality.pm25Aqi(400.0))
        val aq = AirQuality.compute(AqKind.TW, 12.0, 20.0, 30.0, 40.0, null)!!
        assertEquals("Moderate", aq.category)
        assertEquals(AqKind.TW, AirQuality.kindFor(25.03, 121.56))
    }

    @Test fun singaporePsi() {
        assertEquals(175, AirQuality.pm25Aqi(90.0))
        val aq = AirQuality.compute(AqKind.PSI, 90.0, 80.0, 30.0, 40.0, null)!!
        assertEquals("Unhealthy", aq.category)
        assertEquals(AqKind.PSI, AirQuality.kindFor(1.35, 103.82))
    }

    @Test fun ukShowsUsAqi() {
        assertEquals(AqKind.US, AirQuality.kindFor(51.5, -0.12))
        val aq = AirQuality.compute(AqKind.US, 10.0, 20.0, 30.0, 40.0, 49)!!
        assertEquals(49, aq.value)
        assertEquals("Good", aq.category)
    }

    @Test fun usKind() {
        assertEquals(AqKind.US, AirQuality.kindFor(41.88, -87.63))
    }
}
