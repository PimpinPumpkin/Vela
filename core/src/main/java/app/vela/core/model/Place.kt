package app.vela.core.model

import kotlinx.serialization.Serializable

/**
 * A point of interest. Fields are nullable because no single source fills all
 * of them — Overture/OSM give the geometry + category, the scraped detail page
 * adds rating/hours/phone. Vela merges whatever it can get.
 */
@Serializable
data class Place(
    val id: String,
    val name: String,
    val location: LatLng,
    val category: String? = null,
    val address: String? = null,
    val rating: Double? = null,
    val reviewCount: Int? = null,
    val priceLevel: Int? = null,   // 0..4, Google-style ($ to $$$$)
    val priceText: String? = null, // Google's own label, e.g. "$1–10" / "$$"
    // The place data carries its accessibility attributes right in the search response (the one
    // attribute family Google ships per-result keyless), so results can be FILTERED on it.
    val wheelchairAccessible: Boolean = false,
    // Gas stations only: Google's live fuel price, e.g. "$5.34/Regular" — shown on the result
    // marker, the list row and the place sheet. Null for every other kind of place.
    val fuelPrice: String? = null,
    /** When the station last reported [fuelPrice], unix seconds. Set for UK prices only
     *  (Fuel Finder, SPEC 5.8); Google's US prices carry no time. */
    val fuelPriceAt: Long? = null,
    /** Google's language-independent place type from the search reply ("SearchResult.TYPE_GAS_STATION"),
     *  null for places from other sources. */
    val placeType: String? = null,
    /** The place's country as Google gives it in the search reply ("GB", "FR"), null elsewhere. */
    val countryCode: String? = null,
    val phone: String? = null,
    val website: String? = null,
    val actionLabel: String? = null,  // Google's action button text ("Book online", "Reserve a table", "Order online")
    val actionUrl: String? = null,    // the link that button opens
    /** Booking and ordering buttons with a page of their own (SPEC 5.9): Reserve, Order, Book a room, Tickets. */
    val actions: List<PlaceAction> = emptyList(),
    val openNow: Boolean? = null,
    val statusText: String? = null, // Google's own status, e.g. "Open · Closes 9 PM"
    val permanentlyClosed: Boolean = false, // dead POI — still searchable, hidden from the map
    val temporarilyClosed: Boolean = false, // owner-set temporary closure — STAYS on the map, but the UI
                                            // banners it and suppresses the (now-misleading) weekly hours,
                                            // Google-style ("resilient when the owner updates the notice")

    val hours: List<String> = emptyList(),
    /** Extra hours sets beside the weekly hours: a hospital's emergency room, a holiday week. */
    val specialHours: List<SpecialHoursRow> = emptyList(),
    /** A web page with the menu, from Apple Maps, Bing or DuckDuckGo. */
    val menuUrl: String? = null,
    /** Field name to the source that filled it ("Apple Maps", "Bing") because Google left it empty
     *  (SPEC 5.9). A field not listed came from Google or the place's own data. */
    val fallbackSources: Map<String, String> = emptyMap(),
    // In-store departments with their OWN schedules (a grocery store's pharmacy, fuel
    // station, liquor counter, delivery/pickup windows) — Google's [118] list. Names have
    // the redundant store prefix stripped ("Safeway Pharmacy" → "Pharmacy").
    val departments: List<Department> = emptyList(),
    // The owner's personal note on a place imported from a Google Maps shared list
    // ("this restaurant's fish is better than its chicken") — shown on the sheet.
    val savedNote: String? = null,
    /** A custom map's marker color (ARGB) and the layer it sits on (issue #669). */
    val pinColor: Long? = null,
    /** A custom map marker's own icon image (issue #669), drawn in place of Vela's pin. */
    val pinIconUrl: String? = null,
    val mapLayer: String? = null,
    val photoUrls: List<String> = emptyList(),
    // "Posted" label per gallery photo ("May 2026"), index-aligned with [photoUrls].
    // Empty for the search-response preview; the WebView gallery fills it in (the dates
    // live in the gallery RPC, not the search response). Read by the full-screen viewer.
    val photoDates: List<String?> = emptyList(),
    /** Rating distribution as [5-star, 4-star, 3-star, 2-star, 1-star] counts, when known: from the
     *  search reply (`ratingHistogram`), or read in passing by the photo walk and the reviews page. */
    val ratingHistogram: List<Int>? = null,
    // Gallery category per photo ("Menu" / "Food & drink" / "Vibe" / "By owner" / null = All),
    // index-aligned with [photoUrls]. Filled by the WebView gallery scrape; drives the gallery's
    // category filter chips.
    val photoCategories: List<String?> = emptyList(),
    val featuredReview: String? = null, // Google's single highlighted review snippet
    // Google's OWN Street View pick for this place, straight from the search response's thumbnail
    // URL (`streetviewpixels-pa…/thumbnail?panoid=…&yaw=…`): the exact pano AND camera yaw the
    // Google app opens. When present, in-app Street View uses these verbatim instead of the
    // nearest-pano + facing heuristics (which mis-pick on set-back geocodes: alley panos, offset yaw).
    val svPanoId: String? = null,
    val svYawDeg: Double? = null,
    val featureId: String? = null,      // Google feature id "0x..:0x.." → reviews RPC
    val placeId: String? = null,        // "ChIJ..." place id (for deep links)
    val about: List<AboutSection> = emptyList(),
    /** The business's own posts ("From the owner" updates), newest first. */
    val updates: List<PlaceUpdate> = emptyList(),
    val editorialSummary: String? = null,   // Google's one-line description ("Classic burger chain serving…")
    val ownerDescription: String? = null,   // "From the owner" — the business's own longer blurb
    val popularTimes: PopularTimes? = null, // Google's "popular times" histogram
    val similarPlaces: List<SimilarPlace> = emptyList(), // "People also search for"
    val distanceMeters: Double? = null, // filled when searched relative to a point
    /** Seconds a stop here adds to the trip, set on an along-route result once the open router
     *  has priced it ([app.vela.core.data.AlongRouteDetour]). Null on every other place. */
    val detourSeconds: Int? = null,
    /** A bike-share station's live counts (SPEC 8, Bike-share stations). Never saved: a count
     *  read back from a saved place would be stale, and the stored format stays as it was. */
    @kotlinx.serialization.Transient
    val bikeShare: BikeShareStatus? = null,
    /** Where the address a dropped point was looked up to stands, when that is off the point
     *  (the house the address lookup matched). The arrival's side is read from it when the
     *  point itself is on the road (`NavEngine.withArrivalSide`). Never saved. */
    @kotlinx.serialization.Transient
    val addressAt: LatLng? = null,
    /** An open search hit's OpenStreetMap kind as Photon gives it (`app.vela.core.search.OpenFarName`).
     *  Null for places from other sources. Never saved. */
    @kotlinx.serialization.Transient
    val osmKind: OsmKind? = null,
    /** Google lists the place with no address and no country, and a phone number or a website: a
     *  business that hides its address and serves an area. The point Google gives it is a stand-in
     *  (one sat 600 km out at sea), and Google's own page shows no pin and no Directions. Such a
     *  place has no distance, no pin and no Directions here either. Never saved. */
    @kotlinx.serialization.Transient
    val locationHidden: Boolean = false,
)

