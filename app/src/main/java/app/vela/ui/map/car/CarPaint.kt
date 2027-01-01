package app.vela.ui.map.car

/**
 * A car's body paint: the base color (sRGB), the clearcoat (specular strength, shininess, sky reflection) and a metallic flake color with
 * its amount. The flake is a broad highlight in its color and a shift toward it at grazing angles: single sparkles would be far under a
 * pixel on a car this small, and would shimmer as it moves.
 */
class CarPaint(base: Int, flake: Int, val flakeAmount: Float) {
    val base = rgb(base)
    val flake = rgb(flake)
    val spec = floatArrayOf(0.5f, 120f, 0.13f)

    companion object {
        private fun rgb(hex: Int) = floatArrayOf(((hex shr 16) and 255) / 255f, ((hex shr 8) and 255) / 255f, (hex and 255) / 255f)

        private val PAINTS = mapOf(
            "pearl" to CarPaint(0x123A7A, 0x4C8DFF, 0.6f), "brightpearl" to CarPaint(0x1B5299, 0x5A9BFF, 0.55f), "gunmetal" to CarPaint(0x4A525D, 0x7FA6E0, 0.4f),
            "red" to CarPaint(0xB01E1E, 0xFF6A5A, 0.45f), "blue" to CarPaint(0x1B4C9C, 0x5A9BFF, 0.55f), "white" to CarPaint(0xEDF0F2, 0xFFFFFF, 0f),
            "green" to CarPaint(0x1F6B3C, 0x66C58A, 0.45f), "yellow" to CarPaint(0xE3A912, 0xFFE08A, 0.35f),
        )

        /** The paint for one of `PuckStyle.CAR_COLORS`. */
        fun of(color: String): CarPaint = PAINTS[color] ?: PAINTS.getValue("red")
    }
}
