package app.vela.core.hazard

import java.text.Normalizer
import java.util.Locale

/**
 * The popup is always English: a CAP file in another language gets its English headline and severity from the
 * structured fields (MeteoAlarm's awareness_type and awareness_level, else the event words), a short English summary replaces the
 * free text, and the original text rides along on the hazard for the sheet's "Show original (<language>)" expander.
 */
object WorldAlertEnglish {
    /** MeteoAlarm awareness_type ids as the CAP files write them ("2; snow-ice"), the names Google prints. */
    private val AWARENESS = mapOf(
        1 to "Wind", 2 to "Snow and Ice", 3 to "Thunderstorm", 4 to "Fog", 5 to "Heat", 6 to "Cold",
        7 to "Coastal", 8 to "Wildfire", 9 to "Avalanche", 10 to "Rain", 12 to "Flood", 13 to "Rain and Flooding", 14 to "Marine",
    )

    /** Event words (accents removed, lower case; the first match wins, so the specific ones come first). */
    private val WORDS = listOf(
        "ola de calor" to "Heat Wave", "onda de calor" to "Heat Wave", "canicule" to "Heat Wave", "hitzewelle" to "Heat Wave",
        "marea alta" to "High Tide", "mareas altas" to "High Tide", "maximas mareas" to "High Tide",
        "tormenta invernal" to "Winter Storm", "tormenta de nieve" to "Winter Storm", "tormenta tropical" to "Tropical Storm", "huracan" to "Hurricane", "ciclon" to "Tropical Cyclone", "ciclone" to "Cyclone", "tifon" to "Typhoon",
        "tormenta electrica" to "Thunderstorm", "tormentas electricas" to "Thunderstorm", "tempestade" to "Thunderstorm", "tormenta" to "Thunderstorm",
        "tempestad" to "Thunderstorm", "temporal" to "Storm", "temporale" to "Thunderstorm", "orage" to "Thunderstorm", "gewitter" to "Thunderstorm",
        "tornado" to "Tornado", "granizo" to "Hail", "granizada" to "Hail", "grele" to "Hail", "hagel" to "Hail",
        "inundacion" to "Flood", "inundaciones" to "Flood", "inundacao" to "Flood", "alluvione" to "Flood", "inondation" to "Flood",
        "uberschwemmung" to "Flood", "hochwasser" to "Flood", "crecida" to "Flood", "desbordamiento" to "Flood",
        "lluvia" to "Heavy Rain", "lluvias" to "Heavy Rain", "chuva" to "Heavy Rain", "pioggia" to "Heavy Rain", "pluie" to "Heavy Rain",
        "regen" to "Heavy Rain", "precipitacion" to "Heavy Rain", "aguacero" to "Heavy Rain", "chubasco" to "Heavy Rain",
        "oleaje" to "High Waves", "marejada" to "High Waves", "ressaca" to "High Seas", "mareggiata" to "High Seas", "seegang" to "High Seas", "vagues" to "High Waves",
        "empuje frio" to "Cold Front", "frente frio" to "Cold Front", "frente" to "Weather Front", "nortes" to "Strong Northerly Winds",
        "vendaval" to "Strong Wind", "viento" to "Wind", "ventos" to "Wind", "vento" to "Wind", "wind" to "Wind", "rafaga" to "Wind Gusts",
        "nevada" to "Snow", "nieve" to "Snow", "neve" to "Snow", "neige" to "Snow", "schnee" to "Snow",
        "hielo" to "Ice", "verglas" to "Ice", "glatteis" to "Ice", "helada" to "Frost", "geada" to "Frost", "gelo" to "Frost",
        "temperaturas extremas" to "Extreme Temperature", "temperaturas altas" to "High Temperature", "altas temperaturas" to "High Temperature",
        "temperaturas bajas" to "Low Temperature", "bajas temperaturas" to "Low Temperature", "calor" to "Heat", "caldo" to "Heat", "hitze" to "Heat",
        "frio" to "Cold", "freddo" to "Cold", "kalte" to "Cold", "niebla" to "Fog", "neblina" to "Fog", "nevoeiro" to "Fog", "brouillard" to "Fog", "nebbia" to "Fog", "nebel" to "Fog",
        "incendio" to "Wildfire", "incendie" to "Wildfire", "waldbrand" to "Wildfire", "polvo" to "Dust", "calima" to "Dust", "tormenta de arena" to "Dust Storm",
        "sequia" to "Drought", "avalancha" to "Avalanche", "avalanche" to "Avalanche", "tsunami" to "Tsunami", "marea" to "High Tide",
    )

