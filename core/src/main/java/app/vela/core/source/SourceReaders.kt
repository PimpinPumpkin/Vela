package app.vela.core.source

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.source.SourceText.at
import app.vela.core.source.SourceText.number
import app.vela.core.source.SourceText.rows
import app.vela.core.source.SourceText.text
import app.vela.core.util.PlaceNames
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.Locale
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** One outside source. [servesGoogle] = what it hands out is Google's own data, so "Use Vela without Google" leaves it out. */
interface PlaceReader {
    val breaker: SourceHealth.Site
    val key: String get() = breaker.name.lowercase(Locale.ROOT) // its name in the calibration and the settings: "yandex"
    val label: String
    val servesGoogle: Boolean get() = false
    val heavy: Boolean get() = true // a page of 70 KB and more: not under Low data
    val whole: Boolean get() = false // one reply holds all it gives, so a later question for something else needs no second request
    val gives: Set<SourceNeed>
    fun suits(ask: SourceAsk, rules: SourceRules): Boolean = true

    /** What the source has about [place], null when it does not have the place. @throws SourceStop when it could not be asked. */
    suspend fun read(place: Place, need: Set<SourceNeed>, net: SourceNet, nowMs: Long): SourcePlace?
}

internal fun hit(e: JsonElement?, r: SourceRules, name: String = "name", featureId: String? = null): SourceHit {
    val lat = e.number(r.text("lat")); val lng = e.number(r.text("lng"))
    val phones = e.rows(r.text("phones")).mapNotNull { it.text(r.text("phone")) }.ifEmpty { listOfNotNull(e.text(r.text("phone"))) }
    return SourceHit(
        e.text(r.text(name)).orEmpty(), if (lat != null && lng != null) LatLng(lat, lng) else null, e.text(r.text("address")), phones,
        e.text(r.text("city")), featureId, SourceCheck.whole(e.number(r.text("count"))) ?: 0,
    )
}

/** Wanderlog, a trip planner. It serves Google's rating, hours, amenities, photos and newest reviews, by Google's own place id. */
object WanderlogSource : PlaceReader {
    override val breaker = SourceHealth.Site.WANDERLOG
    override val label = "Wanderlog"
    override val servesGoogle = true
    override val heavy = false
    override val whole = true
    override val gives = SourceNeed.values().toSet() - SourceNeed.MENU - SourceNeed.FACTS
    private val FTID = Regex("ftid=(0x[0-9a-fA-F]+:0x[0-9a-fA-F]+)")

    override suspend fun read(place: Place, need: Set<SourceNeed>, net: SourceNet, nowMs: Long): SourcePlace? {
        val r = net.rules
        val known = place.placeId?.takeIf { it.startsWith("ChIJ") } ?: placeId(place.featureId)
        for (id in known?.let { listOf(it) } ?: find(place, net)) {
            val body = net.page(r.url("urlPlace", "ID" to id), r.text("mark")) ?: continue
            parse(body, place, r, nowMs)?.let { return it }
        }
        return null
    }

    /** The ids of at most two hits with the place's name; the hits carry no position, so the details decide. */
    private suspend fun find(place: Place, net: SourceNet): List<String> {
        val r = net.rules
        val request = buildJsonObject {
            put("input", place.name)
            putJsonObject("location") { put("latitude", place.location.lat); put("longitude", place.location.lng) }
            put("radius", 5_000)
        }
        val rows = SourceText.json(net.page(r.url("urlFind", "REQUEST" to request.toString()), r.text("mark"))).rows(r.text("rows"))
        return rows.filter { SourceMatch.score(place, SourceHit(it.text(r.text("rowName")).orEmpty(), place.location, it.text(r.text("rowAddress")))) > 0.0 }
            .mapNotNull { it.text(r.text("rowId")) }.take(2)
    }

