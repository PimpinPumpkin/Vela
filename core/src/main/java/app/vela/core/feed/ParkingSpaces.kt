package app.vela.core.feed

import app.vela.core.data.NearbyParking
import app.vela.core.data.ParkingKind
import app.vela.core.data.ParkingLot
import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo
import app.vela.core.util.PlaceNames
import kotlinx.serialization.json.JsonElement
import kotlin.math.cos

/** The free spaces of one car park, as [feed], or another [site], counted them at [atMs]. [hourly] is its price for an
 *  hour as the feed gives it, only when one price holds at all times; [booking] what a stay booked at [site] costs. */
class SpaceCount(
    val name: String, val at: LatLng, val free: Int?, val total: Int?, val atMs: Long?, val hourly: String?, val feed: Feed? = null,
    val site: String? = null, val booking: String? = null,
)

/** A car park of the "Parking nearby" list with its count, when there is one. */
class LotNow(val lot: ParkingLot, val now: SpaceCount?)

/**
 * Free parking spaces around a point (SPEC 5.14): Germany from MobiData BW, Hong Kong and Singapore
 * from their governments' portals. A count older than [FRESH_MS] is not shown.
 */
class ParkingSpaces(private val feeds: OpenFeeds) {
    /** Empty where no feed reaches, or none answers. */
    suspend fun around(at: LatLng): List<SpaceCount> = when {
        inBox(at, 45.8, 5.9, 55.1, 15.1) -> germany(at)
        inBox(at, 22.1, 113.8, 22.6, 114.45) -> hongKong()
        inBox(at, 1.2, 103.6, 1.48, 104.05) -> singapore()
        else -> emptyList()
    }.filter { it.at.distanceTo(at) <= REACH_M && (it.free != null || it.hourly != null) }

    private fun inBox(p: LatLng, s: Double, w: Double, n: Double, e: Double) = p.lat in s..n && p.lng in w..e

    /** Asked for the point to about 100 m, so the server does not learn the exact destination. */
    private suspend fun germany(at: LatLng): List<SpaceCount> {
        fun n(v: Double) = String.format(java.util.Locale.US, "%.3f", v)
        val url = "https://api.mobidata-bw.de/park-api/api/public/v3/parking-sites?lat=${n(at.lat)}&lon=${n(at.lng)}&radius=900&purpose=CAR&limit=100"
        return feeds.read(Feed.MOBIDATA_BW, url, KEEP_MS) { e ->
            if (e.at("items") == null) null else e.rows("items").filter { it.text("has_realtime_data") == "true" }.mapNotNull { p ->
                count(p.text("name"), p.number("lat"), p.number("lon"), p.number("realtime_free_capacity"), p.number("realtime_capacity") ?: p.number("capacity"),
                    timeOf(p.text("realtime_data_updated_at"), "UTC"), null, Feed.MOBIDATA_BW)
            }
        }.orEmpty()
    }

    private suspend fun hongKong(): List<SpaceCount> {
        val base = "https://api.data.gov.hk/v1/carpark-info-vacancy?vehicleTypes=privateCar&lang=en_US&data="
        val places = feeds.read(Feed.HONG_KONG, base + "info", MONTH_MS) { e -> e.rows("results").ifEmpty { null } } ?: return emptyList()
        val counts = feeds.read(Feed.HONG_KONG, base + "vacancy", KEEP_MS) { e -> e.rows("results").ifEmpty { null } }.orEmpty().associateBy { it.text("park_Id") }
        return places.mapNotNull { p ->
            // Type A is a number of spaces; B only says "some".
            val c = counts[p.text("park_Id")]?.at("privateCar.0")?.takeIf { it.text("vacancy_type") == "A" }
            val price = p.rows("privateCar.hourlyCharges").map { it.number("price") }.distinct().singleOrNull()?.takeIf { it > 0 }
            count(p.text("name"), p.number("latitude"), p.number("longitude"), c.number("vacancy"), p.number("privateCar.space"),
                timeOf(c.text("lastupdate"), "Asia/Hong_Kong"), price?.let { "HK$" + (if (it % 1.0 == 0.0) it.toInt().toString() else it.toString()) }, Feed.HONG_KONG)
        }
    }

