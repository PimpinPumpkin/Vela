package app.vela.core.util

import app.vela.core.model.Place
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.TimeZone
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * The clock of the place being looked at, not the phone's. Google's place reply carries the place's IANA
 * zone on every result (`[1][30]` of the place node) and, on a focused result, the zone's own rules
 * (`[0][5][1][0]` = `[id, names, standardOffsetMinutes, [utcHour, dstMinutes, utcHour, dstMinutes, ...]]`:
 * the last transition already behind the reply, then the coming ones). The rules are what keeps a phone
 * with a stale time-zone database right after a law change (a region that moves its clocks for good, while a
 * phone with the old data keeps the old offset): where Google sent them they win over the phone's own table.
 *
 * Offset order for an instant: Google's rules when the instant is at or after their first transition (or
 * they list none), else the phone's table for the zone id, else the phone's own zone.
 */
class PlaceZone internal constructor(
    val id: String?,
    private val stdSec: Int?,
    private val stepSec: LongArray = LongArray(0),
    private val dstSec: IntArray = IntArray(0),
) {
    /** Seconds east of UTC at [epochSec] in this place. */
    fun offsetSec(epochSec: Long): Int {
        if (stdSec != null && (stepSec.isEmpty() || epochSec >= stepSec[0])) {
            var dst = 0
            for (i in stepSec.indices) { if (stepSec[i] <= epochSec) dst = dstSec[i] else break }
            return stdSec + dst
        }
        id?.let { z -> runCatching { return ZoneId.of(z).rules.getOffset(Instant.ofEpochSecond(epochSec)).totalSeconds } }
        return TimeZone.getDefault().getOffset(epochSec * 1000L) / 1000
    }

    /** The wall clock here at [epochMs]. */
    fun localDateTime(epochMs: Long): LocalDateTime {
        val s = Math.floorDiv(epochMs, 1000L)
        return LocalDateTime.ofEpochSecond(s + offsetSec(s), 0, ZoneOffset.UTC)
    }

    /**
     * The instant at which the wall clock here reads [local]: the later one in a repeated hour (clocks back), and in a
     * skipped hour (clocks forward) the instant the clock reaches after the jump (02:30 reads as 03:30).
     * The offsets a day either side of the wall time bracket any one transition, so each is tried and kept when it holds.
     */
    fun epochSec(local: LocalDateTime): Long {
        val wall = local.toEpochSecond(ZoneOffset.UTC)
        val before = offsetSec(wall - 86_400L)
        val after = offsetSec(wall + 86_400L)
        val holds = listOf(before, after).distinct().map { wall - it }.filter { e -> wall - offsetSec(e) == e }
        return holds.maxOrNull() ?: (wall - before)
    }

    override fun equals(other: Any?): Boolean = other is PlaceZone && id == other.id && stdSec == other.stdSec &&
        stepSec.contentEquals(other.stepSec) && dstSec.contentEquals(other.dstSec)

    override fun hashCode(): Int = (id?.hashCode() ?: 0) * 31 + (stdSec ?: 0) + stepSec.size

    companion object {
        /** Google's rules block `[id, names, standardOffsetMinutes, [utcHour, dstMinutes, ...]]`, or null for any other shape. */
        fun fromBlock(block: JsonElement?): PlaceZone? {
            val a = block as? JsonArray ?: return null
            val id = (a.getOrNull(0) as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.length in 3..40 } ?: return null
            val stdMin = (a.getOrNull(2) as? JsonPrimitive)?.intOrNull?.takeIf { it in -14 * 60..14 * 60 } ?: return null
            val rawSteps = a.getOrNull(3)
            if (rawSteps != null && rawSteps !is JsonNull && rawSteps !is JsonArray) return null // not the rules shape: no fixed-offset zone from a guess
            val flat = (rawSteps as? JsonArray)?.map { (it as? JsonPrimitive)?.intOrNull ?: return null }.orEmpty()
            if (flat.size % 2 != 0) return null
            val n = flat.size / 2
            val steps = LongArray(n) { flat[it * 2] * 3600L }
            val dst = IntArray(n) { flat[it * 2 + 1] * 60 }
            if (steps.indices.any { it > 0 && steps[it] <= steps[it - 1] } || dst.any { it < 0 || it > 3 * 3600 }) return null
            return PlaceZone(id, stdMin * 60, steps, dst)
        }
    }
}