/** One extra hours set of a place: [label] ("Emergency room", "Special hours") and [lines], one per day. */
@Serializable
data class SpecialHoursRow(val label: String, val lines: List<String>) {
    /** The one text every line shares ("Open 24 hours"), or null when the days differ, there are fewer
     *  than seven (a dated holiday keeps its dates) or the text is blank. */
    val uniformText: String?
        get() = if (lines.size < 7) null
        else lines.map { it.substringAfter(": ", it).trim() }.distinct().singleOrNull()?.takeIf { it.isNotEmpty() }
}

/** A booking or ordering button: [kind] as in [app.vela.core.placedata.PartnerKinds], [label] its full
 *  text, [shortLabel] the one on a pill ("Reserve"). */
@Serializable
data class PlaceAction(
    val kind: Int,
    val label: String,
    val shortLabel: String? = null,
    val url: String,
    /** The partner behind it by name ("OpenTable"), when known. */
    val provider: String? = null,
    /** The partner's own page, when [url] is Google's. */
    val directUrl: String? = null,
)

/** A review site's own average and count for a place. */
data class ProviderTotal(val provider: String, val rating: Double?, val count: Int?)

/** A Photon hit's main OpenStreetMap tag, [key]=[value] (`place=city`, `boundary=administrative`,
 *  `shop=supermarket`), Photon's own [type] for it (`city`, `state`, `house`, `street`), and the
 *  box Photon gives for an area ([extent]; null for a point). */