    private suspend fun singapore(): List<SpaceCount> {
        val list = "https://data.gov.sg/api/action/datastore_search?resource_id=d_23f946fa557947f93a8043bbef41dd09&limit=3000&fields=car_park_no,address,x_coord,y_coord"
        val places = feeds.read(Feed.SINGAPORE, list, MONTH_MS) { e -> e.rows("result.records").ifEmpty { null } }.orEmpty().associateBy { it.text("car_park_no") }
        if (places.isEmpty()) return emptyList()
        return feeds.read(Feed.SINGAPORE, "https://api.data.gov.sg/v1/transport/carpark-availability", KEEP_MS) { e -> e.rows("items.0.carpark_data").ifEmpty { null } }.orEmpty().mapNotNull { c ->
            val p = places[c.text("carpark_number")] ?: return@mapNotNull null
            val cars = c.rows("carpark_info").firstOrNull { it.text("lot_type") == "C" } ?: return@mapNotNull null
            val at = svy21(p.number("x_coord") ?: return@mapNotNull null, p.number("y_coord") ?: return@mapNotNull null)
            count(p.text("address")?.let(::readable), at.lat, at.lng, cars.number("lots_available"), cars.number("total_lots"), timeOf(c.text("update_datetime"), "Asia/Singapore"), null, Feed.SINGAPORE)
        }
    }

    private fun count(name: String?, lat: Double?, lng: Double?, free: Double?, total: Double?, atMs: Long?, hourly: String?, feed: Feed): SpaceCount? {
        if (name == null || lat == null || lng == null) return null
        val all = total?.toInt()?.takeIf { it in 1..50_000 }
        val fresh = atMs != null && feeds.now() - atMs in -300_000L..FRESH_MS
        // Below nothing, or more than there are: not a count.
        val n = free?.toInt()?.takeIf { fresh && it >= 0 && (all == null || it <= all) }
        return SpaceCount(name, LatLng(lat, lng), n, all, atMs.takeIf { n != null }, hourly, feed)
    }

    companion object {
        const val REACH_M = 800.0
        const val FRESH_MS = 30 * 60_000L
        private const val KEEP_MS = 5 * 60_000L
        private const val MONTH_MS = 30 * 86_400_000L

        /** Singapore's own grid in meters around its origin. The island is 40 km wide, so a flat
         *  reckoning is right to a few meters. */
        internal fun svy21(x: Double, y: Double): LatLng =
            LatLng(1.366666 + (y - 38_744.572) / 110_575.0, 103.833333 + (x - 28_001.642) / (111_320.0 * cos(Math.toRadians(1.366666))))

        /** "BLK 231 BRAS BASAH BASEMENT CAR PARK" in ordinary letters. */
        internal fun readable(s: String): String = s.lowercase().split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }

        /**
         * [lots], the map's own car parks around [dest], with their counts, then the counted ones the
         * map does not have, each group nearest first. A count belongs to the lot on its spot (40 m) or
         * to one of the same name within 150 m.
         */
        fun join(lots: List<ParkingLot>, counts: List<SpaceCount>, dest: LatLng): List<LotNow> {
            val left = counts.toMutableList()
            fun same(a: String?, b: String) = PlaceNames.normalized(a).let { it.isNotEmpty() && it == PlaceNames.normalized(b) }
            val own = lots.map { lot ->
                val hit = left.map { it to it.at.distanceTo(lot.location) }.filter { (c, m) -> m <= 40 || m <= 150 && same(lot.name, c.name) }.minByOrNull { it.second }?.first
                if (hit != null) left.remove(hit)
                LotNow(lot, hit)
            }
            val more = left.map { c -> c to c.at.distanceTo(dest) }.sortedBy { it.second }.map { (c, m) ->
                LotNow(ParkingLot(c.name, c.at, m, NearbyParking.walkMinutes(m), ParkingKind.OTHER, c.total), c)
            }
            return own + more
        }
    }
}
