package app.vela.core.placedata

import app.vela.core.model.Place
import app.vela.core.model.PlaceAction
import app.vela.core.model.PlaceDetails
import app.vela.core.model.SpecialHoursRow
import app.vela.core.util.OpeningHours
import app.vela.core.util.PlaceZones

/** Whether the app may ask the other sources about a place at all. */
object FallbackGate {
    /**
     * Never offline, never under Low data ([lowData] = `LowDataMode`),
     * and only for a listing: a dropped pin ("pin:" id) or a bare address has no business to match. A place
     * with a name and any listing sign (category, rating, review count, a Google feature or place id) passes.
     * It is NOT tied to "Use Vela without Google": no-Google mode is what these two hosts are for.
     */
    fun allowed(offline: Boolean, lowData: Boolean, place: Place): Boolean =
        !offline && !lowData && place.name.isNotBlank() && !place.id.startsWith("pin:") && !isArea(place) &&
            (!place.category.isNullOrBlank() || place.rating != null || place.reviewCount != null ||
                !place.featureId.isNullOrBlank() || !place.placeId.isNullOrBlank())

    private val AREA_KINDS = setOf(
        "neighborhood", "neighbourhood", "suburb", "quarter", "sublocality", "locality", "city", "town", "village", "hamlet",
        "municipality", "county", "region", "state", "province", "country", "continent", "island", "lake", "bay", "sea", "ocean",
    )

    /** A district, a town or a country has no business to match: its name finds a market or a shop called that. */
    fun isArea(place: Place): Boolean =
        place.hours.isEmpty() && place.phone.isNullOrBlank() && isAreaKind(place.category)

    fun isAreaKind(kind: String?): Boolean = kind?.trim()?.lowercase() in AREA_KINDS
}

/**
 * Puts a [FallbackDetails] onto a [Place] without ever overruling Google. Each field the fallback filled is
 * named in [Place.fallbackSources] with its source label, so [apply] can refresh it and [reclaim] can hand it
 * back when Google's own value arrives later. Pure, so the order of the two answers does not matter.
 */
object PlaceFallbackMerge {
    private const val SPECIAL_AHEAD_SEC = 7 * 86_400L

    /** Marks a rating the place opened with from a list row: a later fallback answer never replaces it, so the row and the header show one figure from one source. */
    internal const val ROW_RATING = "ratingHeld"

    /** [row] (a list row about to open as the place) with its other-source rating held; a row with no such rating, or one already held, is returned as it is. */
    fun holdRowRating(row: Place): Place {
        val src = row.fallbackSources
        val label = src["rating"]
        return if (row.rating == null || label == null || ROW_RATING in src) row else row.copy(fallbackSources = src + (ROW_RATING to label))
    }
    private val TABLE_PROBE: java.time.LocalDateTime = java.time.LocalDateTime.of(2001, 1, 1, 12, 0) // any instant: only whether the table parses matters