data class OsmKind(val key: String?, val value: String?, val type: String?, val extent: LatLngBounds? = null)

/** A bike-share station's counts as the service gave them at [atMs] (wall clock, ms). [docks] is
 *  null when the feed gives no free-dock count. */
data class BikeShareStatus(
    val bikes: Int,
    val docks: Int?,
    val renting: Boolean,
    val returning: Boolean,
    val atMs: Long,
)

/** A "People also search for" entry — a related place, enough to show a card and open it. */
@Serializable
data class SimilarPlace(
    val name: String,
    val location: LatLng,
    val rating: Double? = null,
    val featureId: String? = null,
)

/** One gallery photo: its FIFE image [url], a human "posted" label ("May 2026") when known,
 *  and the gallery-tab [category] it was scraped under ("Menu" / "Food & drink" / "Vibe" /
 *  "By owner"; null = uncategorized/All). The contributor's *name* isn't in the keyless
 *  gallery (only a date + source), so there's no author field here. */
@Serializable
data class Photo(val url: String, val postedText: String? = null, val category: String? = null)

/** Google's "popular times": a typical-busyness histogram per day of the week. */
@Serializable
data class PopularTimes(val days: List<DayBusyness>)

/** The rich fields the keyless/list search trims out, fetched lazily through the
 *  hidden WebView (see app `WebPopularTimesFetcher`): popular times plus the
 *  editorial one-liner and the owner's "From the owner" blurb. */
@Serializable
data class PlaceDetails(
    val popularTimes: PopularTimes? = null,
    val editorialSummary: String? = null,
    val ownerDescription: String? = null,
    // Backfill fields. The address→business snap (a suite/multi-tenant address) returns a
    // lightweight *summary* node that omits the review count, the full weekly hours, the
    // address, etc. The focused name+address re-fetch (this same WebView call) carries the
    // FULL node, so lift these off too and merge into any field the summary left blank.
    val rating: Double? = null,
    val reviewCount: Int? = null,
    /** As [Place.ratingHistogram], from the focused search reply. */
    val ratingHistogram: List<Int>? = null,
    val hours: List<String> = emptyList(),
    val address: String? = null,
    val phone: String? = null,
    val website: String? = null,
    val statusText: String? = null,
    val openNow: Boolean? = null,
    val priceText: String? = null,
    val priceLevel: Int? = null,
    val about: List<AboutSection> = emptyList(),
    /** The business's own posts ("From the owner" updates), newest first. */
    val updates: List<PlaceUpdate> = emptyList(),
    val featuredReview: String? = null,
    /** The Street View the place's own search reply names (pano id, heading), when the first
     *  reply had none: the thumbnail above the card reads it (`Place.svPanoId`). */
    val svPanoId: String? = null,
    val svYawDeg: Double? = null,
    /** The place's category and a closure Google marked: a map label's first reply may lack both. */
    val category: String? = null,
    val temporarilyClosed: Boolean = false,
    /** An address's reply: the businesses Google lists "At this place" on it
     *  (`AddressBusinesses.fromReply`). Empty for a business. */
    val atThisPlace: List<Place> = emptyList(),
) {
    val isEmpty: Boolean get() = popularTimes == null && editorialSummary == null && ownerDescription == null &&
        rating == null && reviewCount == null && ratingHistogram == null && hours.isEmpty() && address == null && phone == null &&
        website == null && statusText == null && openNow == null && priceText == null && priceLevel == null &&
        about.isEmpty() && featuredReview == null && updates.isEmpty() && svPanoId == null &&
        category == null && !temporarilyClosed && atThisPlace.isEmpty()
}

