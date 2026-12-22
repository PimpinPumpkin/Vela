package app.vela.core.weather

import kotlin.math.exp
import kotlin.math.roundToInt

/** Local air-quality reading for the chip. [value] null hides the number (category only);
 *  null [Aq] hides the whole row (New Zealand and Hong Kong). Colors are ARGB. */
data class Aq(val value: Int?, val label: String, val category: String, val color: Long)

enum class AqKind { US, AQHI, EAQI, ATMO, LQI, ICA, LKI, AQC, HIDE, JP, CAI, TW, PSI }

object AirQuality {
    fun kindFor(lat: Double, lng: Double): AqKind = when {
        lat in 22.0..22.6 && lng in 113.8..114.5 -> AqKind.HIDE
        lat in 1.0..1.7 && lng in 103.5..104.2 -> AqKind.PSI
        lat in 21.5..25.5 && lng in 118.0..122.5 -> AqKind.TW
        lat in 33.0..39.5 && lng in 124.0..132.0 -> AqKind.CAI
        lat in 30.0..46.0 && lng in 128.0..146.0 -> AqKind.JP
        lat in -48.0..-34.0 && lng in 166.0..180.0 -> AqKind.HIDE
        lat in -45.0..-10.0 && lng in 110.0..155.0 -> AqKind.AQC
        lat in 50.5..53.7 && lng in 3.0..7.5 -> AqKind.LKI
        lat in 45.5..47.8 && lng in 5.5..10.5 -> AqKind.EAQI
        lat in 36.0..47.5 && lng in 6.0..19.0 -> AqKind.EAQI
        lat in 35.0..44.0 && lng in -10.0..4.5 -> AqKind.ICA
        lat in 41.0..51.2 && lng in -5.0..9.5 -> AqKind.ATMO
        lat in 47.0..55.5 && lng in 5.0..15.5 -> AqKind.LQI
        lat in 49.0..61.0 && lng in -6.0..2.5 -> AqKind.US
        lat in 51.0..55.5 && lng in -10.5..-5.5 -> AqKind.EAQI
        lat in 57.0..72.0 && lng in 4.0..32.0 -> AqKind.EAQI
        WeatherPolicy.isCanada(lat, lng) -> AqKind.US
        lat in 24.0..72.0 && lng in -180.0..-66.0 -> AqKind.US
        lat in 35.0..72.0 && lng in -25.0..45.0 -> AqKind.EAQI
        lat in -11.0..55.0 && lng in 60.0..150.0 -> AqKind.US
        lat in -50.0..-10.0 && lng in 110.0..180.0 -> AqKind.AQC
        else -> AqKind.US
    }

    fun usBand(aqi: Int): Pair<String, Long> = when {
        aqi <= 50 -> "Good" to 0xFF00E400L
        aqi <= 100 -> "Moderate" to 0xFFFFFF00L
        aqi <= 150 -> "Unhealthy for Sensitive Groups" to 0xFFFF7E00L
        aqi <= 200 -> "Unhealthy" to 0xFFFF0000L
        aqi <= 300 -> "Very Unhealthy" to 0xFF8F3F97L
        else -> "Hazardous" to 0xFF7E0023L
    }

    fun aqhi(o3Ugm: Double, no2Ugm: Double, pm25: Double): Int {
        val o3 = o3Ugm * 0.509; val no2 = no2Ugm * 0.531
        val raw = (1000.0 / 10.4) * (exp(0.000537 * o3) + exp(0.000871 * no2) + exp(0.000487 * pm25) - 3.0)
        return raw.roundToInt().coerceIn(1, 10)
    }

    fun aqhiBand(v: Int): Pair<String, Long> = when {
        v <= 3 -> "Low health risk" to 0xFF00E400L
        v <= 6 -> "Moderate health risk" to 0xFFFFFF00L
        v <= 10 -> "High health risk" to 0xFFFF0000L
        else -> "Very high health risk" to 0xFF7E0023L
    }

    private fun band(v: Double, breaks: DoubleArray): Int {
        for (i in breaks.indices) if (v <= breaks[i]) return i
        return breaks.size
    }