    /**
     * Fills what [sel] lacks: category, address, phone, website, status line, the editorial line (Bing's
     * description), a star rating with its count, and the weekly hours when Google gave under two lines (a
     * stripped reply). A field Google (or the place's own data) holds stays. The extra hours rows (a child
     * place such as the emergency room, a holiday week now or within a week of [nowSec]) are always taken,
     * since Google's parse carries none. A closure flag applies only while Google shows no status and no hours.
     * With [withMedia] (Google is off, so no Google gallery will come) the photo links fill an empty gallery too.
     * With [withPills] (Google is off; defaults to [withMedia]) the partner links make the Reserve, Order, Book and Tickets pills.
     */
    fun apply(sel: Place, fb: FallbackDetails, nowSec: Long, withMedia: Boolean = false, withPills: Boolean = withMedia): Place {
        if (fb.isEmpty) return sel
        val src = sel.fallbackSources.toMutableMap()
        var p = sel
        // Google's own status, hours and open flag, judged before any fill so a fill cannot hide them.
        val googleStatus = !sel.statusText.isNullOrBlank() && "statusText" !in sel.fallbackSources
        val googleHours = (sel.hours.isNotEmpty() && "hours" !in sel.fallbackSources) || sel.openNow != null
        // Google's week starts today and the sheet reads the first line as today's; these sources give Monday first.
        val today = (PlaceZones.zoneFor(sel)?.localDateTime(nowSec * 1000L) ?: java.time.LocalDateTime.ofInstant(java.time.Instant.ofEpochSecond(nowSec), java.time.ZoneId.systemDefault())).dayOfWeek.value - 1
        fun <T> fill(key: String, blank: Boolean, s: Sourced<T>?, held: Boolean = false, set: Place.(T) -> Place) {
            if (s == null || !(blank || (key in src && !held))) return
            p = p.set(s.value); src[key] = s.source.label
        }
        fill("category", p.category.isNullOrBlank(), fb.category) { copy(category = it) }
        fill("address", p.address.isNullOrBlank(), fb.address) { copy(address = it) }
        fill("phone", p.phone.isNullOrBlank(), fb.phone) { copy(phone = it) }
        fill("website", p.website.isNullOrBlank(), fb.website) { copy(website = it) }
        fill("hours", p.hours.size < 2, fb.hours?.takeIf { it.value.size >= 2 }) { copy(hours = todayFirst(it, today)) }
        // Bing's ready-made status is judged on Bing's clock and worded in its own format ("opens at 3 p.m."): with a week of hours that reads, the
        // sheet computes the status from that table in the place's zone instead, so the two never disagree. Bing's text stands only without a table.
        val tableReads = p.hours.size >= 2 && OpeningHours.statusAt(p.hours, TABLE_PROBE) != null
        if (tableReads && "statusText" in src) { p = p.copy(statusText = null); src.remove("statusText") }
        fill("statusText", p.statusText.isNullOrBlank() && !tableReads, fb.statusText) { copy(statusText = it) }
        fill("editorialSummary", p.editorialSummary.isNullOrBlank(), fb.description) { copy(editorialSummary = it) }
        fill("rating", p.rating == null, fb.rating?.takeIf { it.value.isStars }, held = ROW_RATING in src) {
            copy(rating = it.value, reviewCount = it.count ?: reviewCount.takeIf { "rating" !in src })
        }
        fill("photoUrls", p.photoUrls.isEmpty(), fb.photoUrls.takeIf { withMedia }) {
            // Apple's categories and dates (when it gave them) travel with its links, so the Photos tab can offer its chips.
            copy(photoUrls = it, photoDates = fb.photoDates.takeIf { d -> d.size == it.size } ?: emptyList(), photoCategories = fb.photoCategories.takeIf { c -> c.size == it.size } ?: emptyList())
        }
        // Apple's price range fills only a blank header price: a Google value, or one the result row carried, stays.
        fill("priceText", p.priceText.isNullOrBlank(), fb.price) { copy(priceText = it.first, priceLevel = it.second ?: priceLevel) }
        fill("menuUrl", p.menuUrl.isNullOrBlank(), fb.menuUrl) { copy(menuUrl = it) }
        fb.partners?.let {
            // With Google off (withPills, which follows no-Google alone, not the Load photos switch) its partner links stand in for the buttons Google would list; the source is kept so a late Google list replaces them.
            val before = p.actions
            p = withPartners(p, it.value, create = withPills)
            if (withPills && p.actions != before) src["actions"] = it.source.label
        }
        p = withAbout(p, fb, src)
        val rows = specialRows(fb, nowSec)
        fill("specialHours", p.specialHours.isEmpty(), rows.takeIf { it.isNotEmpty() }?.let { Sourced(it, specialSource(fb)) }) {
            copy(specialHours = it)
        }
        val closedBy = fb.permanentlyClosedBy ?: fb.temporarilyClosedBy
        if (closedBy != null && !googleStatus && !googleHours && ("closure" in src || (!p.permanentlyClosed && !p.temporarilyClosed))) {
            p = if (fb.permanentlyClosedBy != null) p.copy(permanentlyClosed = true, temporarilyClosed = false)
            else p.copy(permanentlyClosed = false, temporarilyClosed = true)
            src["closure"] = closedBy.label
        }
        return if (src == sel.fallbackSources && p == sel) sel else p.copy(fallbackSources = src)
    }

    /**
     * Fills the About groups from the other sources when Google's own carry no group besides Accessibility (or the groups
     * showing are ones filled earlier). Google's Accessibility group stays; running it again changes nothing.
     */
    internal fun withAbout(p: Place, fb: FallbackDetails, src: MutableMap<String, String>): Place {
        if (fb.features.isEmpty()) return p
        if ("about" !in src && AboutFromSources.hasFullGroups(p.about)) return p
        val built = AboutFromSources.build(fb.features)
        val ours = built.sections.filterNot { AboutFromSources.isAccessibility(it.title) }
        if (ours.isEmpty()) return p
        val access = p.about.filter { AboutFromSources.isAccessibility(it.title) }
            .ifEmpty { built.sections.filter { AboutFromSources.isAccessibility(it.title) } }
        src["about"] = AboutFromSources.sourceLine(built.sources)
        return p.copy(about = AboutFromSources.ordered(ours + access))
    }

