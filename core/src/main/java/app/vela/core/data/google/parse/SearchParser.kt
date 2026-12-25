package app.vela.core.data.google.parse

import app.vela.core.config.Calibration
import app.vela.core.data.CalibrationNeededException
import app.vela.core.data.google.arr
import app.vela.core.data.google.at
import app.vela.core.data.google.dbl
import app.vela.core.data.google.int
import app.vela.core.data.google.str
import app.vela.core.model.AboutSection
import app.vela.core.model.DayBusyness
import app.vela.core.model.Department
import app.vela.core.model.HourBusyness
import app.vela.core.model.LatLng
import app.vela.core.model.isAreaOrAddress
import app.vela.core.model.Place
import app.vela.core.model.PopularTimes
import app.vela.core.model.SearchResult
import app.vela.core.model.SimilarPlace
import app.vela.core.util.PlaceNames
import app.vela.core.model.distanceTo
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull

/**
 * Parses the `/search?tbm=map` response.
 *
 * The positional field-index paths are no longer hard-coded — they come from
 * [Calibration.paths] (remotely updatable, phase 2), defaulting to
 * [Calibration.DEFAULT_PATHS]. Paths are relative to a result *entry* (whose
 * place node is `[1]`), except `results`/`single` which are relative to the root.
 * Schema first calibrated 2026-06-15; `[64]` results, name `[1][11]`, full
 * address `[1][39]`, coords `[1][9][2/3]`, etc. (see DEFAULT_PATHS).
 */
object SearchParser {

    fun parse(
        query: String,
        root: JsonElement,
        near: LatLng? = null,
        paths: Map<String, List<Int>> = Calibration.DEFAULT_PATHS,
        /** Sort nearest first ([NEAREST]). Off keeps Google's order and still measures distances. */
        rank: Boolean = true,
    ): SearchResult {
        // A fundamentally wrong envelope (consent wall, error page) is a real
        // calibration problem; an otherwise-valid response with no matches is just
        // "no results" and must NOT be reported as a calibration error.
        if (root !is JsonArray) throw CalibrationNeededException("search: response not a JSON array")
        val corrected = root.atPath(pathOf(paths, "echo")).str()?.trim()
            ?.takeIf { it.isNotEmpty() && PlaceNames.normalized(it) != PlaceNames.normalized(query) }
        val entries: List<JsonElement> =
            root.atPath(pathOf(paths, "results")).arr()?.takeIf { it.isNotEmpty() }
                ?: atThisPlaceEntries(root, paths) // an address → the business AT it
                ?: singleResultEntry(root, paths)
                ?: findResultsArray(root, paths)
                ?: return SearchResult(query, emptyList(), corrected = corrected)

        val focused = root.atPath(pathOf(paths, "results")).arr().isNullOrEmpty()
        // A business that hides its address has a stand-in point: it is set aside (unlocated).
        val (unlocated, places) = entries.mapNotNull { entry -> toPlace(entry, near, paths) }.partition { it.locationHidden }
        runCatching { PlaceZoneParser.learn(root, entries, paths) } // each place's own time zone (PlaceZones)
        // "People also search for" is a sibling of a FOCUSED result (root [2][11][0]) — absent
        // from multi-result lists. When present, attach it to the primary (first) place so its
        // sheet can show the related-places row.
        val similar = runCatching { parseSimilarPlaces(root, paths) }.getOrDefault(emptyList())
        val withSimilar0 = if (similar.isNotEmpty() && places.isNotEmpty())
            places.mapIndexed { i, p -> if (i == 0) p.copy(similarPlaces = similar) else p } else places
        // A chain's other branches (discussion #656): for a business name Google answers with ONE
        // focused place even from a city-wide view (the signed-out web does the same), and the other
        // branches sit in its "People also search for" row under their own names ("Khao Peeyo",
        // "Khao peeyo Restaurant & Banquet Hall"). Those whose name carries the whole query join the
        // results; the rest stay in the row.
        // An area or an address (Place.isAreaOrAddress) has no branches, and Google's site shows it
        // alone ("paris" opens the city, without bakeries named for it).
        val also = if (focused && places.size == 1 && !places[0].isAreaOrAddress())
            root.atPath(pathOf(paths, "alsoSearched")).arr()?.mapNotNull { e -> if (e is JsonArray) toPlace(e, near, paths)?.takeUnless { it.locationHidden } else null }.orEmpty()
        else emptyList()
        val withSimilar = if (also.isNotEmpty()) withSimilar0 + otherBranches(query, also, places[0]) else withSimilar0
        // Order nearest-first, BUT within the same ~120 m (a shopping center / one address) rank by
        // prominence (review count) so the MAIN store beats its florist/pharmacy departments sitting at the
        // same spot. Distance still wins across genuinely different locations. (Was pure distance, which let
        // a nearby low-review department outrank the big store it's a part of — the "Safeway Floral" bug.)
        // ONLY when a bias point exists: with near==null every place lands in the same null-distance
        // bucket and the whole list would re-sort by review count — but callers without a bias point
        // (PopularTimesParser's focused name+address lookup) rely on Google's RESPONSE ORDER, where the
        // FIRST entry is the focused result; re-ranking grafted a busier neighbor's data onto it.
        val ranked = if (near == null || !rank) withSimilar else withSimilar.sortedWith(NEAREST)
        val stripped = focused && places.size == 1 && root.at(0, 1, 0, 14, 99).arr() == null
        return SearchResult(query, ranked, strippedFocus = stripped, focusedSingle = focused && places.size == 1,
            focus = places.firstOrNull().takeIf { focused && places.size == 1 }, corrected = corrected, unlocated = unlocated)
    }

    /** Nearest first in 120 m buckets, more reviews first within a bucket, then exact distance.
     *  Reads [Place.distanceMeters]; a place without one sorts last. */
    private val NEAREST = compareBy<Place>(
        { it.distanceMeters?.let { d -> (d / 120.0).toLong() } ?: Long.MAX_VALUE },
        { -(it.reviewCount ?: 0) },
        { it.distanceMeters ?: Double.MAX_VALUE },
    )