    fun euBand(pm25: Double, pm10: Double, no2: Double, o3: Double): Int {
        val b = maxOf(
            band(pm25, doubleArrayOf(15.0, 30.0, 55.0, 110.0)),
            band(pm10, doubleArrayOf(25.0, 50.0, 90.0, 180.0)),
            band(no2, doubleArrayOf(50.0, 100.0, 200.0, 400.0)),
            band(o3, doubleArrayOf(60.0, 120.0, 180.0, 240.0)),
        )
        return b.coerceIn(0, 4)
    }

    fun lki(pm25: Double, no2: Double, o3: Double): Int {
        val b = maxOf(
            band(pm25, doubleArrayOf(10.0, 15.0, 20.0, 30.0, 40.0, 50.0, 70.0, 90.0, 100.0)),
            band(no2, doubleArrayOf(10.0, 20.0, 30.0, 45.0, 60.0, 75.0, 100.0, 125.0, 150.0)),
            band(o3, doubleArrayOf(15.0, 30.0, 40.0, 60.0, 80.0, 100.0, 140.0, 180.0, 200.0)),
        )
        return (b + 1).coerceIn(1, 10)
    }

    fun lkiBand(v: Int): Pair<String, Long> = when {
        v <= 3 -> "Good" to 0xFF00E400L
        v <= 5 -> "Moderate" to 0xFFFFFF00L
        v <= 7 -> "Inadequate" to 0xFFFF7E00L
        v <= 9 -> "Bad" to 0xFFFF0000L
        else -> "Very bad" to 0xFF8F3F97L
    }

    fun aqc(pm25: Double, pm10: Double): Pair<Int, Pair<String, Long>> {
        val v = maxOf(pm25 / 25.0 * 100.0, pm10 / 50.0 * 100.0).roundToInt()
        val cat = when {
            v <= 33 -> "Very Good" to 0xFF00E400L
            v <= 66 -> "Good" to 0xFF00E400L
            v <= 99 -> "Fair" to 0xFFFFFF00L
            v <= 149 -> "Poor" to 0xFFFF7E00L
            v <= 200 -> "Very Poor" to 0xFFFF0000L
            else -> "Hazardous" to 0xFF7E0023L
        }
        return v to cat
    }

    fun jpLevel(pm25: Double, o3: Double): Int {
        val b = maxOf(
            band(pm25, doubleArrayOf(15.0, 35.0, 55.0, 110.0)),
            band(o3, doubleArrayOf(60.0, 120.0, 180.0, 240.0)),
        )
        return (b + 1).coerceIn(1, 5)
    }

    fun cai(pm25: Double, pm10: Double): Int {
        val b = maxOf(
            band(pm25, doubleArrayOf(15.0, 35.0, 75.0)),
            band(pm10, doubleArrayOf(30.0, 80.0, 150.0)),
        )
        return when (b) {
            0 -> (pm25 / 15.0 * 50.0).roundToInt().coerceIn(0, 50)
            1 -> (51 + (pm25 - 15.0) / 20.0 * 49.0).roundToInt().coerceIn(51, 100)
            2 -> (101 + (pm25 - 35.0) / 40.0 * 149.0).roundToInt().coerceIn(101, 250)
            else -> (251 + (pm25 - 75.0) / 75.0 * 249.0).roundToInt().coerceIn(251, 500)
        }
    }

    fun caiBand(v: Int): Pair<String, Long> = when {
        v <= 50 -> "Good" to 0xFF0000FFL
        v <= 100 -> "Moderate" to 0xFF00E400L
        v <= 250 -> "Unhealthy" to 0xFFFFFF00L
        else -> "Very unhealthy" to 0xFFFF0000L
    }

    /** The US index of a PM2.5 reading. The bands are printed in tenths, so the reading is cut to a tenth first: 9.05 is in the first. */
    fun pm25Aqi(reading: Double): Int {
        val pm25 = kotlin.math.floor(reading * 10 + 1e-6) / 10
        val clo = doubleArrayOf(0.0, 9.1, 35.5, 55.5, 125.5, 225.5)
        val chi = doubleArrayOf(9.0, 35.4, 55.4, 125.4, 225.4, 325.4)
        val lo = intArrayOf(0, 51, 101, 151, 201, 301)
        val hi = intArrayOf(50, 100, 150, 200, 300, 500)
        for (i in clo.indices) {
            if (pm25 >= clo[i] && pm25 <= chi[i]) {
                return ((hi[i] - lo[i]) / (chi[i] - clo[i]) * (pm25 - clo[i]) + lo[i]).roundToInt()
            }
        }
        return 500
    }