    /** Google's place id is its two-part feature id in another writing, so a place that has one needs no search. */
    internal fun placeId(featureId: String?): String? {
        val (a, b) = featureId?.split(':')?.takeIf { it.size == 2 }?.map { it.removePrefix("0x").toULongOrNull(16)?.toLong() ?: return null } ?: return null
        val bytes = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN).put(0x0A).put(0x12).put(0x09).putLong(a).put(0x11).putLong(b).array()
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    internal fun parse(body: String, place: Place, r: SourceRules, nowMs: Long): SourcePlace? {
        val all = SourceText.json(body)
        val d = all.at(r.text("place"))
        val hit = hit(d, r, featureId = d.text(r.text("googleUrl"))?.let { FTID.find(it)?.groupValues?.get(1) })
        if (hit.name.isEmpty() || hit.at == null) throw SourceStop(SourceTrouble.BROKEN)
        if (SourceMatch.score(place, hit) <= 0.0) return null
        // The reviews sit in a second block with its own id: not this place's id, not this place's reviews.
        val card = all.at(r.text("card")).takeIf { c -> c.text(r.text("cardId")).let { it != null && it == d.text(r.text("id")) } }
        return SourcePlace(
            label = label, origin = "Google",
            rating = SourceCheck.rating(d.number(r.text("rating")), 5.0, d.number(r.text("count"))),
            reviews = card.rows(r.text("reviews")).mapNotNull { review(it, r, nowMs) },
            hours = SourceHours.agree(SourceHours.ofGoogleText(d.rows(r.text("hoursText")).mapNotNull { it.str() }), SourceHours.ofPeriods(d.rows(r.text("hoursPeriods")))),
            hoursOfWeek = true, phone = SourceCheck.phone(d.text(r.text("phone"))), readAt = nowMs,
            photos = d.rows(r.text("photos")).mapNotNull { SourceCheck.link(it.str()) }.distinct(), amenities = amenities(d.at(r.text("amenities")), r),
        )
    }

    private fun review(e: JsonElement, r: SourceRules, nowMs: Long): SourceReview? {
        val text = e.text(r.text("reviewText")) ?: return null
        val stars = SourceCheck.rating(e.number(r.text("reviewRating")), 5.0, null) ?: return null
        return SourceReview(text, stars.value, e.text(r.text("reviewName")), SourceCheck.date(e.text(r.text("reviewTime")), nowMs), id = e.text(r.text("reviewId")))
    }

    /**
     * What the place HAS. The list is Google's About page flattened: everything the place has, group by group, then from the first group again
     * everything it has NOT, and both say `true` ("Fireplace" for a basement ramen shop). So it is read up to the point where the group order
     * starts over, and not at all when no such point shows: the denied half may have begun unseen.
     */
    internal fun amenities(e: JsonElement?, r: SourceRules): List<String> {
        val rank = r.text("amenityOrder").split(';').flatMapIndexed { i, g -> g.split(',').map { it.trim() to i } }.toMap()
        val out = ArrayList<String>()
        var last = -1
        for ((name, v) in e.obj().orEmpty()) {
            val at = rank[name] ?: continue
            if (at < last) return out
            last = at
            if (v.bool()) out.add(name)
        }
        return emptyList()
    }
}

/** Yandex Maps: hours and phone nearly everywhere; ratings and reviews for sights, and for ordinary places from Turkey to Central Asia. */
object YandexMapsSource : PlaceReader {
    override val breaker = SourceHealth.Site.YANDEX
    override val label = "Yandex Maps"
    override val gives = setOf(SourceNeed.RATING, SourceNeed.REVIEWS, SourceNeed.HOURS, SourceNeed.PHONE, SourceNeed.PHOTOS)