    /** [places] with their distance measured from [from], ordered by [NEAREST]. The branch list
     *  merges pages ranked from different points, so it is measured again from one. */
    fun rankNearest(places: List<Place>, from: LatLng): List<Place> =
        places.map { it.copy(distanceMeters = from.distanceTo(it.location)) }.sortedWith(NEAREST)

    /** Where a name search asks for the other branches of the place Google focused. The focus
     *  itself when it is inside the searched window (half of [spanMeters], at least half of
     *  [branchSpanMeters], around [anchor]); otherwise [anchor], so a focus Google picked far
     *  away does not move the whole list there. */
    fun branchCenter(focus: LatLng, anchor: LatLng, spanMeters: Double?, branchSpanMeters: Double): LatLng {
        return if (anchor.distanceTo(focus) <= searchReach(spanMeters, branchSpanMeters)) focus else anchor
    }

    /** Whether [rows] hold a branch of [focus] near [anchor]: a place with exactly its name, more
     *  than 50 m from it and within [reachM] of [anchor]. A second entry for a landmark under the
     *  same name ("Golden Gate Bridge") is far from the user too, and is no such branch. */
    fun hasBranchNear(focus: Place, rows: List<Place>, anchor: LatLng, reachM: Double): Boolean =
        rows.any { nameKey(it.name) == nameKey(focus.name) && it.location.distanceTo(focus.location) > 50.0 && it.location.distanceTo(anchor) <= reachM }

    /** How far from the user (or the view) a search reaches: half its window, at least half of [branchSpanMeters]. */
    fun searchReach(spanMeters: Double?, branchSpanMeters: Double): Double = maxOf((spanMeters ?: branchSpanMeters) / 2, branchSpanMeters / 2)

    /** [rows] with [focus] first: the row that is it (its feature id, or its name within 50 m). */
    fun focusFirst(focus: Place, rows: List<Place>): List<Place> {
        val i = rows.indexOfFirst { (focus.featureId != null && it.featureId == focus.featureId) || (nameKey(it.name) == nameKey(focus.name) && it.location.distanceTo(focus.location) < 50.0) }
        return if (i <= 0) rows else listOf(rows[i]) + rows.filterIndexed { j, _ -> j != i }
    }

    /** [places] ordered by [NEAREST], from the distances they already carry. */
    fun rankByDistance(places: List<Place>): List<Place> = places.sortedWith(NEAREST)

    private fun nameKey(t: String) = t.lowercase().filter { it.isLetterOrDigit() }

    internal fun otherBranches(query: String, also: List<Place>, focus: Place): List<Place> =
        also.filter { p ->
            isBranch(query, focus, p) && (p.featureId == null || p.featureId != focus.featureId) &&
                p.location.distanceTo(focus.location) > 30.0
        }

    /** Another branch of the business [focus] a name search for [query] focused: its name
     *  carries the query ("Khao peeyo Restaurant & Banquet Hall" for "khao peeyo"), the query
     *  carries its name ("Mikuni" for "mikuni japanese restaurant"), or it is the focus's name. */
    fun isBranch(query: String, focus: Place, p: Place): Boolean {
        val q = nameKey(query).takeIf { it.length >= 3 } ?: return false
        val n = nameKey(p.name)
        if (n.isEmpty()) return false
        return n.contains(q) || (n.length >= 4 && q.contains(n)) || n == nameKey(focus.name)
    }

    /** One entry per branch: two with the same name within 50 m are one place (the related block
     *  and the "near me" list name a branch under different feature ids); the copy with an address
     *  is kept. */
    fun mergeBranches(places: List<Place>): List<Place> {
        val out = mutableListOf<Place>()
        for (p in places) {
            val i = out.indexOfFirst { nameKey(it.name) == nameKey(p.name) && it.location.distanceTo(p.location) < 50.0 }
            if (i < 0) out += p
            else if (out[i].address.isNullOrBlank() && !p.address.isNullOrBlank()) out[i] = p
        }
        return out
    }

    /** A specific/far address resolves to a *single* geocoded result rather than
     *  the `[64]` POI list — its place node sits at `single` (`[0][1][0][14]`, same
     *  internal schema as a list entry's `[1]`). Wrap it as `[null, node]` so
     *  [toPlace], which reads `entry[1]`, parses it unchanged. */
    private fun singleResultEntry(root: JsonElement, paths: Map<String, List<Int>>): List<JsonElement>? {
        val node = root.atPath(pathOf(paths, "single")) ?: return null
        // Validate through the CALIBRATED name path, not a hard-coded [11], so a remote
        // paths.name recalibration reaches this gate too (wrap as [null, node] first — the
        // entry-relative name path resolves node.at(11) by default).
        val entry = JsonArray(listOf(JsonNull, node))
        if (entry.atPath(pathOf(paths, "name")).str() == null) return null
        return listOf(entry)
    }

    /** Searching a bare ADDRESS that is a business ("1020 Olive Dr" → In-N-Out): Google
     *  lists the business(es) at that address under the geocoded node, at `atThisPlace`
     *  (`[0][1][0][14][68]`). We snap to them instead of showing the bare address — each
     *  entry's place node is at `[i][0]`, wrapped as `[null, node]` so [toPlace] (which
     *  reads `[1]`) parses it unchanged. Empty/absent → fall through to the address. */
    private fun atThisPlaceEntries(root: JsonElement, paths: Map<String, List<Int>>): List<JsonElement>? {
        val list = root.atPath(pathOf(paths, "atThisPlace")).arr() ?: return null
        val entries = list.mapNotNull { e ->
            val node = e.at(0) ?: return@mapNotNull null
            val entry = JsonArray(listOf(JsonNull, node))
            if (entry.atPath(pathOf(paths, "name")).str() == null) return@mapNotNull null // calibrated name path, not [11]
            entry
        }
        return entries.ifEmpty { null }
    }

