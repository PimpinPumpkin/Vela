package app.vela.core.timeline

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.SavedPlace
import app.vela.core.model.distanceTo
import java.util.Locale

/**
 * Names a detected visit from on-device places only, first hit wins:
 *
 * 1. Saved places: Home/Work/starred/list places within [SAVED_RADIUS_M].
 * 2. Recently searched/opened places within [RECENT_RADIUS_M]: the caller merges
 *    `RecentPlaceStore.recent()` with the viewed/directions entries of
 *    `PlaceActivityStore` into plain [SavedPlace] rows before calling.
 * 3. The offline place packs already on the phone within [PACK_RADIUS_M]: the caller
 *    passes `OfflinePoiStore.near(center, radius)` rows (viewport index plus every
 *    installed region pack); this file never queries anything itself.
 * 4. Else null: the visit stays unnamed and the UI shows [displayFallback].
 *
 * Never reverse-geocodes and never searches Google to name a visit: every input is a
 * row already on the phone, so matching performs zero network lookups. This file imports
 * nothing from `net/`, `web/`, or any geocoder client; keep it that way.
 *
 * [placeRef] is the winning row's own id (a saved id or a pack id); a later read resolves
 * it back through the saved store, then recents/activity, then the pack DBs. The confidence
 * score is informational (nearer + higher tier = surer) and is NOT persisted: the job-3
 * schema keeps only `placeRef`/`label`, and a rename (`labelOverride`) always wins over
 * whatever was detected (see `TimelineDb.setVisitMatch`).
 */
enum class MatchSource { SAVED, RECENT, PACK }

/** The winning place for one visit, with how far it was and how sure the match is (0..1). */
data class VisitMatch(
    val placeRef: String,
    val label: String,
    val source: MatchSource,
    val distanceM: Double,
    val radiusM: Double,
    val confidence: Double,
)

object TimelineMatch {
    /** A saved place this close to a visit names it (today's TimelinePage rule, kept). */
    const val SAVED_RADIUS_M = 120.0

    /** A recently searched/opened place this close names it. */
    const val RECENT_RADIUS_M = 100.0

    /** A downloaded pack POI this close names it, only where a region is downloaded. */
    const val PACK_RADIUS_M = 80.0

    /**
     * Candidates this close to equally near count as tied: the one with more past visits
     * wins instead of the coin flip going to list order.
     */
    const val TIE_M = 2.0

    /**
     * The effective radius for one [baseM] tier: the base plus half the fixes' mean accuracy
     * (a vague center matches wider, but less surely) plus a minute of dwell quarter-metered
     * up to two hours (a long stay earns slack for GPS drift), capped at 1.5x the base.
     * Unknown accuracy ([Double.NaN] or <= 0) adds nothing.
     */
    fun matchRadius(baseM: Double, dwellMs: Long, accuracyM: Double): Double {
        val accBonus = if (accuracyM.isNaN() || accuracyM <= 0.0) 0.0
            else (accuracyM * 0.5).coerceIn(0.0, baseM)
        val dwellMin = (dwellMs / 60_000.0).coerceIn(0.0, 120.0)
        return (baseM + accBonus + dwellMin * 0.25).coerceAtMost(baseM * 1.5)
    }

    /** 0..1: the tier's base (saved 0.95, recent 0.85, pack 0.70) fading with distance/radius. */
    fun confidence(source: MatchSource, distanceM: Double, radiusM: Double): Double {
        val base = when (source) {
            MatchSource.SAVED -> 0.95
            MatchSource.RECENT -> 0.85
            MatchSource.PACK -> 0.70
        }
        val frac = if (radiusM <= 0.0) 1.0 else (distanceM / radiusM).coerceIn(0.0, 1.0)
        return (base - 0.3 * frac).coerceIn(0.05, 0.99)
    }

    /**
     * The best place for the visit at [center], or null when nothing on the phone is close.
     * [dwellMs] is `endMs - startMs`; [accuracyM] the mean accuracy of the visit's fixes
     * (NaN when unknown). [visitCounts] maps place id to past visits (timeline clusters
     * and/or place-activity counts, caller's choice): equidistant candidates break toward
     * the higher count. Blank-named rows and permanently-closed pack POIs never win.
     */
    fun match(
        center: LatLng,
        dwellMs: Long,
        accuracyM: Double = Double.NaN,
        saved: List<SavedPlace> = emptyList(),
        recents: List<SavedPlace> = emptyList(),
        packs: List<Place> = emptyList(),
        visitCounts: Map<String, Int> = emptyMap(),
    ): VisitMatch? {
        bestWithin(center, saved.map { Cand(it.id, it.name, it.location) }, matchRadius(SAVED_RADIUS_M, dwellMs, accuracyM), MatchSource.SAVED, visitCounts)?.let { return it }
        bestWithin(center, recents.map { Cand(it.id, it.name, it.location) }, matchRadius(RECENT_RADIUS_M, dwellMs, accuracyM), MatchSource.RECENT, visitCounts)?.let { return it }
        val open = packs.filterNot { it.permanentlyClosed }.map { Cand(it.id, it.name, it.location) }
        bestWithin(center, open, matchRadius(PACK_RADIUS_M, dwellMs, accuracyM), MatchSource.PACK, visitCounts)?.let { return it }
        return null
    }

