package app.vela.core.area

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

/** The current weather of an area's page, from Open-Meteo's forecast. */
object AreaNowParser {
    /** Where [place]'s weather is read and the name of that spot: a city's or a region's own point, a country's capital,
     *  nothing for a continent or a neighborhood. */
    fun pointOf(place: Place): Pair<LatLng, String?>? = when (AreaClassifier.classify(place)) {
        AreaKind.CITY, AreaKind.REGION -> place.location to null
        AreaKind.COUNTRY -> VelaCountries.capitalOf(place)
        else -> null
    }

    fun url(at: LatLng): String = "https://api.open-meteo.com/v1/forecast?latitude=${String.format(Locale.US, "%.2f", at.lat)}" +
        "&longitude=${String.format(Locale.US, "%.2f", at.lng)}&current=temperature_2m,weather_code,cloud_cover,is_day"

    fun parse(body: String, placeName: String?): AreaNow? {
        val c = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull()?.get("current") as? JsonObject ?: return null
        fun p(k: String) = c[k] as? JsonPrimitive
        return AreaNow(
            tempC = p("temperature_2m")?.doubleOrNull ?: return null,
            code = p("weather_code")?.intOrNull ?: return null,
            cloudCover = p("cloud_cover")?.doubleOrNull?.toInt(),
            isDay = p("is_day")?.intOrNull != 0,
            placeName = placeName,
        )
    }
}