    /** What Google lists "At this place" on an address it answered: the address's own node
     *  ([address], at `single`) and every business at it ([places], Google's order). `atThisPlace`
     *  holds lists of place nodes (`[68][0][j]`, 11 at the fixture address), of which a search
     *  snaps to the first ([atThisPlaceEntries]). */
    data class AtThisPlace(val address: Place?, val places: List<Place>)

    /** [AtThisPlace] of [root], or null when the reply lists no business at an address. A listed
     *  node has no address and no country, and its point is the address's: it is never set aside
     *  as a business hiding its address ([locationHidden]). */
    fun atThisPlace(root: JsonElement, paths: Map<String, List<Int>> = Calibration.DEFAULT_PATHS): AtThisPlace? {
        val list = root.atPath(pathOf(paths, "atThisPlace")).arr() ?: return null
        val places = list.flatMap { item -> (item as? JsonArray).orEmpty() }
            .mapNotNull { node -> toPlace(JsonArray(listOf(JsonNull, node)), null, paths)?.copy(locationHidden = false) }
            .distinctBy { it.featureId ?: it.id }
        if (places.isEmpty()) return null
        val address = root.atPath(pathOf(paths, "single"))?.let { toPlace(JsonArray(listOf(JsonNull, it)), null, paths) }
        return AtThisPlace(address, places)
    }

    /**
     * A business that hides its address: no address, no country ([region], `[243]`) and a phone
     * number or a website. Google gives it a stand-in point (one sat 600 km out at sea) and its own
     * page shows no pin and no Directions. An ocean has no address and no country either, but no
     * phone or website; a lake or a peak has a country. The `unlocatedPlaces` dial at 0 keeps the
     * point as if it were real.
     */
    internal fun locationHidden(address: String?, region: String?, phone: String?, website: String?): Boolean =
        address.isNullOrBlank() && region.isNullOrBlank() && (!phone.isNullOrBlank() || !website.isNullOrBlank()) &&
            app.vela.core.config.CalibrationStore.latest.tune("unlocatedPlaces", 1.0) >= 0.5

    /** The review counts by stars at `ratingHistogram` (1-star first) in [Place.ratingHistogram]'s
     *  order, 5-star first. Null unless there are five counts and one is above 0. */
    internal fun histogramOf(e: JsonElement?): List<Int>? {
        val a = e as? JsonArray ?: return null
        if (a.size != 5) return null
        val counts = a.map { c -> c.int()?.takeIf { it >= 0 } ?: return null }
        return counts.takeIf { it.sum() > 0 }?.reversed()
    }

    private fun placeTypeOf(e: JsonElement?): String? = e.str()?.takeIf { it.startsWith("SearchResult.TYPE_") && it.length <= 64 }

    /** The fuel price at [88][0], for a gas station only. Other places put other text there: a
     *  vacation rental its guest count ("Sleeps 6"), a UK station a fuel label. With no type in
     *  the reply the text needs a currency sign. A digit and 24 letters at most either way. */
    internal fun fuelPriceOf(text: String?, placeType: String?): String? {
        val t = text?.trim()?.takeIf { it.any(Char::isDigit) && it.length <= 24 } ?: return null
        return when (placeType) {
            null -> t.takeIf { s -> s.any { Character.getType(it) == Character.CURRENCY_SYMBOL.toInt() } }
            app.vela.core.data.FuelGb.GAS_STATION_TYPE -> t
            else -> null
        }
    }