/** One business post: its text, when it was posted, an optional link and photo. */
@Serializable
data class PlaceUpdate(
    val text: String,
    val postedEpochSec: Long? = null,
    val url: String? = null,
    val linkLabel: String? = null,
    val imageUrl: String? = null,
)

/** One in-store department's schedule: [hours] shaped like [Place.hours] (7 day strings
 *  starting today), [statusText] Google's own line ("Closed · Opens 9 AM Thu"),
 *  [openNow] parsed from that text (null when it is ambiguous). */
/** A Google Maps shared list pulled through the keyless getlist RPC (issue #1):
 *  the list's [title]/[description]/[author] plus its [places], each carrying the
 *  owner's personal note in [Place.savedNote]. */
data class ImportedList(
    val title: String,
    val description: String? = null,
    val author: String? = null,
    val places: List<Place> = emptyList(),
    /** A My Maps custom map's lines and areas (issue #669); empty for a shared list. */
    val shapes: List<MapShape> = emptyList(),
    /** What it was imported from (the custom map's id, the list's link), so saving the same
     *  import again finds its list and another one with the same title does not. */
    val sourceId: String? = null,
)

@Serializable
data class Department(
    val name: String,
    val hours: List<String> = emptyList(),
    val statusText: String? = null,
    val openNow: Boolean? = null,
)

/** One day: [dayOfWeek] is 1=Mon … 7=Sun; [hours] are the open-hour buckets. */
@Serializable
data class DayBusyness(val dayOfWeek: Int, val hours: List<HourBusyness>)

/** [hour] is 0..23; [occupancy] is the typical busyness 0..100. */
@Serializable
data class HourBusyness(val hour: Int, val occupancy: Int)

/** One section of Google's "About" panel, e.g. title="Service options",
 *  items=["Outdoor seating","Takeout","Dine-in"]. */
@Serializable
data class AboutSection(
    val title: String,
    val items: List<String>,
    /** The same items with whether the place offers each. Empty when the source lists only what it offers. */
    val entries: List<AboutItem> = emptyList(),
)

/** One feature of a place and whether it is offered ("Delivery", false). */
@Serializable
data class AboutItem(val label: String, val offered: Boolean = true)

/** A single user review. [rating] is 1..5; [text] is null for rating-only reviews;
 *  [photos] are user-attached photo URLs (thumbnail-sized), empty when none. */
@Serializable
data class Review(
    val author: String,
    val authorPhoto: String?,
    val rating: Int,
    val relativeTime: String?,
    val text: String?,
    val photos: List<String> = emptyList(),
)

data class SearchResult(
    val query: String,
    val places: List<Place>,
    /** Google answered with ONE focused place (empty results list) rather than a list. */
    val focusedSingle: Boolean = false,
    /** The focused reply carried no related block at all: the stripped answer of a new Google
     *  session's first seconds, worth asking again when its other locations are looked up. */
    val strippedFocus: Boolean = false,
    /** That focused place, before the related branches were added and the list ranked. */
    val focus: Place? = null,
    /** The query as Google read it, when that is not what was typed ("nepture oyster" read as
     *  "neptune oyster"). Google's site searches it again when the reply holds no place. */
    val corrected: String? = null,
    /** The list keeps Google's order (a name, `SearchKind.keepsGoogleOrder`); false when it is
     *  ranked nearest first, or not Google's. */
    val nameOrder: Boolean = false,
    /** Places whose location Google hides ([Place.locationHidden]). They are kept out of [places],
     *  so nothing that takes a result as a pin, a destination or a stop gets one; the search list
     *  shows them after the rest. */
    val unlocated: List<Place> = emptyList(),
)