    /**
     * Names the partner behind Google's Reserve and Order buttons and keeps its own page ([PlaceAction.provider], [PlaceAction.directUrl]).
     * A button Google itself lists gets this and keeps Google's link; a partner creates a button of a kind Google lists none of only with [create]
     * (Google is off, so none will come): Reserve a table, Order online, Book a room, Tickets, in [PartnerKinds.ALL] order. A place with the older
     * single action link gets none (Google leaves out the button on purpose there, on a gas station for one), and with Google on [create] is false.
     * Running it again changes nothing.
     */
    internal fun withPartners(p: Place, links: List<PartnerLink>, create: Boolean = false): Place {
        var acts = p.actions
        for (l in links) {
            val name = PartnerNames.of(l.url)
            val i = acts.indexOfFirst { it.kind == l.kind }
            if (i >= 0) acts = acts.mapIndexed { j, a -> if (j == i && a.directUrl == null) a.copy(provider = a.provider ?: name, directUrl = l.url) else a }
        }
        if (create && p.actionUrl == null) {
            val have = acts.map { it.kind }.toSet()
            val made = links.filter { it.kind !in have }.sortedBy { PartnerKinds.ALL.indexOf(it.kind) }.mapNotNull { l ->
                val label = PartnerKinds.label(l.kind) ?: return@mapNotNull null
                PlaceAction(l.kind, label, PartnerKinds.shortLabel(l.kind), l.url, provider = PartnerNames.of(l.url), directUrl = l.url)
            }
            acts = (acts + made).sortedBy { a -> PartnerKinds.ALL.indexOf(a.kind).let { if (it < 0) PartnerKinds.ALL.size else it } }
        }
        return if (acts == p.actions) p else p.copy(actions = acts)
    }

    /** A Monday first week of seven lines, turned so that it starts with [today] (0 is Monday); any other list as it is. */
    internal fun todayFirst(lines: List<String>, today: Int): List<String> =
        if (lines.size != 7 || !lines[0].startsWith("Monday") || today !in 0..6) lines else lines.drop(today) + lines.take(today)

    /** The extra hours rows: related child places first ("Emergency Room" becomes "Emergency room"), then a holiday set. */
    internal fun specialRows(fb: FallbackDetails, nowSec: Long): List<SpecialHoursRow> {
        val related = fb.relatedHours?.value.orEmpty().map { SpecialHoursRow(sentence(it.label), it.lines) }
        val sets = fb.specialHours?.value.orEmpty().filter { s ->
            (s.toEpochSec == null || s.toEpochSec >= nowSec) && (s.fromEpochSec == null || s.fromEpochSec <= nowSec + SPECIAL_AHEAD_SEC)
        }.map { SpecialHoursRow("Special hours", it.lines) }
        return related + sets
    }

    /** A Foursquare tip: text and tipster, no stars. The only starless snippet that becomes a card. */
    internal fun isTip(r: ReviewSnippet): Boolean = r.rating == null && r.provider.equals("Foursquare", ignoreCase = true)

    /**
     * The links a result card's photo strip may load under "Use Vela without Google": a link counts only when its host is not
     * Google's, so a strip never makes a Google image request in that mode. Apple's and Bing's links pass.
     */
    fun nonGooglePhotos(urls: List<String>): List<String> = urls.filter { u ->
        val host = runCatching { java.net.URI(u).host }.getOrNull()
        host != null && !app.vela.core.net.GoogleUsage.isGoogle(host)
    }

    private fun specialSource(fb: FallbackDetails) = fb.relatedHours?.source ?: fb.specialHours?.source ?: PlaceDataSource.APPLE

    private fun sentence(label: String): String =
        if (label.any(Char::isDigit) || label.length > 40) label else label.lowercase().replaceFirstChar { it.uppercase() }

    /**
     * Hands fields back to Google: when [d] (Google's details reply) carries a value for a field the fallback
     * filled, that field is cleared here and its source removed, so the caller's usual "keep what is showing,
     * else take Google's" merge takes Google's. Run it on the selected place just before that merge.
     */
    fun reclaim(sel: Place, d: PlaceDetails): Place {
        if (sel.fallbackSources.isEmpty()) return sel
        var p = sel
        val src = sel.fallbackSources.toMutableMap()
        fun take(key: String, google: Boolean, clear: Place.() -> Place) {
            if (key in src && google) { p = p.clear(); src.remove(key) }
        }
        take("category", !d.category.isNullOrBlank()) { copy(category = null) }
        take("address", !d.address.isNullOrBlank()) { copy(address = null) }
        take("phone", !d.phone.isNullOrBlank()) { copy(phone = null) }
        take("website", !d.website.isNullOrBlank()) { copy(website = null) }
        take("hours", d.hours.size >= 2) { copy(hours = emptyList()) }
        take("statusText", !d.statusText.isNullOrBlank()) { copy(statusText = null) }
        take("editorialSummary", !d.editorialSummary.isNullOrBlank()) { copy(editorialSummary = null) }
        take("priceText", !d.priceText.isNullOrBlank()) { copy(priceText = null, priceLevel = null) }
        take("rating", d.rating != null) { copy(rating = null, reviewCount = null) }
        if ("rating" !in src) src.remove(ROW_RATING)
        take("about", AboutFromSources.hasFullGroups(d.about)) { copy(about = emptyList()) }
        take("closure", !d.statusText.isNullOrBlank() || d.hours.isNotEmpty() || d.temporarilyClosed || d.openNow != null) { copy(permanentlyClosed = false, temporarilyClosed = false) }
        return if (src.size == sel.fallbackSources.size) sel else p.copy(fallbackSources = src)
    }
}