    private fun toPlace(entry: JsonElement, near: LatLng?, paths: Map<String, List<Int>>): Place? {
        fun field(key: String): JsonElement? = entry.atPath(pathOf(paths, key))
        val name = field("name").str() ?: return null
        val lat = field("lat").dbl() ?: return null
        val lng = field("lng").dbl() ?: return null
        val loc = LatLng(lat, lng)
        // ONE status string feeds BOTH the open/closed boolean AND the displayed text (they used to
        // read in OPPOSITE orders, so the color could contradict the words - audit 2026-07-06).
        // [203] FIRST, and hours must come from the SAME block as the status (live probe 2026-07-08,
        // the "Safeway closes soon at 10 PM but the hours say 5 AM-1 AM" report): [203] is the MAIN
        // entity's schedule while [118] carries a DEPARTMENT'S sub-schedule (a Safeway's [118] read
        // "9 AM-5 PM" - the pharmacy - while its [203] read "6 AM-12 AM", the store; Google's own UI
        // shows the [203] pair). We used to take status from [118] and hours from [203], which
        // mismatched on every department store.
        val rich = field("statusRich").str()
        val s118 = field("status118").str()
        val statusStr = rich ?: s118 ?: field("openStatus").str()
        val sv = svThumb(entry)
        // The full address with city, state and ZIP as one line; else the component array joined
        // (without any component that is just the business name); else the street line. Some
        // places' address starts with the business name ("Safeway, 1451 W Covell Blvd"), which the
        // sheet already shows on its own line, so that prefix is stripped.
        val address = (field("address").str()
            ?: field("addressComponents").arr()?.mapNotNull { it.str() }
                ?.filterNot { it.equals(name, ignoreCase = true) }?.joinToString(", ")?.ifBlank { null }
            ?: field("addressComponents").at(0).str())
            ?.let { addr -> stripNamePrefix(addr, name) }
        val phone = field("phone").str()
        val website = field("website").str()
        val hidden = locationHidden(address, field("region").str(), phone, website)
        return Place(
            id = "g:" + name.hashCode() + ":" + (lat * 1e4).toInt(),
            name = name,
            location = loc,
            category = field("category").str(),
            address = address,
            rating = field("rating").dbl(),
            reviewCount = field("reviewCount").int(),
            ratingHistogram = histogramOf(field("ratingHistogram")),
            priceText = field("priceText").str(),
            // Google's search response carries price as a dollar *range* ("$10–20" at
            // [1][4][2]), not the classic 1–4 level, so derive a comparable 1–4 from the
            // label (its lower bound, or the count of '$' for the "$$" symbol style) — the
            // price filter has nothing to compare against otherwise.
            priceLevel = priceLevelOf(field("priceText").str()),
            // Gas stations carry a live fuel price ("$5.34/Regular") ([fuelPriceOf]).
            fuelPrice = fuelPriceOf(field("fuelPrice").str(), placeTypeOf(field("placeType"))),
            // The reply's own type and country (SPEC 5.8): the same in every app language, so a
            // UK gas station is found as one whatever its category reads.
            placeType = placeTypeOf(field("placeType")),
            countryCode = field("countryCode").str()?.takeIf { it.length == 2 && it.all(Char::isLetter) }?.uppercase(),
            website = website,
            // Action link (Book/Reserve/Order) — only when there's a real http(s) URL, so a
            // shape change can never render a button that opens garbage.
            menu = parseMenu(entry, paths),
            menuHighlights = parseMenuHighlights(entry, paths),
            actionUrl = field("actionUrl").str()?.takeIf { it.startsWith("http", ignoreCase = true) },
            actions = parseActions(entry, paths),
            actionLabel = field("actionLabel").str()?.trim()?.ifBlank { null }?.takeIf { it.length <= 30 },
            phone = phone,
            // Open/closed comes from the STATUS TEXT, matched against the request language's
            // keyword table (parseOpenNow) — the same string the user sees, so the color can
            // never contradict the words. The numeric "status codes" pinned 2026-07-03
            // ([1,203,1,4,1,0,1]/[1,203,1,8,1,0,1], 6=open/5=closed/13=soon) were DISPROVEN by a
            // live EN capture 2026-07-04: closed pharmacies carried 6 ("open") and an
            // Open-24-hours business carried 13/4 ("closed") — they're span/style markers, not
            // open/closed, and the French pin agreeing was a coincidence. Text is authoritative.
            openNow = parseOpenNow(statusStr),
            statusText = statusStr,
            // Dead POI: the `[23]==1` flag is the reliable signal (Caffé Italia has no
            // status text at all, so the text check alone missed it); keep the text
            // check as a belt-and-suspenders for places that DO spell it out.
            permanentlyClosed = field("closedFlag").int() == 1 || isPermanentlyClosed(
                field("status118").str(), field("statusRich").str(), field("openStatus").str(),
            ),
            // Owner-set TEMPORARY closure: when an owner marks the
            // business temporarily closed, Google replaces the status text with "Temporarily closed"
            // (localized) — surface it first-class so the UI can banner it and suppress the now-
            // misleading weekly hours, instead of quietly relying on the red status color alone.
            // Most temporary closures send no status text: Google drops the [203] hours block and
            // offers "Reopen this place" in the edit menu instead (issue #930).
            temporarilyClosed = hasReopenAction(field("editMenu")) || isTemporarilyClosed(
                field("status118").str(), field("statusRich").str(), field("openStatus").str(),
            ),
            // Coherent pairing: when the displayed status came from [118] (no [203] status), take
            // the hours from [118] first too - status and table then describe the same schedule.
            hours = parseHours(entry, paths, prefer118 = rich == null && s118 != null),
            departments = parseDepartments(entry, paths, name),
            photoUrls = parsePhotos(entry, paths),
            featuredReview = field("featuredReview").str()
                ?.trim()?.trim('"', '“', '”')?.ifBlank { null },
            svPanoId = sv?.first,
            svYawDeg = sv?.second,
            featureId = field("featureId").str(),  // "0x..:0x.." → reviews RPC
            placeId = field("placeId").str(),      // "ChIJ.." → deep links
            about = parseAbout(entry, paths),
            updates = parseUpdates(entry, paths),
            // Keyed on the LANGUAGE-NEUTRAL attribute id (the display strings arrive localized
            // via hl=, so they can't drive a filter). The search response ships only the
            // accessibility attribute family per result; the rest of the About attributes come
            // with the per-place details, which is why this is the one attribute filter.
            wheelchairAccessible = entry.atPath(pathOf(paths, "about")).arr()?.any { g ->
                g.at(2).arr()?.any { a ->
                    a.at(0).str()?.endsWith("wheelchair_accessible_entrance") == true
                } == true
            } == true,
            editorialSummary = field("editorialSummary").str()?.trim()?.ifBlank { null },
            ownerDescription = field("ownerDescription").str()?.trim()?.ifBlank { null },
            popularTimes = parsePopularTimes(entry, paths),
            distanceMeters = if (hidden) null else near?.distanceTo(loc),
            locationHidden = hidden,
        )
    }

    private val SV_THUMB = Regex(
        "streetviewpixels-pa\\.googleapis\\.com/v1/thumbnail\\?panoid=([A-Za-z0-9_-]{20,25})[^\"\\\\]*?yaw=([0-9.]+)",
    )

    /** Google's OWN Street View pick for a result: the thumbnail URL in the entry carries the exact
     *  `panoid` and camera `yaw` the Google app opens ("copy Google" - the nearest-pano heuristics
     *  mis-pick on set-back geocodes). Matched by REGEX over the serialized entry, not a pb index:
     *  the URL is a distinctive constant, so this survives shape drift that would break a path. */
    internal fun svThumb(entry: JsonElement): Pair<String, Double?>? {
        val m = SV_THUMB.find(entry.toString()) ?: return null
        return m.groupValues[1] to m.groupValues[2].toDoubleOrNull()
    }

    /** A 1–4 price level from Google's price label: its lower dollar bound, bucketed
     *  ("$1–10"→1, "$10–20"→2, "$20–30"→3, "$35+"→4), or the count of '$' for the
     *  symbol style ("$$"→2). Null when there's no price. Powers the price filter,
     *  since the response only ships a dollar *range*, never the classic 1–4 level. */
    internal fun priceLevelOf(text: String?): Int? {
        if (text.isNullOrBlank()) return null
        Regex("\\d+").find(text)?.value?.toIntOrNull()?.let { low ->
            return when {
                low < 10 -> 1
                low < 20 -> 2
                low < 35 -> 3
                else -> 4
            }
        }
        return text.count { it == '$' }.takeIf { it in 1..4 }
    }

