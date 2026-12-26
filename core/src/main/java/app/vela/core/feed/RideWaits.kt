package app.vela.core.feed

import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo
import app.vela.core.util.PlaceNames
import kotlinx.serialization.json.JsonElement
import kotlin.math.abs
import kotlin.math.roundToInt

/** An open ride and the wait posted for it. */
data class RideWait(val name: String, val minutes: Int)

/** The open rides of a park, the longest wait first, when that was measured, and who said so. */
class ParkWaits(val rides: List<RideWait>, val atMs: Long, val credits: List<Feed>) {
    val averageMin: Int get() = rides.map { it.minutes }.average().roundToInt()
}

/**
 * The waits at a theme park (SPEC 5.14) from ThemeParks.wiki and Queue-Times. Both keep a list of
 * parks; the one that has the place's name and lies within [NEAR_M] of it is the park. A ride both
 * post is taken once, and not at all when they are more than [APART_MIN] minutes apart. Numbers older
 * than [FRESH_MS] are not shown, nor fewer than [LEAST] rides.
 */
class RideWaits(private val feeds: OpenFeeds) {
    internal class Park(val rides: List<RideWait>, val atMs: Long)

    suspend fun of(name: String, at: LatLng): ParkWaits? = join(
        listOfNotNull(
            runFeed { themeParks(name, at) }?.let { Feed.THEME_PARKS to it },
            runFeed { queueTimes(name, at) }?.let { Feed.QUEUE_TIMES to it },
        ),
        feeds.now(),
    )

    private suspend fun runFeed(ask: suspend () -> Park?): Park? = ask()

    private suspend fun themeParks(name: String, at: LatLng): Park? {
        val named = feeds.read(Feed.THEME_PARKS, "$WIKI/destinations", WEEK_MS) { e ->
            e.rows("destinations").flatMap { it.rows("parks") }.mapNotNull { p -> p.text("id")?.let { id -> p.text("name")?.let { id to it } } }.ifEmpty { null }
        }.orEmpty().filter { sameName(it.second, name) }
        for ((id, _) in named.take(2)) {
            // The list has no positions, the park's own page does.
            val spot = feeds.read(Feed.THEME_PARKS, "$WIKI/entity/$id", 4 * WEEK_MS) { spot(it, "location.latitude", "location.longitude") } ?: continue
            if (spot.distanceTo(at) > NEAR_M) continue
            return feeds.read(Feed.THEME_PARKS, "$WIKI/entity/$id/live", KEEP_MS) { e ->
                park(e.rows("liveData").filter { it.text("entityType") == "ATTRACTION" }, { it.text("status") == "OPERATING" }, "queue.STANDBY.waitTime", "lastUpdated")
            }
        }
        return null
    }

    private suspend fun queueTimes(name: String, at: LatLng): Park? {
        val id = feeds.read(Feed.QUEUE_TIMES, "$QUEUE/parks.json", WEEK_MS) { e ->
            e.rows().flatMap { it.rows("parks") }.ifEmpty { null }
        }.orEmpty().filter { sameName(it.text("name").orEmpty(), name) }
            .firstOrNull { p -> spot(p, "latitude", "longitude")?.let { it.distanceTo(at) <= NEAR_M } == true }?.text("id") ?: return null
        return feeds.read(Feed.QUEUE_TIMES, "$QUEUE/parks/$id/queue_times.json", KEEP_MS) { e ->
            // It writes 0 for "nothing posted" as well, and has the single rider line as a ride of its own.
            park(e.rows("rides") + e.rows("lands").flatMap { it.rows("rides") }, { it.text("is_open") == "true" && it.number("wait_time") != 0.0 }, "wait_time", "last_updated")
                ?.let { p -> Park(p.rides.filter { "singlerider" !in key(it) }, p.atMs) }
        }
    }

    private fun park(all: List<JsonElement>, open: (JsonElement) -> Boolean, wait: String, time: String): Park? {
        val newest = all.mapNotNull { timeOf(it.text(time), "UTC") }.maxOrNull() ?: return null
        return Park(all.filter(open).mapNotNull { r -> r.number(wait)?.takeIf { it in 0.0..300.0 }?.let { m -> r.text("name")?.let { RideWait(it, m.toInt()) } } }, newest)
    }

    private fun spot(e: JsonElement, lat: String, lng: String): LatLng? = e.number(lat)?.let { la -> e.number(lng)?.let { LatLng(la, it) } }

    companion object {
        const val NEAR_M = 2_000.0
        const val APART_MIN = 15
        const val LEAST = 3
        const val FRESH_MS = 30 * 60_000L
        private const val KEEP_MS = 5 * 60_000L
        private const val WEEK_MS = 7 * 86_400_000L
        private const val WIKI = "https://api.themeparks.wiki/v1"
        private const val QUEUE = "https://queue-times.com"

        /** Words both sides leave out or add at will. */
        private val FILLER = setOf("park", "theme", "resort", "the", "amusement", "water")

        /** Whether every telling word of the shorter name is in the longer one. */
        internal fun sameName(a: String, b: String): Boolean {
            fun words(s: String) = PlaceNames.normalized(s).split(' ').filterTo(HashSet()) { it.isNotEmpty() && it !in FILLER }
            val (x, y) = words(a) to words(b)
            return x.isNotEmpty() && y.isNotEmpty() && (x.containsAll(y) || y.containsAll(x))
        }

        private fun key(r: RideWait) = r.name.lowercase().filter { it.isLetterOrDigit() }

        internal fun join(parks: List<Pair<Feed, Park>>, nowMs: Long): ParkWaits? {
            val fresh = parks.filter { nowMs - it.second.atMs in -300_000L..FRESH_MS }.ifEmpty { return null }
            val rides = fresh.flatMap { it.second.rides }.groupBy { key(it) }.values
                .filter { g -> abs(g.first().minutes - g.last().minutes) <= APART_MIN }.map { it.first() }
                .sortedWith(compareByDescending<RideWait> { it.minutes }.thenBy { it.name })
            if (rides.size < LEAST) return null
            return ParkWaits(rides, minOf(nowMs, fresh.minOf { it.second.atMs }), fresh.map { it.first })
        }
    }
}
