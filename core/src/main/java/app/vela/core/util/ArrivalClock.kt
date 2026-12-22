package app.vela.core.util

import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/** The platform's short zone name (ICU "z": PST, EDT, ...) for [id] at [epochMs] in [locale], or null when it has none. */
typealias ShortName = (id: String, epochMs: Long, locale: Locale) -> String?

/**
 * The arrival clock of a navigation surface, the way Google Maps prints it: the time in the DESTINATION's
 * zone, with a zone suffix when that zone's offset at the arrival instant differs from the phone's offset now.
 *
 * Suffix form ("PST", "EST", "GMT+9", "GMT+1", "GMT+11"): the platform's localized short zone name (ICU "z")
 * where the locale has one, else "GMT+h[:mm]" / "GMT-h[:mm]". No suffix when the offsets match (a UTC phone,
 * London in winter).
 */
object ArrivalClock {
    /** Within this distance of the route's end the selected place IS the destination (its own zone applies). */
    const val SELECTED_IS_DESTINATION_M = 1_000.0

    /**
     * The zone a drive's arrival clock reads in, the one rule every way of starting navigation (a real Start and the
     * demo / simulated drive) uses: the selected place's own zone when it is the destination, else the nearest
     * described place's. Null when nothing is known (the phone's clock stands in).
     */
    fun zoneForDestination(selectedFeatureId: String?, selectedAt: LatLng?, dest: LatLng): PlaceZone? =
        PlaceZones.zoneFor(selectedFeatureId?.takeIf { selectedAt != null && selectedAt.distanceTo(dest) < SELECTED_IS_DESTINATION_M }, dest.lat, dest.lng)

    class Result(val clock: String, val suffix: String?) {
        val text: String get() = if (suffix == null) clock else "$clock $suffix"
    }

    /** The place the active navigation ends at; the surfaces read it, nothing here makes a network call. */
    @Volatile
    var destination: PlaceZone? = null

    fun format(
        arrivalMs: Long,
        destination: PlaceZone?,
        phone: ZoneId,
        use24h: Boolean,
        locale: Locale = Locale.getDefault(),
        shortName: ShortName = jvmShortName,
        /** The moment of the call: the phone's offset is read NOW, the destination's at [arrivalMs]. */
        nowMs: Long = arrivalMs,
    ): Result {
        val fmt = app.vela.core.data.ClockFormat.formatter(use24h, locale)
        val sec = Math.floorDiv(arrivalMs, 1000L)
        val phoneOff = phone.rules.getOffset(Instant.ofEpochMilli(nowMs)).totalSeconds
        if (destination == null) return Result(Instant.ofEpochMilli(arrivalMs).atZone(phone).toLocalTime().format(fmt), null)
        val destOff = destination.offsetSec(sec)
        val clock = destination.localDateTime(arrivalMs).toLocalTime().format(fmt)
        return Result(clock, if (destOff == phoneOff) null else suffix(destination.id, destOff, arrivalMs, locale, shortName))
    }

    /** JVM default; the app passes an ICU-backed provider. */
    val jvmShortName: ShortName = { id, ms, loc ->
        val daylight = runCatching { ZoneId.of(id).rules.isDaylightSavings(Instant.ofEpochMilli(ms)) }.getOrDefault(false)
        java.util.TimeZone.getTimeZone(id).getDisplayName(daylight, java.util.TimeZone.SHORT, loc)
    }

    /** The platform's short name when it has a real one, else Google's GMT shape ("GMT+9", "GMT+5:30", "GMT-3"). */
    internal fun suffix(id: String?, offSec: Int, epochMs: Long, locale: Locale, shortName: ShortName): String {
        id?.let { z -> shortName(z, epochMs, locale) }?.trim()
            ?.takeIf { it.isNotEmpty() && !it.startsWith("GMT") && !it.startsWith("UTC") && it.none { c -> c.isDigit() } }?.let { return it }
        val abs = Math.abs(offSec)
        val h = abs / 3600
        val m = abs % 3600 / 60
        return "GMT" + (if (offSec < 0) "-" else "+") + h + (if (m != 0) ":%02d".format(m) else "")
    }
}