private val STREET_LINE = Regex("""^\d+[A-Za-z]?\s+\S""")

/** Whether [address]'s first part carries a number: "314 F St, Davis" does, "Davis, CA 95616" not. */
internal fun hasStreetLine(address: String): Boolean = address.substringBefore(',').any { it.isDigit() }

private val HOUSE_NUMBER = Regex("""^\d+[A-Za-z]?$|^\d+[-/]\d+[A-Za-z]?$""")
private val ORDINAL = Regex("""^\d+(st|nd|rd|th)$""", RegexOption.IGNORE_CASE)

/** The last part of a US or Canadian address: a two-letter state or province code, then the
 *  ZIP or postal code when there is one ("CA", "CA 95616", "ON M5V 2T6"). */
private val COUNTRY_TAILS = setOf("usa", "us", "united states", "canada")

private val NA_REGION = Regex("""^[A-Z]{2}( \d{5}(-\d{4})?| [A-Z]\d[A-Z] ?\d[A-Z]\d)?$""")

/**
 * Whether [address]'s first part has a house number: a plain number among its words ("1004 24th
 * St", "Hauptstraße 5", "12-14 King St"), never an ordinal ("24th St", "1st Ave"). In a US or
 * Canadian address (its last part [NA_REGION]) the house number starts the street line, so a
 * number later in it is the road's ("Highway 9, Davis, CA", "California 113, Davis, CA": Google's
 * suggestions name a place on a state route that way). A numbered street is not an address: the
 * street the on-device index gives when it knows no house there ("East 8th Street, Davis, CA") has
 * digits and no number.
 */
fun hasHouseNumber(address: String?): Boolean {
    val parts = address?.split(',')?.map { it.trim() }.orEmpty()
        .let { if (it.size > 2 && it.last().lowercase() in COUNTRY_TAILS) it.dropLast(1) else it }
    val words = parts.firstOrNull().orEmpty().split(' ', '\t', '#').filter { it.isNotEmpty() }
    fun house(w: String) = HOUSE_NUMBER.matches(w) && !ORDINAL.matches(w)
    return if (parts.size > 1 && NA_REGION.matches(parts.last())) words.firstOrNull()?.let(::house) == true
    else words.any(::house)
}

/**
 * The address a place picked from a contact shows: the one saved in the contact, on one line,
 * which is the person's own and full. A contact that holds only a street line takes the town from
 * [geocoded] (the geocoder's answer for it), and one with no address the geocoder's. The geocoder
 * gave a house only its town and ZIP, so it used to be all the sheet showed.
 */
fun contactAddressLine(saved: String, geocoded: String?): String? {
    val own = saved.lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString(", ").replace(Regex("""\s+"""), " ").trim()
    val g = geocoded?.trim()?.ifBlank { null }
    return when {
        own.isEmpty() -> g
        own.contains(',') || g == null -> own
        hasHouseNumber(g) -> g
        g.contains(own, ignoreCase = true) -> g
        else -> "$own, $g"
    }
}

/**
 * The address to show and copy. A place found by its typed address is NAMED by the street line
 * ("1451 W Covell Blvd") and its address field holds only the rest ("Davis, CA 95616"), so the
 * address row read, and copied, as a town and a ZIP code. When the name is a street line that the
 * address does not already start with, the two are joined. A listing keeps its own address when
 * that has a street line; a house Google files under a category does not, and is joined too.
 */
fun Place.fullAddress(): String? {
    val a = address?.trim()?.ifBlank { null } ?: return null
    val n = name.trim()
    if (id.startsWith("shape:") || !STREET_LINE.containsMatchIn(n)) return a
    if ((category != null || rating != null) && hasStreetLine(a)) return a
    val house = n.substringBefore(' ')
    if (a.startsWith(house, ignoreCase = true) || a.contains(n, ignoreCase = true)) return a
    return "$n, $a"
}
