package app.vela.core.incident

import app.vela.core.model.LatLng
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Belgian Lambert 72 (EPSG:31370) meters to WGS84 degrees: the inverse Lambert conformal conic on the international ellipsoid,
 * then the seven parameter shift to WGS84. The Flemish traffic center writes its DATEX II coordinates this way.
 */
internal object Lambert72 {
    private const val A = 6378388.0
    private const val F = 1 / 297.0
    private val E2 = F * (2 - F)
    private val E = sqrt(E2)
    private val LAT1 = Math.toRadians(51.16666723333333)
    private val LAT2 = Math.toRadians(49.8333339)
    private val LON0 = Math.toRadians(4.367486666666666)
    private const val X0 = 150000.013
    private const val Y0 = 5400088.438

    private fun m(p: Double) = cos(p) / sqrt(1 - E2 * sin(p) * sin(p))
    private fun t(p: Double) = tan(Math.PI / 4 - p / 2) / ((1 - E * sin(p)) / (1 + E * sin(p))).pow(E / 2)
    private val N = (ln(m(LAT1)) - ln(m(LAT2))) / (ln(t(LAT1)) - ln(t(LAT2)))
    private val SCALE = m(LAT1) / (N * t(LAT1).pow(N))

    fun toWgs84(x: Double, y: Double): LatLng {
        val dx = x - X0
        val dy = Y0 - y
        val tt = (hypot(dx, dy) / (A * SCALE)).pow(1 / N)
        val lon = atan2(dx, dy) / N + LON0
        var lat = Math.PI / 2 - 2 * atan(tt)
        repeat(6) { lat = Math.PI / 2 - 2 * atan(tt * ((1 - E * sin(lat)) / (1 + E * sin(lat))).pow(E / 2)) }

        val nu = A / sqrt(1 - E2 * sin(lat) * sin(lat))
        val gx = nu * cos(lat) * cos(lon)
        val gy = nu * cos(lat) * sin(lon)
        val gz = nu * (1 - E2) * sin(lat)
        val sec = Math.toRadians(1.0 / 3600)
        val rx = 0.3366 * sec
        val ry = -0.457 * sec
        val rz = 1.8422 * sec
        val k = 1 - 1.2747e-6
        val wx = -106.869 + k * (gx - rz * gy + ry * gz)
        val wy = 52.2978 + k * (rz * gx + gy - rx * gz)
        val wz = -103.724 + k * (-ry * gx + rx * gy + gz)

        val a2 = 6378137.0
        val f2 = 1 / 298.257223563
        val e22 = f2 * (2 - f2)
        val p = hypot(wx, wy)
        var out = atan2(wz, p * (1 - e22))
        repeat(5) {
            val n2 = a2 / sqrt(1 - e22 * sin(out) * sin(out))
            out = atan2(wz + e22 * n2 * sin(out), p)
        }
        return LatLng(Math.toDegrees(out), Math.toDegrees(atan2(wy, wx)))
    }

    /** [a], [b] as they stand when they are degrees; a projected pair (x, y) converted. */
    fun orDegrees(a: Double, b: Double, x: Double, y: Double): LatLng =
        if (kotlin.math.abs(a) <= 180 && kotlin.math.abs(b) <= 180) LatLng(a, b) else toWgs84(x, y)
}