    /** The listing's text menu, every menu's sections in order (see the "menus" path). An item
     *  with no name is skipped, and so is a section left empty. */
    internal fun parseMenu(entry: JsonElement, paths: Map<String, List<Int>>): List<app.vela.core.model.MenuSection> =
        entry.atPath(pathOf(paths, "menus")).arr()?.flatMap { menu ->
            menu.at(1).arr()?.mapNotNull { s ->
                val title = s.at(0, 0).str()?.trim()?.ifBlank { null } ?: return@mapNotNull null
                val items = s.at(1, 0).arr()?.mapNotNull { it ->
                    val name = it.at(0, 0).str()?.trim()?.ifBlank { null } ?: return@mapNotNull null
                    app.vela.core.model.MenuItem(
                        name = name,
                        description = it.at(0, 1).str()?.trim()?.ifBlank { null },
                        price = it.at(1, 0).str()?.trim()?.ifBlank { null },
                    )
                }.orEmpty()
                if (items.isEmpty()) null else app.vela.core.model.MenuSection(title, items)
            }.orEmpty()
        }.orEmpty()

    /** The dishes Google marks popular, each with its first photo. */
    internal fun parseMenuHighlights(entry: JsonElement, paths: Map<String, List<Int>>): List<app.vela.core.model.MenuHighlight> =
        entry.atPath(pathOf(paths, "menuHighlights")).arr()?.mapNotNull { d ->
            val name = d.at(4).str()?.trim()?.ifBlank { null } ?: return@mapNotNull null
            app.vela.core.model.MenuHighlight(name, d.at(6, 0, 6, 0).str()?.takeIf { it.contains("googleusercontent") })
        }.orEmpty()
    /** Every action button Google lists for the place (the "actions" path) with a label and a real
     *  http(s) link. The same kind and short label counts once. */
    internal fun parseActions(entry: JsonElement, paths: Map<String, List<Int>>): List<app.vela.core.model.PlaceAction> =
        entry.atPath(pathOf(paths, "actions")).arr()?.mapNotNull { a ->
            fun web(e: JsonElement?) = e.str()?.takeIf { it.startsWith("http", ignoreCase = true) }
            val label = a.at(5, 0).str()?.trim()?.ifBlank { null }?.takeIf { it.length <= 30 } ?: return@mapNotNull null
            val url = web(a.at(5, 1, 2, 0)) ?: return@mapNotNull null
            // The partners under the button, [2][k] = [[domain, _, [logo], name], [_, _, [url]]]: a named one
            // ("OpenTable") before the venue's own site, which can be listed first without a name.
            val rows = a.at(2).arr().orEmpty().filter { web(it.at(1, 2, 0)) != null }
            val partner = rows.firstOrNull { !it.at(0, 3).str().isNullOrBlank() } ?: rows.firstOrNull()
            app.vela.core.model.PlaceAction(
                kind = a.at(0).int() ?: 0,
                label = label,
                shortLabel = a.at(5, 10).str()?.trim()?.ifBlank { null }?.takeIf { it.length <= 20 },
                url = url,
                provider = partner?.at(0, 3).str()?.trim()?.ifBlank { null },
                directUrl = web(partner?.at(1, 2, 0)),
            )
        }.orEmpty().distinctBy { it.kind to (it.shortLabel ?: it.label) }.take(3)

    /** Popular-times histogram: `popularTimes` (`[1][84]`) → `[0]` is 7 days, each
     *  `[d][0]`=day-of-week (1=Mon…7=Sun), `[d][1]`=hourly `[hour, occupancy%, …]`.
     *
     *  The keyless OkHttp search **strips `[84]`** (bot-degraded, TLS-fingerprint),
     *  and a bare-name search returns a 20-result list trimmed of it too — so this
     *  stays null on a plain keyless response and the UI section just doesn't show.
     *  It's populated by fetching through a real Chromium WebView with a *specific*
     *  query (name + address), which comes back as the single focused result that
     *  keeps `[84]` (corrected 2026-06-19 — the earlier "login-gated" read was wrong;
     *  it's the same bot-degradation as photos/transit). See
     *  [app.vela.web.WebPopularTimesFetcher] and [PopularTimesParser]. */
    internal fun parsePopularTimes(entry: JsonElement, paths: Map<String, List<Int>>): PopularTimes? {
        val days = entry.atPath(pathOf(paths, "popularTimes")).at(0).arr() ?: return null
        val parsed = days.mapNotNull { d ->
            val dow = d.at(0).int() ?: return@mapNotNull null
            val hours = d.at(1).arr().orEmpty().mapNotNull { h ->
                val hour = h.at(0).int() ?: return@mapNotNull null
                val occ = h.at(1).int() ?: return@mapNotNull null
                HourBusyness(hour, occ)
            }
            if (hours.isEmpty()) null else DayBusyness(dow, hours)
        }
        return if (parsed.isEmpty()) null else PopularTimes(parsed)
    }

    /** "About" sections: `about` → a list, each with title `[s][1]` + items
     *  `[s][2][j][1]` (the leaf indices are stable, so kept in code). */
    private fun parseUpdates(entry: JsonElement, paths: Map<String, List<Int>>): List<app.vela.core.model.PlaceUpdate> =
        entry.atPath(pathOf(paths, "updates")).arr()?.mapNotNull { u ->
            val text = u.at(1, 0, 0, 0).str()?.trim()?.ifBlank { null } ?: return@mapNotNull null
            app.vela.core.model.PlaceUpdate(
                text = text,
                postedEpochSec = (u.at(2, 0) as? kotlinx.serialization.json.JsonPrimitive)?.content?.toLongOrNull(),
                url = u.at(4, 1).str()?.takeIf { it.startsWith("http") },
                linkLabel = u.at(4, 2).str(),
                imageUrl = u.at(5, 0, 0).str()?.takeIf { it.contains("googleusercontent") },
            )
        }?.sortedByDescending { it.postedEpochSec ?: 0 }?.take(10).orEmpty()

