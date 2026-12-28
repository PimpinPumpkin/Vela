package app.vela.core.timeline

import app.vela.core.data.PlaceActivity
import app.vela.core.data.RecentQuery
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * What a place's "Your visits and history" page shows, all from this phone (SPEC 5.12).
 *
 * A timeline visit belongs to a place when its `placeRef` is one of the place's ids (the Google place id, or Vela's own
 * id for it), else when the stay's center is within [NEAR_M] of the place. History entries (searches, opens,
 * directions, calls, shares, saves) belong to it by place id, or by the same name within [NEAR_M].
 */
object PlaceVisits {
    /** A stay this close to the place counts as a visit to it when no id ties them together. */
    const val NEAR_M = 60.0

    /** Visits of [visits] that belong to the place ([refs] = its ids, [lat]/[lng] = where it is), newest first, deleted ones left out. */
    fun forPlace(visits: List<StoredVisit>, refs: Collection<String?>, lat: Double, lng: Double): List<StoredVisit> {
        val ids = refs.filterNotNull().filter { it.isNotBlank() }.toSet()
        return visits.asSequence()
            .filter { !it.deleted }
            .filter { v -> (v.placeRef != null && v.placeRef in ids) || distanceM(v.lat, v.lng, lat, lng) <= NEAR_M }
            .distinctBy { it.id }
            .sortedByDescending { it.effectiveStartMs() }
            .toList()
    }

    /** Whole minutes between a visit's effective start and end (0 for a stay shorter than half a minute). */
    fun minutes(v: StoredVisit): Long {
        val ms = (v.effectiveEndMs() - v.effectiveStartMs()).coerceAtLeast(0L)
        return (ms + 30_000L) / 60_000L
    }

    /** The activity of [all] about this place ([id], [name], [lat]/[lng]), most recent first as stored. */
    fun activityFor(all: List<PlaceActivity>, ids: Collection<String?>, name: String, lat: Double, lng: Double): List<PlaceActivity> {
        val keys = ids.filterNotNull().filter { it.isNotBlank() }.toSet()
        return all.filter { a ->
            a.place.id in keys ||
                (name.isNotBlank() && a.place.name.equals(name, ignoreCase = true) && distanceM(a.place.lat, a.place.lng, lat, lng) <= NEAR_M)
        }
    }

    /**
     * The remembered searches that were for this place: the query is the place's name (case, spacing and punctuation
     * ignored). A shorter query ("cafe" for "Cafe Nero") is not claimed, so Delete never wipes a general search.
     */
    fun queriesFor(all: List<RecentQuery>, name: String): List<RecentQuery> {
        val n = norm(name)
        if (n.isEmpty()) return emptyList()
        return all.filter { q ->
            val s = norm(q.query)
            s.isNotEmpty() && s == n
        }
    }

    private fun norm(s: String): String =
        s.lowercase().filter { it.isLetterOrDigit() }

    /** Great-circle distance in meters. */
    fun distanceM(aLat: Double, aLng: Double, bLat: Double, bLng: Double): Double {
        val r = 6_371_000.0
        val dLat = Math.toRadians(bLat - aLat)
        val dLng = Math.toRadians(bLng - aLng)
        val h = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(aLat)) * cos(Math.toRadians(bLat)) * sin(dLng / 2) * sin(dLng / 2)
        val c = h.coerceIn(0.0, 1.0)
        return 2 * r * atan2(sqrt(c), sqrt(1 - c))
    }
}
