package app.vela.core.data.camera

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sqrt

/** Row order of the browse list: by camera count (the index order) or live video first. */
enum class CameraBrowseSort { COUNT, LIVE_FIRST }

/**
 * The pure rules of the "Browse cameras" list: which places a level shows (name search, Live only, sort) and which
 * cameras belong to a city. The index does not say which city a camera belongs
 * to, so a city's cameras are the ones within [CITY_RADIUS_KM] of its middle, the same 30 km the index was built with.
 */
object CameraBrowseModel {
    const val CITY_RADIUS_KM = 30.0
    private const val KM_PER_DEG = 111.32

    /** The places under [parentId] ("" = the countries) after the name search, the Live only filter and the sort. */
    fun rows(index: CameraPlaceIndex, parentId: String, query: String, liveOnly: Boolean, sort: CameraBrowseSort): List<CameraPlace> {
        val base = if (parentId.isEmpty()) index.countries() else index.children(parentId)
        val q = query.trim()
        val kept = base.filter { (q.isEmpty() || it.name.contains(q, ignoreCase = true)) && (!liveOnly || it.live > 0) }
        return when (sort) {
            CameraBrowseSort.COUNT -> kept.sortedByDescending { it.total }
            CameraBrowseSort.LIVE_FIRST -> kept.sortedWith(compareByDescending<CameraPlace> { it.live }.thenByDescending { it.total })
        }
    }

    /** Great-circle distance in kilometers (haversine). */
    fun distanceKm(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val r = 6371.0088
        val p1 = Math.toRadians(lat1); val p2 = Math.toRadians(lat2)
        val dp = p2 - p1; val dl = Math.toRadians(lng2 - lng1)
        val sp = Math.sin(dp / 2); val sl = Math.sin(dl / 2)
        val a = sp * sp + Math.cos(p1) * Math.cos(p2) * sl * sl
        return 2 * r * Math.asin(sqrt(a.coerceIn(0.0, 1.0)))
    }

    /**
     * Dataset rows within [radiusKm] of the point, moving pictures first and nearest first inside each group. [liveOnly]
     * keeps those only, [offered] leaves out the cameras that do not play here (`~geo`). A circle that would cross the antimeridian is clamped to the box the dataset supports.
     */
    fun camerasNear(ds: TrafficCameraDataset, lat: Double, lng: Double, radiusKm: Double = CITY_RADIUS_KM, liveOnly: Boolean = false, offered: (Int) -> Boolean = { true }): List<Int> {
        val dLat = radiusKm / KM_PER_DEG
        val dLng = radiusKm / (KM_PER_DEG * cos(Math.toRadians(lat)).coerceAtLeast(0.05))
        val ids = ds.inBox((lat - dLat).coerceAtLeast(-90.0), (lng - dLng).coerceAtLeast(-180.0), (lat + dLat).coerceAtMost(90.0), (lng + dLng).coerceAtMost(180.0))
        return ids.asSequence()
            .filter { (!liveOnly || ds.isMoving(it)) && offered(it) && distanceKm(lat, lng, ds.lat(it), ds.lng(it)) <= radiusKm }
            .sortedWith(compareByDescending<Int> { ds.isMoving(it) }.thenBy { abs(ds.lat(it) - lat) + abs(ds.lng(it) - lng) })
            .toList()
    }

    /** A city's cameras, decoded: [camerasNear] around the city's point. */
    fun cityCameras(ds: TrafficCameraDataset, city: CameraPlace, liveOnly: Boolean = false, offered: (Int) -> Boolean = { true }): List<TrafficCamera> =
        camerasNear(ds, city.lat, city.lng, CITY_RADIUS_KM, liveOnly, offered).map { ds.camera(it) }

    /** The cameras whose name or source contains the search text (all of them when it is blank). */
    fun filterByName(cams: List<TrafficCamera>, query: String): List<TrafficCamera> {
        val q = query.trim()
        return if (q.isEmpty()) cams else cams.filter { it.name.contains(q, ignoreCase = true) || it.source.contains(q, ignoreCase = true) }
    }

    /** The places from the country down to [id], for the list's header; empty when the id is unknown. */
    fun trail(index: CameraPlaceIndex, id: String): List<CameraPlace> {
        val out = ArrayList<CameraPlace>()
        var cur = index.place(id)
        while (cur != null && out.size < 4) { out.add(0, cur); cur = if (cur.parent.isEmpty()) null else index.place(cur.parent) }
        return out
    }
}

/**
 * The Browse cameras search (SPEC 4.9c): every camera of the list is a candidate, not just the places of the current level. A camera
 * matches when every word of the query is the start of a word in its name, source, country (code and English name) or category, case and
 * accent blind ("zurich" finds "Zürich"). Results come nearest first to the point, at most [LIMIT]. Pure; run it off the main thread.
 */
object CameraSearch {
    const val LIMIT = 100

    private val MARKS = Regex("""\p{M}+""")
    private val SPLIT = Regex("""[^\p{L}\p{N}]+""")

    /** Lower case with accents removed. */
    fun fold(s: String): String =
        if (s.all { it.code < 128 }) s.lowercase() else MARKS.replace(java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD), "").lowercase()

    /** The query's folded words; empty for a blank query. */
    fun words(q: String): List<String> = SPLIT.split(fold(q)).filter { it.isNotEmpty() }

    fun search(
        ds: TrafficCameraDataset,
        query: String,
        lat: Double,
        lng: Double,
        limit: Int = LIMIT,
        category: String? = null,
        offered: (Int) -> Boolean = { true },
        countryName: (String) -> String = { cc -> if (cc.length == 2) java.util.Locale("", cc).getDisplayCountry(java.util.Locale.ENGLISH) else cc },
    ): List<CameraDistance> {
        val want = words(query)
        if (want.isEmpty()) return emptyList()
        val countries = HashMap<String, List<String>>()
        val hits = ArrayList<Pair<Int, Double>>()
        for (i in 0 until ds.size) {
            if ((category != null && ds.category(i) != category) || !offered(i)) continue
            val c = ds.camera(i)
            val have = SPLIT.split(fold(c.name + " " + c.source + " " + c.category.replace('_', ' '))).toMutableList()
            have.addAll(countries.getOrPut(c.country) { SPLIT.split(fold(c.country + " " + countryName(c.country))).toList() })
            if (want.all { w -> have.any { it.startsWith(w) } }) hits.add(i to CameraBrowseModel.distanceKm(lat, lng, c.lat, c.lng))
        }
        hits.sortBy { it.second }
        return hits.take(limit).map { CameraDistance(ds.camera(it.first), it.second) }
    }
}