    private fun parseAbout(entry: JsonElement, paths: Map<String, List<Int>>): List<AboutSection> {
        val sections = entry.atPath(pathOf(paths, "about")).arr() ?: return emptyList()
        return sections.mapNotNull { s ->
            val title = s.at(1).str() ?: return@mapNotNull null
            val items = s.at(2).arr()?.mapNotNull { it.at(1).str()?.ifBlank { null } }.orEmpty()
            if (items.isEmpty()) null else AboutSection(title, items)
        }
    }

    /** Business photos. Google **gutted the keyless preview** (2026-06: the old ~10-photo
     *  `[105]` block is gone). An ordinary business now exposes a SINGLE hero photo at the
     *  calibrated `photos` block (`[1][72][0]`, URL leaf `[6][0]`) — and serves it
     *  **duplicated**, so we de-dup. Big/landmark places additionally carry a small
     *  "gallery preview" at `[1][204][0]` (URL leaf `[1][2][0][0]`); we fold those in where
     *  present. The full gallery (~30+) is **login-gated** now (see [PhotosParser]) — this is
     *  the most photos available keyless. De-dup by the re-sized URL so the hero never repeats. */
    private fun parsePhotos(entry: JsonElement, paths: Map<String, List<Int>>): List<String> {
        val urls = LinkedHashSet<String>()
        fun add(u: String?) {
            if (u != null && u.contains("googleusercontent"))
                urls += u.replace(Regex("=w\\d+-h\\d+.*$"), "=w500-h350")
        }
        entry.atPath(pathOf(paths, "photos")).arr()?.forEach { add(it.at(6, 0).str()) }
        entry.at(1, 204, 0).arr()?.forEach { add(it.at(1, 2, 0, 0).str()) }
        return urls.take(12)
    }

    /** Drop a leading business-name from a formatted address ("Safeway, 1451 W Covell Blvd" to "1451 ...").
     *  The sheet shows the name on its own line, so a name-prefixed address reads it twice. Strips ONLY
     *  when what follows the name is an explicit separator (","/"·"/dash) or goes straight to the street
     *  NUMBER — a bare space alone is NOT a boundary ("Safeway Plaza, …", "Boeing Access Rd" must survive),
     *  and an unexpected continuation char (apostrophe, exotic dot) leaves the address untouched rather
     *  than half-stripped. If stripping would empty the line, keep the original. */
    internal fun stripNamePrefix(addr: String, name: String): String {
        if (name.isBlank() || !addr.startsWith(name, ignoreCase = true)) return addr
        val rest = addr.substring(name.length)
        if (rest.isNotEmpty() && rest[0].isLetterOrDigit()) return addr // "Safeways Plaza" — not a boundary
        val afterSpaces = rest.trimStart(' ', ' ')
        // Require a real separator or the street number right after the name; anything else ("'s Fuel…",
        // "• …") means this isn't a plain name-prefix — don't touch it.
        if (afterSpaces.isNotEmpty() && !afterSpaces[0].isDigit() && afterSpaces[0] !in ",·–-") return addr
        return afterSpaces.trimStart(',', '·', '-', '–', ' ', ' ').ifBlank { addr }
    }

    /** "Permanently closed" (and the rarer "Permanently closed" rich-status variant)
     *  → a dead POI. Kept in search results but hidden from the map and labeled. */
    private fun isPermanentlyClosed(vararg status: String?): Boolean =
        status.any { it != null && it.contains("Permanently", ignoreCase = true) }

    /** Owner-set TEMPORARY closure, matched across the request languages' status wording
     *  ("Temporarily closed" / "Fermé temporairement" / "Vorübergehend geschlossen" …). CONTAINS,
     *  not startsWith — several languages put the closed word first ("Fermé temporairement").
     *  The words are distinctive enough that no `hl` gating is needed. Unlike permanent closure,
     *  a temp-closed place STAYS on the map — the UI banners it instead. */
    private val TEMP_CLOSED_WORDS = listOf(
        "Temporarily", "temporairement", "Vorübergehend", "temporalmente", "temporaneamente",
        "temporariamente", "Tijdelijk", "Временно", "Tymczasowo", "Tillfälligt", "Тимчасово", "זמנית", "temporar",
    )

    /** The edit menu's "Reopen this place" entry (kind `[6]` 3), which Google offers only on a
     *  place it has marked closed. The kind is the same in every `hl`. A permanently closed place
     *  may carry it too; the sheet lets the permanent flag win. */
    internal fun hasReopenAction(menu: JsonElement?): Boolean =
        menu.arr()?.any { it.at(6).int() == 3 } == true

    internal fun isTemporarilyClosed(vararg status: String?): Boolean =
        status.any { s -> s != null && TEMP_CLOSED_WORDS.any { s.contains(it, ignoreCase = true) } }