    /**
     * What an unnamed visit shows: coordinates rounded to 4 decimals (~11 m), never the full
     * fix precision. The day view keeps its "Somewhere" string beside this.
     */
    fun displayFallback(lat: Double, lng: Double): String =
        String.format(Locale.US, "%.4f, %.4f", lat, lng)

    private data class Cand(val ref: String, val label: String, val at: LatLng)

    private fun bestWithin(center: LatLng, cands: List<Cand>, radiusM: Double, source: MatchSource, visitCounts: Map<String, Int>): VisitMatch? {
        val inRange = cands.mapIndexedNotNull { i, c ->
            if (c.label.isBlank()) return@mapIndexedNotNull null
            val d = center.distanceTo(c.at)
            if (d > radiusM) null else Triple(i, c, d)
        }
        if (inRange.isEmpty()) return null
        val nearest = inRange.minOf { it.third }
        val win = inRange.filter { it.third - nearest <= TIE_M }
            .sortedWith(compareByDescending<Triple<Int, Cand, Double>> { visitCounts[it.second.ref] ?: 0 }.thenBy { it.third }.thenBy { it.first })
            .first()
        return VisitMatch(win.second.ref, win.second.label, source, win.third, radiusM, confidence(source, win.third, radiusM))
    }

    /**
     * Visit clusters across days ("same place"): visit centers within
     * [CLUSTER_RADIUS_M] of each other belong to one cluster, computed at query time
     * from the stored visits, with no extra stored state. Pure JVM, offline only.
     */
    const val CLUSTER_RADIUS_M = 100.0

    /** Google Timeline Places buckets, in the order the Places tab shows them. */
    enum class PlaceCategory { SHOPPING, FOOD_DRINK, HOTELS, CULTURE, ATTRACTIONS, SPORTS, OTHER }

    /** One place across days: every stored visit near its center, most visited first. */
    data class VisitCluster(
        val center: LatLng,
        val visits: List<StoredVisit>,
        val label: String?,
        val placeRef: String?,
        val lastVisitMs: Long,
        val firstVisitMs: Long,
    ) {
        val visitCount: Int get() = visits.size
    }

    /** Clusters with their place count, for one Places category card. */
    data class PlaceGroup(val category: PlaceCategory, val clusters: List<VisitCluster>)

    /** Clusters sharing one locality, for one Cities section (null = locality unknown). */
    data class LocalityGroup(val name: String?, val clusters: List<VisitCluster>)

    /**
     * Groups [visits] (deleted rows already filtered out by the caller) into clusters:
     * oldest first, each visit joins the nearest cluster within [CLUSTER_RADIUS_M]
     * or starts one. A cluster label is the most common effective label (a rename wins
     * over a detected name per visit, so it wins here too); ties go to the latest
     * visit. Result ranks by visit count, ties by latest visit.
     */
    fun clusterVisits(visits: List<StoredVisit>): List<VisitCluster> {
        val open = ArrayList<MutableList<StoredVisit>>()
        val centers = ArrayList<LatLng>()
        for (v in visits.sortedBy { it.effectiveStartMs() }) {
            val at = LatLng(v.lat, v.lng)
            var best = -1
            var bestD = Double.MAX_VALUE
            for (i in open.indices) {
                val d = at.distanceTo(centers[i])
                if (d <= CLUSTER_RADIUS_M && d < bestD) {
                    best = i
                    bestD = d
                }
            }
            if (best < 0) {
                open += mutableListOf(v)
                centers += at
            } else {
                open[best] += v
                val n = open[best].size
                val c = centers[best]
                centers[best] = LatLng(c.lat + (at.lat - c.lat) / n, c.lng + (at.lng - c.lng) / n)
            }
        }
        return open.mapIndexed { i, vs ->
            val byLabel = vs.groupBy { it.effectiveLabel() }
            val topN = byLabel.values.map { it.size }.maxOrNull() ?: 0
            val label = byLabel.entries.filter { it.value.size == topN }
                .maxByOrNull { e -> e.value.maxOf { it.effectiveStartMs() } }?.key
            val byRef = vs.mapNotNull { it.placeRef }.groupingBy { it }.eachCount()
            val refTop = byRef.values.maxOrNull() ?: 0
            val ref = byRef.entries.filter { it.value == refTop }
                .maxByOrNull { e -> vs.filter { it.placeRef == e.key }.maxOf { it.effectiveStartMs() } }?.key
            VisitCluster(
                centers[i], vs.sortedBy { it.effectiveStartMs() }, label, ref,
                vs.maxOf { it.effectiveEndMs() }, vs.minOf { it.effectiveStartMs() },
            )
        }.sortedWith(compareByDescending<VisitCluster> { it.visitCount }.thenByDescending { it.lastVisitMs })
    }