    /** The German Weather Service's published event types (accents removed, lower case; the longer words come first). */
    private val DWD = listOf(
        "orkanboen" to "Hurricane-Force Gusts", "sturmboen" to "Gale Gusts", "windboen" to "Wind Gusts", "orkan" to "Hurricane-Force Wind", "sturm" to "Storm",
        "starkregen" to "Heavy Rain", "dauerregen" to "Persistent Rain", "gewitter" to "Thunderstorm", "regen" to "Rain",
        "schneeverwehung" to "Drifting Snow", "schneefall" to "Snowfall", "schnee" to "Snowfall", "glatteis" to "Black Ice", "glatte" to "Black Ice",
        "frost" to "Frost", "tauwetter" to "Thaw", "nebel" to "Fog", "hitze" to "Heat", "hohe temperatur" to "Heat", "hagel" to "Hail",
    )

    /** English event name for a DWD event type ("STARKREGEN" gives "Heavy Rain"); "Weather" when no word matches, never the German text. */
    fun dwdEventName(event: String?): String {
        val s = plain(event.orEmpty())
        DWD.firstOrNull { (w, _) -> s.contains(w) }?.let { return it.second }
        return eventName(null, event)
    }

    internal fun plain(s: String): String =
        Normalizer.normalize(s.lowercase(Locale.ROOT), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")

    /** The hazard name for the title: from MeteoAlarm's awareness_type when the file has it, else from the event words, else "Weather". */
    fun eventName(awarenessType: String?, vararg text: String?): String {
        awarenessType?.substringBefore(';')?.trim()?.toIntOrNull()?.let { id -> AWARENESS[id]?.let { return it } }
        val s = plain(text.filterNotNull().joinToString(" "))
        return WORDS.firstOrNull { (w, _) -> Regex("\\b" + Regex.escape(w)).containsMatchIn(s) }?.second ?: "Weather"
    }

    /** CAP severity (or MeteoAlarm awareness_level "3; yellow; Moderate") as the level word the titles use. */
    fun levelWord(severity: String?, awarenessLevel: String?): String {
        awarenessLevel?.substringAfterLast(';')?.trim()?.lowercase(Locale.ROOT)?.let { w ->
            mapOf("minor" to "Minor", "moderate" to "Moderate", "severe" to "Severe", "extreme" to "Extreme")[w]?.let { return it }
        }
        return when (severity?.trim()?.lowercase(Locale.ROOT)) {
            "extreme" -> "Extreme"
            "severe" -> "Severe"
            "moderate" -> "Moderate"
            "minor" -> "Minor"
            else -> "Weather"
        }
    }

    fun title(level: String, event: String): String {
        if (level == "Weather") return "Weather Warning"
        val first = event.trim().split(Regex("\\s+")).firstOrNull()?.lowercase(Locale.ROOT)
        if (first == "extreme" || first == "severe" || first == "minor" || first == "moderate") return "$event Warning"
        return "$level $event Warning"
    }

    /** The one English sentence that stands in for the free text. */
    fun summary(title: String, area: String?): String = title + (area?.takeIf { it.isNotBlank() }?.let { " for $it." } ?: ".")

    /** English name of a language code ("es-MX" gives "Spanish"), or "original language". */
    fun languageName(code: String?): String {
        val name = code?.takeIf { it.isNotBlank() }?.let { Locale.forLanguageTag(it.replace('_', '-')).getDisplayLanguage(Locale.ENGLISH) }
        return name?.takeIf { it.isNotBlank() } ?: "original language"
    }
}