    /** Google's status strings begin with a small, stable set of words per UI language (`hl=`).
     *  CLOSED indicators per language — matched FIRST, because in several languages the closed
     *  form is a prefix-cousin of the open one and matching the open word first is exactly the
     *  bug that painted a closed Starbucks green:
     *    en "Opens 5 AM" vs "Open" · pt "Fechado" (closed) vs "Fecha às 19:00" (closes → open)
     *    nl "Opent om 09:00" (opens → closed) vs "Open" · fr "Ouvre à 07:00" (closed) vs "Ouvert". */
    private val CLOSED_WORDS = mapOf(
        "en" to listOf("Closed", "Opens", "Opening", "Temporarily", "Permanently"),
        "fr" to listOf("Fermé", "Ouvre", "Définitivement"),
        "de" to listOf("Geschlossen", "Öffnet", "Vorübergehend", "Dauerhaft"),
        "es" to listOf("Cerrado", "Abre"),
        "it" to listOf("Chiuso", "Apre"),
        "pt" to listOf("Fechado", "Abre"),
        "nl" to listOf("Gesloten", "Opent", "Tijdelijk", "Definitief"),
        "ru" to listOf("Закрыто", "Откроется", "Временно"),
        "pl" to listOf("Zamknięte", "Otwarcie", "Tymczasowo"),
        "sv" to listOf("Stängt", "Öppnar", "Tillfälligt"),
        "uk" to listOf("Зачинено", "Відчиниться", "Тимчасово"),
        "hu" to listOf("Zárva", "Nyitás", "Hamarosan zár", "Végleg bezárt", "Ideiglenesen zárva"),
        // ro, from the live page: "Închis" (also "Închis temporar", "Închis definitiv") and
        // "Deschide lun. la 09" (opens later, so closed now). "Închide curând" and "Închide la
        // 22:00" are the open side's: "Închis" and "Închide" differ in their last letter.
        "ro" to listOf("Închis", "Deschide", "Se deschide"),
        // Chinese carries BOTH scripts under one key: parseOpenNow is keyed by the bare language
        // ("zh"), and hl=zh-CN answers Simplified while hl=zh-TW answers Traditional.
        // 已打烊/已歇業 = closed; 即将开始营业/即將開始營業 and 尚未营业 = opens later (closed now);
        // 暂停营业/暫停營業 = temporarily closed; 永久停业/永久歇業 = permanently closed.
        "zh" to listOf("已打烊", "已歇業", "开始营业", "開始營業", "尚未营业", "尚未營業", "暂停营业", "暫停營業", "永久停业", "永久歇業", "休息中"),
        // 営業時間外 = outside opening hours; 営業開始 = opens (later); 臨時休業/閉業 = temp/permanent.
        "ja" to listOf("営業時間外", "営業開始", "臨時休業", "閉業", "休業"),
        // Hebrew: "סגור" (closed, also prefixes "סגור זמנית/לצמיתות"), "נפתח"/"ייפתח" (opens → closed now).
        // "המקום סגור" = "the place is closed": Google's Hebrew status strings PREFIX "המקום"
        // ("the place"), so the bare word never startsWith-matched and every Hebrew place showed
        // no open/closed color at all (live diag from an il user, 2026-07-19: openNow=null on
        // "המקום סגור · ייפתח ביום..."). Keyed "iw" (Locale.getDefault().language yields the
        // legacy code on Android) + "he" for parity.
        "iw" to listOf("סגור", "נפתח", "ייפתח", "המקום סגור"),
        "he" to listOf("סגור", "נפתח", "ייפתח", "המקום סגור"),
    )

    /** Languages [parseOpenNow] actually has a keyword table for. `GoogleMapsDataSource.localized()`
     *  gates its `hl=` rewrite on this — for a locale NOT covered here the scrape must stay `hl=en`,
     *  else the status text comes back in an unparseable language and openNow is always null (the UI
     *  then can't color it). Keyed off [CLOSED_WORDS] so the set can never drift from the tables. */
    internal val STATUS_LANGS: Set<String> get() = CLOSED_WORDS.keys

    /** OPEN indicators per language: the "open" word itself plus the closes-later forms
     *  ("Closes 9 PM" / "Ferme à 19:00" / "Closing soon" — closing LATER means open NOW). */
    private val OPEN_WORDS = mapOf(
        "en" to listOf("Open", "Closes", "Closing"),
        "fr" to listOf("Ouvert", "Ferme"),
        "de" to listOf("Geöffnet", "Schließt"),
        "es" to listOf("Abierto", "Cierra"),
        "it" to listOf("Aperto", "Chiude"),
        "pt" to listOf("Aberto", "Fecha"),
        "nl" to listOf("Geopend", "Open", "Sluit"),
        "ru" to listOf("Открыто", "Закроется", "Закрывается"),
        "pl" to listOf("Otwarte", "Zamknięcie"),
        "sv" to listOf("Öppet", "Stänger"),
        "uk" to listOf("Відчинено", "Зачиняється"),
        "hu" to listOf("Nyitva", "Zárás", "Hamarosan nyit"),
        "ro" to listOf("Deschis", "Închide", "Se închide"),
        // 营业中/營業中 = open now; 即将打烊/即將打烊 and 打烊时间/打烊時間 = closes later (open now).
        "zh" to listOf("营业中", "營業中", "打烊", "營業至", "营业至"),
        // 営業中 = open now; 営業終了時間/まもなく営業終了 = closes later (open now).
        "ja" to listOf("営業中", "営業終了", "まもなく営業終了"),
        // Hebrew: "פתוח" (open), "נסגר" (closes later → open now), plus the "המקום"-prefixed
        // form Google actually serves (see CLOSED_WORDS note).
        "iw" to listOf("פתוח", "נסגר", "המקום פתוח"),
        "he" to listOf("פתוח", "נסגר", "המקום פתוח"),
    )

    /** Live status text → open/closed, in the language the scrape requested (`hl=` follows
     *  [java.util.Locale.getDefault], same derivation as `GoogleMapsDataSource.localized()`).
     *  This is the AUTHORITATIVE open/closed signal: it reads the same words the user sees, so
     *  the status color can never contradict the display. (The numeric status-code path was
     *  removed 2026-07-04 — a live capture proved those ints aren't open/closed codes; see the
     *  call site.) CLOSED words are matched before OPEN words — order is load-bearing, see
     *  [CLOSED_WORDS]. Unknown language → the English table; no match → null (callers stay
     *  conservative — placeStatusColor only ever greens an affirmative signal). */
    // Remote overrides from the signed calibration bundle (Calibration.statusClosedWords/-OpenWords),
    // pushed by the app at adopt time. Null = compiled tables. Lets a wrong or missing keyword in
    // some language be fixed by a config edit instead of an app release.
    @Volatile var remoteClosedWords: Map<String, List<String>>? = null
    @Volatile var remoteOpenWords: Map<String, List<String>>? = null