    override suspend fun read(place: Place, need: Set<SourceNeed>, net: SourceNet, nowMs: Long): SourcePlace? {
        val r = net.rules
        val find = r.url("urlFind", "NAME" to place.name, "LAT" to place.location.lat.toString(), "LNG" to place.location.lng.toString())
        val item = pick(items(net.page(find, r.text("mark")).orEmpty(), r), place, r) ?: return null
        val found = parse(item, r, net.language, nowMs)
        val id = item.text(r.text("id"))
        if (SourceNeed.REVIEWS !in need || id == null || (item.number(r.text("reviewCount")) ?: 0.0) < 1.0) return found
        // The place's own page repeats every field: the second reading of the rating.
        val own = net.extra {
            net.page(r.url("urlReviews", "ID" to id), r.text("mark"), mayMiss = true)
                ?.let { items(it, r).firstOrNull { i -> i.text(r.text("id")) == id } }?.let { parse(it, r, net.language, nowMs) }
        } ?: return found
        return found.copy(rating = SourceCheck.agree(found.rating, own.rating), reviews = own.reviews, photos = (found.photos + own.photos).distinct())
    }

    /** The places in a page. A search without a hit has an empty list, so no list at all is a changed page. */
    internal fun items(body: String, r: SourceRules): List<JsonElement> =
        SourceText.jsonAfter(body, r.text("json")).at(r.text("items")) as? JsonArray ?: throw SourceStop(SourceTrouble.BROKEN)

    internal fun pick(items: List<JsonElement>, place: Place, r: SourceRules): JsonElement? =
        SourceMatch.best(place, items.filter { it.text(r.text("name")) != null && it.text(r.text("status"))?.contains(r.text("closed")) != true }) { hit(it, r) }

    internal fun parse(i: JsonElement, r: SourceRules, language: String, nowMs: Long) = SourcePlace(
        label = label,
        rating = SourceCheck.rating(i.number(r.text("rating")), 5.0, i.number(r.text("count"))),
        reviews = i.rows(r.text("reviews")).mapNotNull { review(it, r, language, nowMs) },
        hours = SourceHours.agree(SourceHours.ofYandexWeek(i.rows(r.text("hours"))), SourceHours.ofYandexText(i.text(r.text("hoursText")))),
        phone = i.rows(r.text("phones")).firstNotNullOfOrNull { SourceCheck.phone(it.text(r.text("phone"))) },
        photos = i.rows(r.text("photos")).mapNotNull { photo(it, r) }, readAt = nowMs,
    )

    /** An address with its size filled in: `%s` on the place's photos, `{size}` on a review's. */
    private fun photo(e: JsonElement, r: SourceRules): String? =
        SourceCheck.link(e.text(r.text("photo"))?.replace("%s", r.text("photoSize"))?.replace("{size}", r.text("photoSize")))

    private fun review(e: JsonElement, r: SourceRules, language: String, nowMs: Long): SourceReview? {
        val text = e.text(r.text("reviewText")) ?: return null
        val stars = SourceCheck.rating(e.number(r.text("reviewRating")), 5.0, null)
        val written = e.text(r.text("reviewLanguage"))
        return SourceReview(
            text, stars?.value, e.text(r.text("reviewName")), SourceCheck.date(e.text(r.text("reviewTime")), nowMs), written,
            if (written == language) null else e.text(r.text("reviewTranslations") + "." + language),
            e.rows(r.text("reviewPhotos")).mapNotNull { photo(it, r) }, e.text(r.text("reviewId")),
        )
    }
}

/** KAYAK, for hotels only: the score of its partners (Booking.com, Agoda...), its own reviews, photos. Its price is left alone: it is the
 *  "latest starting price", for no night and no room it names. */
object KayakSource : PlaceReader {
    override val breaker = SourceHealth.Site.KAYAK
    override val label = "KAYAK"
    override val whole = true
    override val gives = setOf(SourceNeed.RATING, SourceNeed.REVIEWS, SourceNeed.PHONE, SourceNeed.PHOTOS)

    override fun suits(ask: SourceAsk, rules: SourceRules): Boolean =
        rules.list("hotels").any { ask.place.category?.contains(it, ignoreCase = true) == true }