    /**
     * Folds a free-text place category or name into a Google Places bucket, first hit
     * wins in bucket order (hotels, food and drink, culture, sports, shopping,
     * attractions). Single words match whole words only, so "parking" never reads as
     * a park; multi-word phrases match by containment. Blank text is [OTHER].
     */
    fun categoryOf(category: String?, label: String?): PlaceCategory {
        val text = listOfNotNull(category, label).joinToString(" ").lowercase()
        if (text.isBlank()) return PlaceCategory.OTHER
        val words = text.split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }.toSet()
        fun any(vararg keys: String) = keys.any { k -> if (' ' in k) text.contains(k) else k in words }
        if (any("bed and breakfast", "guest house", "hotel", "hotels", "motel", "hostel", "hostels", "inn", "inns", "lodge", "lodges", "resort", "resorts", "ryokan", "chalet", "homestay", "airbnb", "accommodation", "lodging", "lodgings")) return PlaceCategory.HOTELS
        if (any("coffee shop", "fast food", "ice cream", "food truck", "food court", "tea house", "bubble tea", "breakfast spot", "brunch spot", "restaurant", "restaurants", "cafe", "cafes", "coffee", "bar", "bars", "pub", "pubs", "diner", "diners", "bakery", "bakeries", "pizzeria", "pizza", "burger", "burgers", "food", "drink", "drinks", "tea", "breakfast", "brunch", "lunch", "dinner", "kitchen", "grill", "grills", "bistro", "brewery", "breweries", "brewpub", "eatery", "cafeteria", "canteen", "noodle", "noodles", "ramen", "curry", "sushi", "taco", "tacos", "steak", "steakhouse", "seafood", "buffet", "buffets", "dessert", "desserts", "donut", "donuts", "doughnut", "sandwich", "sandwiches", "boba", "smoothie", "smoothies", "salad", "salads", "deli", "delicatessen", "patisserie", "taqueria", "trattoria", "gastropub", "taproom", "cake", "cakes", "pastry", "pastries", "chocolate", "gelato", "bagel", "bagels", "burrito", "burritos", "kebab", "kebabs", "falafel", "shawarma", "pasta", "barbecue", "bbq", "juice", "cocktail", "cocktails", "margarita", "sake")) return PlaceCategory.FOOD_DRINK
        if (any("art gallery", "history museum", "concert hall", "movie theater", "movie theatre", "place of worship", "museum", "museums", "gallery", "galleries", "theater", "theaters", "theatre", "theatres", "cinema", "cinemas", "concert", "concerts", "opera", "library", "libraries", "church", "churches", "temple", "temples", "mosque", "mosques", "cathedral", "cathedrals", "shrine", "shrines", "chapel", "chapels", "monastery", "monasteries", "monument", "monuments", "memorial", "memorials", "historic", "historical", "history", "heritage", "art", "arts", "culture", "cultural", "music", "musical", "dance", "exhibition", "exhibitions", "planetarium", "landmark", "landmarks", "palace", "palaces", "castle", "castles", "ruin", "ruins", "abbey", "basilica", "synagogue", "pagoda", "amphitheater", "amphitheatre", "auditorium", "symphony", "philharmonic", "ballet", "archive", "archives", "worship")) return PlaceCategory.CULTURE
        if (any("laser tag", "mini golf", "disc golf", "driving range", "rock climbing", "ice rink", "roller rink", "tennis court", "basketball court", "gym", "gyms", "fitness", "sport", "sports", "sporting", "stadium", "stadiums", "arena", "arenas", "football", "soccer", "basketball", "baseball", "tennis", "golf", "swimming", "swim", "pool", "yoga", "pilates", "crossfit", "boxing", "martial", "karate", "judo", "rugby", "cricket", "hockey", "volleyball", "bowling", "skate", "skating", "ski", "skiing", "snowboard", "surf", "surfing", "kayak", "canoe", "rowing", "sailing", "climb", "climbing", "archery", "racing", "racetrack", "speedway", "karting", "paintball", "trampoline", "gymnastics", "workout", "athletic", "athletics", "field", "fields", "court", "courts", "track", "tracks", "rink", "rinks", "coliseum", "gymnasium", "dojo", "squash", "badminton", "pickleball", "futsal", "scuba")) return PlaceCategory.SPORTS
        if (any("shopping mall", "grocery store", "department store", "convenience store", "liquor store", "sporting goods", "shop", "shops", "shopping", "mall", "malls", "market", "markets", "supermarket", "supermarkets", "hypermarket", "grocery", "groceries", "store", "stores", "retail", "outlet", "outlets", "boutique", "boutiques", "bazaar", "pharmacy", "pharmacies", "drugstore", "bookstore", "books", "clothing", "clothes", "apparel", "shoes", "footwear", "jewelry", "gift", "gifts", "toy", "toys", "electronics", "furniture", "hardware", "florist", "liquor", "convenience", "minimart", "kiosk", "stationery")) return PlaceCategory.SHOPPING
        if (any("theme park", "national park", "state park", "water park", "hot spring", "hot springs", "ghost town", "scenic overlook", "botanical garden", "attraction", "attractions", "park", "parks", "garden", "gardens", "zoo", "zoos", "amusement", "carnival", "fair", "fairs", "festival", "festivals", "circus", "casino", "casinos", "viewpoint", "tower", "towers", "bridge", "bridges", "waterfall", "waterfalls", "lake", "lakes", "beach", "beaches", "mountain", "mountains", "trail", "trails", "hike", "hiking", "tour", "tours", "observatory", "aquarium", "aquariums", "arboretum", "botanical", "boardwalk", "pier", "plaza", "fountain", "fountains", "overlook", "scenic", "cave", "caves", "gorge", "canyon", "lagoon", "island", "lighthouse", "dam", "fort", "forts")) return PlaceCategory.ATTRACTIONS
        return PlaceCategory.OTHER
    }

    /**
     * Buckets [clusters] into Places cards: an explicit [categories] entry (placeRef
     * to category text, from saved or pack rows where the caller has one) wins, else
     * the cluster label is folded. Buckets keep Google order with Other last;
     * empty buckets are dropped. Clusters inside rank by visit count.
     */
    fun groupByCategory(clusters: List<VisitCluster>, categories: Map<String, String?> = emptyMap()): List<PlaceGroup> {
        val order = listOf(
            PlaceCategory.SHOPPING, PlaceCategory.FOOD_DRINK, PlaceCategory.HOTELS,
            PlaceCategory.CULTURE, PlaceCategory.ATTRACTIONS, PlaceCategory.SPORTS,
            PlaceCategory.OTHER,
        )
        val buckets = LinkedHashMap<PlaceCategory, ArrayList<VisitCluster>>()
        for (c in clusters) {
            val cat = categoryOf(c.placeRef?.let { categories[it] }, c.label)
            buckets.getOrPut(cat) { ArrayList() } += c
        }
        return order.mapNotNull { cat ->
            buckets[cat]?.let { PlaceGroup(cat, it.sortedWith(compareByDescending<VisitCluster> { it.visitCount }.thenByDescending { it.lastVisitMs })) }
        }
    }

    /**
     * Buckets [clusters] into Cities sections by [localityOf] (downloaded region
     * data where the caller has it; null means the city is not known on the phone).
     * Named sections rank by latest visit; the unnamed tail keeps recency order.
     */
    fun groupByLocality(clusters: List<VisitCluster>, localityOf: (LatLng) -> String? = { null }): List<LocalityGroup> {
        val buckets = LinkedHashMap<String?, ArrayList<VisitCluster>>()
        for (c in clusters.sortedByDescending { it.lastVisitMs }) {
            buckets.getOrPut(localityOf(c.center)) { ArrayList() } += c
        }
        val named = buckets.entries.filter { it.key != null }
            .sortedByDescending { e -> e.value.maxOf { it.lastVisitMs } }
            .map { LocalityGroup(it.key, it.value) }
        val tail = buckets[null]?.let { listOf(LocalityGroup(null, it)) }.orEmpty()
        return named + tail
    }

    /**
     * Past-visit counts by place id for the matcher tie-break:
     * equidistant candidates break toward the id with more timeline visits.
     */
    fun visitCounts(clusters: List<VisitCluster>): Map<String, Int> {
        val out = LinkedHashMap<String, Int>()
        for (c in clusters) for (v in c.visits) {
            val ref = v.placeRef ?: continue
            out[ref] = (out[ref] ?: 0) + 1
        }
        return out
    }
}