    fun compute(kind: AqKind, pm25: Double, pm10: Double, no2: Double, o3: Double, usAqi: Int?): Aq? {
        return when (kind) {
            AqKind.HIDE -> null
            AqKind.US -> {
                val v = usAqi ?: pm25Aqi(pm25); val (c, col) = usBand(v); Aq(v, "AQI", c, col)
            }
            AqKind.AQHI -> {
                val v = aqhi(o3, no2, pm25); val (c, col) = aqhiBand(v); Aq(v, "AQHI", c, col)
            }
            AqKind.EAQI -> {
                val names = arrayOf("Good", "Fair", "Moderate", "Poor", "Very Poor")
                val cols = longArrayOf(0xFF00E400L, 0xFF9ACD32L, 0xFFFFFF00L, 0xFFFF0000L, 0xFF8F3F97L)
                val b = euBand(pm25, pm10, no2, o3); Aq(null, "EAQI", names[b], cols[b])
            }
            AqKind.ATMO -> {
                val names = arrayOf("Good", "Fair", "Medium", "Degraded", "Poor")
                val cols = longArrayOf(0xFF00E400L, 0xFFFFFF00L, 0xFFFF7E00L, 0xFFFF0000L, 0xFF8F3F97L)
                val b = euBand(pm25, pm10, no2, o3); Aq(null, "ATMO", names[b], cols[b])
            }
            AqKind.LQI -> {
                val names = arrayOf("Very Good", "Good", "Moderate", "Poor", "Very Poor")
                val cols = longArrayOf(0xFF00E400L, 0xFF9ACD32L, 0xFFFFFF00L, 0xFFFF0000L, 0xFF8F3F97L)
                val b = euBand(pm25, pm10, no2, o3); Aq(null, "LQI", names[b], cols[b])
            }
            AqKind.ICA -> {
                val names = arrayOf("Good", "Reasonably good", "Regular", "Unhealthy", "Very unhealthy")
                val cols = longArrayOf(0xFF00E400L, 0xFFFFFF00L, 0xFFFF7E00L, 0xFFFF0000L, 0xFF8F3F97L)
                val b = euBand(pm25, pm10, no2, o3); Aq(null, "ICA", names[b], cols[b])
            }
            AqKind.LKI -> {
                val v = lki(pm25, no2, o3); val (c, col) = lkiBand(v); Aq(v, "LKI", c, col)
            }
            AqKind.AQC -> {
                val (_, cc) = aqc(pm25, pm10); Aq(null, "AQC", cc.first, cc.second)
            }
            AqKind.JP -> {
                val v = jpLevel(pm25, o3)
                val cols = longArrayOf(0xFF0000FFL, 0xFF00E400L, 0xFF00E400L, 0xFFFFFF00L, 0xFFFF0000L)
                val names = arrayOf("Blue", "Green", "Green", "Yellow", "Red")
                Aq(v, "AQI", "$v - ${names[v - 1]}", cols[v - 1])
            }
            AqKind.CAI -> {
                val v = cai(pm25, pm10); val (c, col) = caiBand(v); Aq(v, "CAI", c, col)
            }
            AqKind.TW -> {
                val v = pm25Aqi(pm25)
                val (c, col) = usBand(v); Aq(v, "AQI", c, col)
            }
            AqKind.PSI -> {
                val v = pm25Aqi(pm25); val (c, col) = when {
                    v <= 50 -> "Good" to 0xFF00E400L
                    v <= 100 -> "Moderate" to 0xFF0000FFL
                    v <= 200 -> "Unhealthy" to 0xFFFFFF00L
                    v <= 300 -> "Very Unhealthy" to 0xFFFF7E00L
                    else -> "Hazardous" to 0xFFFF0000L
                }; Aq(v, "PSI", c, col)
            }
        }
    }

}
