package app.vela.core.area

enum class Precip { NONE, RAIN, SNOW }

/** What Google's month icon draws: a sun behind a cloud (either may be absent) over [strength] drops or flakes (0..3). */
data class MonthIconSpec(val sun: Boolean, val cloud: Boolean, val precip: Precip, val strength: Int)

object MonthIcons {
    /** Snow strength cut-offs on the month's rainfall millimeters: a light month shows one flake under a sun, a heavy one a full cloud of flakes. */
    const val SNOW_LIGHT_MM = 50.0
    const val SNOW_HEAVY_MM = 85.0

    /** The reply carries no icon code (the Search widget has none), so the spec comes from the month's condition kind and amounts. */
    fun spec(row: MonthlyClimate): MonthIconSpec = when (row.icon) {
        WeatherIconKind.SUNNY -> MonthIconSpec(sun = true, cloud = false, Precip.NONE, 0)
        WeatherIconKind.PARTLY_CLOUDY -> MonthIconSpec(sun = true, cloud = true, Precip.NONE, 0)
        WeatherIconKind.CLOUDY -> MonthIconSpec(sun = false, cloud = true, Precip.NONE, 0)
        WeatherIconKind.RAIN -> MonthIconSpec(sun = true, cloud = true, Precip.RAIN, 3)
        WeatherIconKind.SNOW -> {
            val mm = row.rainMm ?: 0.0
            val strength = if (mm < SNOW_LIGHT_MM) 1 else if (mm < SNOW_HEAVY_MM) 2 else 3
            MonthIconSpec(sun = strength == 1, cloud = true, Precip.SNOW, strength)
        }
    }
}