    internal fun parseOpenNow(
        status: String?,
        lang: String = java.util.Locale.getDefault().language.lowercase(),
    ): Boolean? {
        val s = status?.trim()?.ifBlank { null } ?: return null
        val closedTable = remoteClosedWords ?: CLOSED_WORDS
        val openTable = remoteOpenWords ?: OPEN_WORDS
        val closed = closedTable[lang] ?: closedTable["en"] ?: CLOSED_WORDS.getValue("en")
        val open = openTable[lang] ?: openTable["en"] ?: OPEN_WORDS.getValue("en")
        return when {
            closed.any { s.startsWith(it) } -> false
            open.any { s.startsWith(it) } -> true
            else -> null
        }
    }

    /** Weekly hours — `hours203` (the main entity's schedule) first, falling back to `hours118`
     *  (a department's sub-schedule, e.g. the pharmacy inside a grocery store); [prefer118] flips
     *  the order when the displayed STATUS came from [118], so the table matches the status. Both
     *  are a 7-entry array starting today; each day = name `[0]` + text `[3][0][0]`
     *  (leaf indices stable). */
    private fun parseHours(entry: JsonElement, paths: Map<String, List<Int>>, prefer118: Boolean = false): List<String> {
        val h203 = { readHours(entry.atPath(pathOf(paths, "hours203"))) }
        val h118 = { readHours(entry.atPath(pathOf(paths, "hours118"))) }
        return if (prefer118) h118().ifEmpty(h203) else h203().ifEmpty(h118)
    }

    /** Named in-store departments — the whole `[118]` list ("Safeway Pharmacy", "Delivery",
     *  "Pickup"), each with its own weekly hours and status. Same leaf shape as the legacy
     *  first-entry paths: name `[0]`, hours `[3][0]` ([readHours]), status `[3][1][4][0]`.
     *  The redundant store prefix is stripped from names ("Safeway Pharmacy" → "Pharmacy");
     *  service windows like "Delivery" pass through as-is. Best-effort: a nameless or
     *  schedule-less entry is skipped, never a parse error. */
    internal fun parseDepartments(entry: JsonElement, paths: Map<String, List<Int>>, storeName: String): List<Department> {
        val list = entry.atPath(pathOf(paths, "departments")).arr() ?: return emptyList()
        return list.mapNotNull { dep ->
            val raw = dep.at(0).str()?.trim()?.ifBlank { null } ?: return@mapNotNull null
            val name = if (raw.startsWith(storeName, ignoreCase = true) && raw.length > storeName.length) {
                raw.substring(storeName.length).trim().ifBlank { raw }
            } else raw
            val hours = readHours(dep.at(3, 0))
            val status = dep.at(3, 1, 4, 0).str()?.trim()?.ifBlank { null }
            if (hours.isEmpty() && status == null) return@mapNotNull null
            Department(name = name, hours = hours, statusText = status, openNow = parseOpenNow(status))
        }
    }

    /** "People also search for": the root-level similar-places list (`similar` = `[2][11][0]`,
     *  present when a search focuses on one result). Each entry is
     *  `[featureId, name, [[_,_,lat,lng], …, rating@6]]`. Best-effort; skips malformed rows. */
    internal fun parseSimilarPlaces(root: JsonElement, paths: Map<String, List<Int>>): List<SimilarPlace> {
        val list = root.atPath(pathOf(paths, "similar")).arr() ?: return emptyList()
        return list.mapNotNull { e ->
            val name = e.at(1).str()?.ifBlank { null } ?: return@mapNotNull null
            val lat = e.at(2, 0, 2).dbl() ?: return@mapNotNull null
            val lng = e.at(2, 0, 3).dbl() ?: return@mapNotNull null
            SimilarPlace(name, LatLng(lat, lng), e.at(2, 6).dbl(), e.at(0).str())
        }
    }

    internal fun readHours(days: JsonElement?): List<String> {
        val arr = days.arr() ?: return emptyList()
        return arr.mapNotNull { day ->
            val name = day.at(0).str() ?: return@mapNotNull null
            // day[3] = ALL of the date's ranges, each `[text, [[openH],[closeH]]]`; join them — we used to read
            // only the first, so a split-shift day ("9 AM–12 PM, 1–5 PM") showed just the morning. Google bakes
            // HOLIDAY hours straight into day[3] (Jul 4 → "Closed"), and day[6][1] carries the label
            // ("4th of July") — surface it after a " · " (OpeningHours strips it before parsing the times).
            val hrs = day.at(3).arr()?.mapNotNull { it.at(0).str()?.ifBlank { null } }
                ?.joinToString(", ")?.ifBlank { null } ?: return@mapNotNull null
            val note = day.at(6, 1).str()?.ifBlank { null }?.let { dedupeHolidayLabel(it) }?.ifBlank { null }
            if (note != null) "$name: $hrs · $note" else "$name: $hrs"
        }
    }

    /** Google sometimes ships a holiday label with itself repeated ("Thanksgiving/Thanksgiving",
     *  a live listing returned the label repeated). Collapse slash/middot-separated repeats that are
     *  identical case/space-insensitively; distinct multi-labels pass through untouched. */
    fun dedupeHolidayLabel(note: String): String {
        val parts = note.split('/', '·', '•', '|').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size >= 2 && parts.all { it.equals(parts[0], ignoreCase = true) }) return parts[0]
        return note.trim()
    }

    /** Fallback: the largest array whose first entry has a name + coordinate. */
    private fun findResultsArray(root: JsonElement, paths: Map<String, List<Int>>): JsonArray? {
        if (root !is JsonArray) return null
        val namePath = pathOf(paths, "name") // entry-relative; validity gate follows a paths.name recalibration
        return root.filterIsInstance<JsonArray>()
            .filter { it.size >= 1 && it.firstOrNull().atPath(namePath).str() != null }
            .maxByOrNull { it.size }
    }

    private fun pathOf(paths: Map<String, List<Int>>, key: String): List<Int>? =
        paths[key] ?: Calibration.DEFAULT_PATHS[key]

    private fun JsonElement?.atPath(path: List<Int>?): JsonElement? =
        if (path == null) null else this.at(*path.toIntArray())
}