/**
 * The zone of every place Google has described this session. [SearchParser] feeds it from each reply; the
 * UI asks it for the zone of the place on screen. A place Google never described (a dropped pin, an
 * on-device place) takes the zone of the nearest described place within [NEAR_M], else null, and the
 * caller keeps the phone's clock.
 */
object PlaceZones {
    private const val NEAR_M = 60_000.0
    private const val MAX_FEATURES = 2_000
    private const val MAX_SAMPLES = 300

    private class Sample(val lat: Double, val lng: Double, val zoneId: String)

    private val lock = Any()
    private val byFeature = object : LinkedHashMap<String, String>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > MAX_FEATURES
    }
    private val samples = ArrayList<Sample>()
    private val rules = HashMap<String, PlaceZone>()

    /** A place's zone id from a reply. One sample per ~0.05 degree cell and zone keeps the nearest-place table small. */
    fun learn(featureId: String?, lat: Double?, lng: Double?, zoneId: String?) {
        val z = zoneId?.trim()?.takeIf { it.length in 3..40 && '/' in it && ' ' !in it } ?: return
        synchronized(lock) {
            featureId?.takeIf { it.isNotBlank() }?.let { byFeature[it.lowercase()] = z }
            if (lat == null || lng == null) return
            val cell = { v: Double -> Math.round(v * 20.0) }
            if (samples.any { it.zoneId == z && cell(it.lat) == cell(lat) && cell(it.lng) == cell(lng) }) return
            if (samples.size >= MAX_SAMPLES) samples.removeAt(0)
            samples.add(Sample(lat, lng, z))
        }
    }

    /** The rules Google sent for a zone: every place of that zone id uses them from now on. */
    fun learnRules(zone: PlaceZone) {
        val id = zone.id ?: return
        synchronized(lock) { rules[id] = zone }
    }

    /** How near a described place must be to speak for a point when the question is whether a zone border lies between two points. */
    const val SURE_M = 15_000.0

    /** The zone of the place with [featureId] at [lat]/[lng]; null when nothing is known within [withinM]. */
    fun zoneFor(featureId: String?, lat: Double, lng: Double, withinM: Double = NEAR_M): PlaceZone? = synchronized(lock) {
        val id = featureId?.takeIf { it.isNotBlank() }?.let { byFeature[it.lowercase()] } ?: nearest(lat, lng, withinM) ?: return null
        rules[id] ?: PlaceZone(id, null)
    }

    fun zoneFor(p: Place): PlaceZone? = zoneFor(p.featureId, p.location.lat, p.location.lng)

    /** The wall clock at the place at [nowMs], or null when its zone is unknown (the caller keeps the phone's clock). */
    fun localDateTime(p: Place, nowMs: Long = System.currentTimeMillis()): LocalDateTime? = zoneFor(p)?.localDateTime(nowMs)

    /** The zone learned for the place, else the one clock of the single-zone country it lies in ([SingleZoneCountry]); null when neither is known. */
    fun knownZoneFor(p: Place): PlaceZone? = zoneFor(p) ?: SingleZoneCountry.zoneFor(p.location.lat, p.location.lng)

    /** [now] on the phone's wall clock as the place's own wall clock, when a reply described its zone; [now] itself otherwise. */
    fun localClock(p: Place, now: LocalDateTime): LocalDateTime =
        zoneFor(p)?.localDateTime(now.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()) ?: now

    /** The wall clock at the place at [nowMs]: its learned zone, else its country's single zone, last the phone's clock. */
    fun localNow(p: Place, nowMs: Long = System.currentTimeMillis()): LocalDateTime =
        knownZoneFor(p)?.localDateTime(nowMs) ?: LocalDateTime.ofInstant(Instant.ofEpochMilli(nowMs), ZoneId.systemDefault())

    private fun nearest(lat: Double, lng: Double, withinM: Double): String? {
        var best: String? = null
        var bestD = withinM
        val kx = 111_320.0 * Math.cos(Math.toRadians(lat))
        for (s in samples) {
            val dx = (s.lng - lng) * kx
            val dy = (s.lat - lat) * 110_540.0
            val d = Math.sqrt(dx * dx + dy * dy)
            if (d < bestD) { bestD = d; best = s.zoneId }
        }
        return best
    }

    /** Forgets everything (tests). */
    fun clear() = synchronized(lock) { byFeature.clear(); samples.clear(); rules.clear() }
}