    override suspend fun read(place: Place, need: Set<SourceNeed>, net: SourceNet, nowMs: Long): SourcePlace? {
        val r = net.rules
        // With the town first ("Ibis" alone answers with other continents), then the bare name ("The Plaza New York NY" finds nothing).
        val town = place.address.orEmpty().split(',').drop(1).flatMap { it.trim().split(' ') }.filter { w -> w.isNotEmpty() && w.none { it.isDigit() } }
        val asked = listOf((listOf(place.name) + town).joinToString(" "), place.name).distinct()
        val hit = asked.firstNotNullOfOrNull { pick(net.page(r.url("urlFind", "NAME" to it), r.text("markFind")).orEmpty(), place, r) } ?: return null
        val body = net.page(r.url("urlPlace", "ID" to (hit.text(r.text("rowId")) ?: return null)), r.text("mark"), mayMiss = true) ?: return null
        return parse(body, hit.text(r.text("rowName")).orEmpty(), r, nowMs)
    }

    internal fun pick(body: String, place: Place, r: SourceRules): JsonElement? {
        val rows = SourceText.json(body) as? JsonArray ?: throw SourceStop(SourceTrouble.BROKEN)
        return SourceMatch.best(place, rows.filter { it.text(r.text("rowId")) != null && it.text(r.text("rowName")) != null }) { hit(it, r, "rowName") }
    }

    /** [name] is the hotel the search answered with: a page about another one gives nothing. */
    internal fun parse(body: String, name: String, r: SourceRules, nowMs: Long): SourcePlace? {
        val own = SourceText.jsonAfter(body, r.text("json")) ?: throw SourceStop(SourceTrouble.BROKEN)
        val blocks = SourceText.schemaBlocks(body)
        val hotel = blocks.firstOrNull { b -> b.text("@type") in r.list("types") }
        if (hotel != null && !PlaceNames.same(hotel.text(r.text("name")), name)) return null
        val byPage = hotel?.let { SourceCheck.rating(it.number(r.text("rating")), it.number(r.text("best")), it.number(r.text("count"))) }
        val byJson = own.number(r.text("score"))?.let { SourceCheck.rating(it / 10, 10.0, own.number(r.text("scoreCount"))) }
        val twins = schemaReviews(blocks)
        return SourcePlace(
            label = label,
            rating = SourceCheck.agree(byPage, byJson),
            // The page states its reviews twice. One that reads otherwise in schema.org is half a review (only the complaint, say) and is dropped.
            reviews = own.rows(r.text("reviews")).mapNotNull { review(it, r, nowMs) }
                .filter { a -> twins.none { it.author == a.author && it.text != a.text } || twins.any { it.text == a.text } }.ifEmpty { twins },
            phone = SourceCheck.phone(hotel.text(r.text("phone"))),
            photos = hotel.rows(r.text("photos")).mapNotNull { SourceCheck.link(it.text(r.text("photo"))) }.distinct(),
            readAt = nowMs,
        )
    }

    private fun review(e: JsonElement, r: SourceRules, nowMs: Long): SourceReview? {
        val text = e.text(r.text("reviewText")) ?: listOfNotNull(e.text(r.text("reviewGood")), e.text(r.text("reviewBad"))).joinToString("\n").ifEmpty { return null }
        return SourceReview(text, stars(e.number(r.text("reviewScore")), 100.0), e.text(r.text("reviewName")), SourceCheck.month(e.text(r.text("reviewTime")), nowMs), id = e.text(r.text("reviewId")))
    }

    /** The second way: the schema.org reviews in the page, which have no date. */
    private fun schemaReviews(blocks: List<JsonElement>): List<SourceReview> = blocks.filter { it.text("@type") == "Review" }.mapNotNull { e ->
        (e.text("reviewBody") ?: listOfNotNull(e.text("positiveNotes"), e.text("negativeNotes")).joinToString("\n")).takeIf { it.isNotEmpty() }
            ?.let { SourceReview(it, stars(e.number("reviewRating.ratingValue"), e.number("reviewRating.bestRating")), e.text("author.name")) }
    }

    /** A score out of [best] as stars out of five. */
    private fun stars(score: Double?, best: Double?): Double? = SourceCheck.rating(score, best, null)?.let { Math.round(it.value / it.best * 50) / 10.0 }
}
