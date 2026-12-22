package app.vela.core.weather

/** What the sky looks like, as one of eight pictures. */
enum class Sky { CLEAR, PARTLY, CLOUDY, FOG, DRIZZLE, RAIN, SNOW, THUNDER }

object SkyPolicy {
    /**
     * The picture for a WMO weather [code] and the [cloudCover] in percent. Without rain or snow (codes 0 to 3) a
     * known cloud cover decides: under 30 is clear, under 55 partly cloudy, the rest cloudy. Any other code decides itself.
     */
    fun skyFor(code: Int, cloudCover: Int?): Sky {
        if (cloudCover != null && code in 0..3) return when {
            cloudCover < 30 -> Sky.CLEAR
            cloudCover < 55 -> Sky.PARTLY
            else -> Sky.CLOUDY
        }
        return when (code) {
            0, 1 -> Sky.CLEAR
            2 -> Sky.PARTLY
            45, 48 -> Sky.FOG
            in 51..57 -> Sky.DRIZZLE
            in 61..67, in 80..82 -> Sky.RAIN
            in 71..77, 85, 86 -> Sky.SNOW
            in 95..99 -> Sky.THUNDER
            else -> Sky.CLOUDY
        }
    }
}
