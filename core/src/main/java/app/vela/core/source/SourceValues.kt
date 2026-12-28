package app.vela.core.source

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

internal fun JsonElement?.obj(): JsonObject? = this as? JsonObject
internal fun JsonElement?.str(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
internal fun JsonElement?.num(): Double? = (this as? JsonPrimitive)?.doubleOrNull
internal fun JsonElement?.bool(): Boolean = (this as? JsonPrimitive)?.content == "true"

/** Opening hours in the form of `Place.hours`. */
internal object HoursText {
    val DAYS = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")
    const val ALL_DAY = "Open 24 hours"

    fun clock(sec: Int): String {
        val m = (sec / 60) % 1440
        val h = m / 60
        val h12 = if (h % 12 == 0) 12 else h % 12
        val mm = m % 60
        return (if (mm == 0) "$h12" else "$h12:${mm.toString().padStart(2, '0')}") + (if (h < 12) " AM" else " PM")
    }

    fun range(fromSec: Int, toSec: Int): String =
        if (fromSec == 0 && toSec >= 86_400) ALL_DAY else "${clock(fromSec)}–${clock(toSec)}"

    /** [perDay] holds the ranges of Monday..Sunday; a day with none reads "Closed". */
    fun lines(perDay: List<List<String>>): List<String> =
        DAYS.mapIndexed { i, d -> "$d: " + perDay[i].joinToString(", ").ifEmpty { "Closed" } }
}
