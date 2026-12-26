package app.vela.core.source

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.distanceTo
import app.vela.core.source.SourceText.at
import app.vela.core.source.SourceText.number
import app.vela.core.source.SourceText.rows
import app.vela.core.source.SourceText.text
import app.vela.core.util.PlaceNames
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** A place's number or name at a site, out of one of the [links] it already carries; null without one. */
private fun linked(links: List<String>, r: SourceRules): String? = links.firstNotNullOfOrNull { r.find("link", it).firstOrNull()?.getOrNull(1) }

/** Tripadvisor's box for other people's websites: rating, count and the openings of the newest reviews. Needs the place's Tripadvisor link. */
object TripadvisorSource : PlaceReader {
    override val breaker = SourceHealth.Site.TRIPADVISOR
    override val label = "Tripadvisor"
    override val heavy = false
    override val gives = setOf(SourceNeed.RATING, SourceNeed.REVIEWS)

    override fun suits(ask: SourceAsk, rules: SourceRules): Boolean = linked(ask.links, rules) != null

    override suspend fun read(place: Place, need: Set<SourceNeed>, net: SourceNet, nowMs: Long): SourcePlace? {
        val r = net.rules
        val id = linked(net.links, r) ?: return null
        val body = html(net.page(r.url("urlRating", "ID" to id), r.text("mark")).orEmpty())
        if (body.contains(r.text("unknown"))) return null
        // The box answers with its own link: another number in it would be another place.
        val name = SourceCheck.text(r.find("name", body, id).firstOrNull()?.getOrNull(1)) ?: throw SourceStop(SourceTrouble.BROKEN)
        if (!PlaceNames.agree(place.name, name)) return null
        val count = r.find("count", body).firstOrNull()?.getOrNull(1)?.replace(",", "")?.toDoubleOrNull()
        val rating = SourceCheck.rating(r.find("rating", body).firstOrNull()?.getOrNull(1)?.toDoubleOrNull()?.div(10), 5.0, count)
        val reviews = if (SourceNeed.REVIEWS !in need) null else net.extra {
            r.find("review", html(net.page(r.url("urlReviews", "ID" to id), r.text("mark")).orEmpty()), id).mapNotNull { m ->
                SourceCheck.text(m.getOrNull(1))?.trim('\u201c', '\u201d')?.let { SourceReview(it, id = m.getOrNull(3), link = SourceCheck.link(m.getOrNull(2)) ?: return@mapNotNull null) }
            }.distinctBy { it.link }
        }
        return SourcePlace(label, rating = rating, reviews = reviews.orEmpty(), readAt = nowMs)
    }

    /** The HTML inside the script, which is cut into `'...'+` pieces. */
    private fun html(script: String): String = script.replace(PIECES, "").replace("\\'", "'")
    private val PIECES = Regex("'\\s*\\+\\s*'")
}

/** Fresha, where many hairdressers, barbers and spas take bookings: rating, dated reviews, hours. Needs the salon's own Fresha link. */
object FreshaSource : PlaceReader {
    override val breaker = SourceHealth.Site.FRESHA
    override val label = "Fresha"
    override val whole = true
    override val gives = setOf(SourceNeed.RATING, SourceNeed.REVIEWS, SourceNeed.HOURS, SourceNeed.PHONE)

    override fun suits(ask: SourceAsk, rules: SourceRules): Boolean = linked(ask.links, rules) != null

    override suspend fun read(place: Place, need: Set<SourceNeed>, net: SourceNet, nowMs: Long): SourcePlace? {
        val r = net.rules
        val body = net.page(r.url("urlPlace", "ID" to (linked(net.links, r) ?: return null)), r.text("mark"), mayMiss = true) ?: return null
        val blocks = SourceText.schemaBlocks(body)
        val b = blocks.firstOrNull { it.number(r.text("lat")) != null } ?: throw SourceStop(SourceTrouble.BROKEN)
        // The salon's own name is the last step of the page's path; the name field has the address and "Fresha" behind it.
        val hit = hit(b, r); val at = hit.at ?: return null
        val names = blocks.mapNotNull { it.rows(r.text("crumbs")).lastOrNull().text(r.text("name")) } + hit.name
        if (names.none { PlaceNames.agree(place.name, it) } || place.location.distanceTo(at) > SourceMatch.WIDE_M) return null
        val said = r.find("aboutRating", b.text(r.text("about")).orEmpty()).firstOrNull()
        return SourcePlace(
            label, readAt = nowMs, phone = SourceCheck.phone(b.text(r.text("phone"))), hours = SourceHours.ofSchema(b.rows(r.text("hours"))).orEmpty(),
            rating = SourceCheck.agree(
                SourceCheck.rating(b.number(r.text("rating")), b.number(r.text("best")) ?: 5.0, b.number(r.text("count"))), // schema.org: 5 unless stated
                SourceCheck.rating(said?.getOrNull(1)?.toDoubleOrNull(), 5.0, said?.getOrNull(2)?.replace(",", "")?.toDoubleOrNull()),
            ),
            reviews = b.rows(r.text("reviews")).mapNotNull { e ->
                val stars = SourceCheck.rating(e.number(r.text("reviewRating")), e.number(r.text("reviewBest")) ?: 5.0, null)?.takeIf { it.best == 5.0 }
                e.text(r.text("reviewText"))?.let { SourceReview(it, stars?.value, e.text(r.text("reviewName")), SourceCheck.date(e.text(r.text("reviewTime")), nowMs)) }
            },
        )
    }
}

/** South Korea, where Google knows little. */
private fun inKorea(ask: SourceAsk) = ask.place.location.let { it.lat in 33.0..38.7 && it.lng in 124.5..131.0 }

/** [hit] with its phone written the way Google does ("+82 2-776-5559"); a chain's nationwide number says nothing about the branch. */
private fun koreanHit(e: JsonElement, r: SourceRules): SourceHit = hit(e, r).let { h ->
    val phones = h.phones.filter { r.find("nationwide", it).isEmpty() }.map { "+82 " + it.removePrefix("0") }
    SourceHit(h.name, h.at, h.address, phones, weight = h.weight)
}

/** Naver Place: rating, count and phone out of its result list. Its review page takes seconds and is left alone. */
object NaverSource : PlaceReader {
    override val breaker = SourceHealth.Site.NAVER
    override val label = "Naver"
    override val gives = setOf(SourceNeed.RATING, SourceNeed.PHONE, SourceNeed.PHOTOS)

    override fun suits(ask: SourceAsk, rules: SourceRules): Boolean = inKorea(ask)

    override suspend fun read(place: Place, need: Set<SourceNeed>, net: SourceNet, nowMs: Long): SourcePlace? {
        val r = net.rules
        val find = r.url("urlFind", "NAME" to place.name, "LAT" to place.location.lat.toString(), "LNG" to place.location.lng.toString())
        val state = SourceText.jsonAfter(net.page(find, r.text("mark")).orEmpty(), r.text("json")) as? JsonObject ?: throw SourceStop(SourceTrouble.BROKEN)
        val e = SourceMatch.best(place, state.filterKeys { it.startsWith(r.text("row")) }.values.toList()) { koreanHit(it, r) } ?: return null
        return SourcePlace(
            label, rating = SourceCheck.rating(e.number(r.text("rating")), 5.0, e.number(r.text("count"))), phone = SourceCheck.phone(e.text(r.text("phone"))),
            photos = (e.rows(r.text("photos")).mapNotNull { SourceCheck.link(it.str()) } + listOfNotNull(SourceCheck.link(e.text(r.text("photo"))))).distinct(), readAt = nowMs,
        )
    }
}

/** Kakao Map: rating, 20 dated reviews, 30 photos, this week's hours and phone, from three plain JSON replies. */
object KakaoSource : PlaceReader {
    override val breaker = SourceHealth.Site.KAKAO
    override val label = "KakaoMap"
    override val gives = setOf(SourceNeed.RATING, SourceNeed.REVIEWS, SourceNeed.HOURS, SourceNeed.PHONE, SourceNeed.PHOTOS)

    override fun suits(ask: SourceAsk, rules: SourceRules): Boolean = inKorea(ask)

    override suspend fun read(place: Place, need: Set<SourceNeed>, net: SourceNet, nowMs: Long): SourcePlace? {
        val r = net.rules
        val found = SourceText.json(net.page(r.url("urlFind", "NAME" to place.name), r.text("markFind"))).at(r.text("rows")) as? JsonArray ?: throw SourceStop(SourceTrouble.BROKEN)
        val row = SourceMatch.best(place, found) { koreanHit(it, r) } ?: return null
        val id = row.text(r.text("id")) ?: return null
        val listed = SourceCheck.rating(row.number(r.text("rating")), 5.0, row.number(r.text("count")))
        val p = net.extra { SourceText.json(net.page(r.url("urlPlace", "ID" to id), r.text("mark"))).takeIf { it.text(r.text("placeId")) == id } }
        val reviews = if (SourceNeed.REVIEWS !in need || listed == null) null else net.extra { SourceText.json(net.page(r.url("urlReviews", "ID" to id), r.text("markReviews"))) }
        return SourcePlace(
            label, rating = SourceCheck.agree(listed, SourceCheck.rating(p.number(r.text("score")), 5.0, p.number(r.text("scoreCount")))),
            phone = SourceCheck.phone(p.text(r.text("placePhone")) ?: row.text(r.text("phone"))), photos = photos(p.rows(r.text("photos")), r), readAt = nowMs,
            hours = SourceHours.ofKoreanWeek(p.rows(r.text("week")), r.text("day"), r.text("time"), r.text("closedDay")).orEmpty(), hoursOfWeek = true,
            reviews = reviews.rows(r.text("reviews")).mapNotNull { e ->
                val stars = SourceCheck.rating(e.number(r.text("reviewRating")), 5.0, null)?.value
                e.text(r.text("reviewText"))?.let {
                    SourceReview(it, stars, e.text(r.text("reviewName")), SourceCheck.date(e.text(r.text("reviewTime")), nowMs), photos = photos(e.rows(r.text("reviewPhotos")), r), id = SourceCheck.id(e.number(r.text("reviewId"))))
                }
            },
        )
    }

    private fun photos(rows: List<JsonElement>, r: SourceRules) = rows.mapNotNull { SourceCheck.link(it.text(r.text("photo"))?.replace("http://", "https://")) }.distinct()
}

/** Trip.com, sights only: score, phone, photos and travellers' reviews in their own language, most of them Chinese. */
object TripSource : PlaceReader {
    override val breaker = SourceHealth.Site.TRIP
    override val label = "Trip.com"
    override val heavy = false
    override val gives = setOf(SourceNeed.RATING, SourceNeed.REVIEWS, SourceNeed.PHONE, SourceNeed.PHOTOS)

    override fun suits(ask: SourceAsk, rules: SourceRules): Boolean = SourceMatch.isSight(ask.place)

    override suspend fun read(place: Place, need: Set<SourceNeed>, net: SourceNet, nowMs: Long): SourcePlace? {
        val r = net.rules
        val rows = SourceText.json(net.page(r.url("urlFind"), r.text("mark"), json = r.json("postFind", "NAME" to place.name))).at(r.text("rows")) as? JsonArray ?: throw SourceStop(SourceTrouble.BROKEN)
        // The rows' names are often Chinese only, so the nearby sight people know best is looked up, and its English name decides.
        val row = rows.filter { e ->
            val lat = e.number(r.text("rowLat")); val lng = e.number(r.text("rowLng"))
            e.text(r.text("type")) == r.text("sight") && lat != null && lng != null && place.location.distanceTo(LatLng(lat, lng)) <= SourceMatch.WIDE_M
        }.maxByOrNull { it.number(r.text("rowCount")) ?: 0.0 } ?: return null
        val id = SourceCheck.id(row.number(r.text("rowId"))) ?: return null
        val p = SourceText.json(net.page(r.url("urlPlace"), r.text("mark"), json = r.json("postPlace", "ID" to id)))
        if (SourceCheck.id(p.number(r.text("id"))) != id) throw SourceStop(SourceTrouble.BROKEN)
        val lat = p.number(r.text("lat")) ?: return null; val lng = p.number(r.text("lng")) ?: return null
        val phones = p.rows(r.text("phones")).mapNotNull { SourceCheck.phone(it.str()) }
        if (r.list("names").mapNotNull { p.text(it) }.none { SourceMatch.score(place, SourceHit(it, LatLng(lat, lng), phones = phones)) > 0.0 }) return null
        val reviews = if (SourceNeed.REVIEWS !in need) null else net.extra { SourceText.json(net.page(r.url("urlReviews"), r.text("mark"), json = r.json("postReviews", "ID" to id))) }
        return SourcePlace(
            label, phone = phones.firstOrNull(), photos = p.rows(r.text("photos")).mapNotNull { SourceCheck.link(it.str()) }.distinct(), readAt = nowMs,
            rating = SourceCheck.agree(rating(row, r, "rowRating", "rowCount"), rating(p, r, "rating", "count")),
            reviews = reviews.rows(r.text("reviews")).mapNotNull { e ->
                val own = e.text(r.text("reviewText")); val chinese = e.text(r.text("reviewLanguage"))?.startsWith("zh", ignoreCase = true) == true
                // Without the traveller's own words the text is a machine's Chinese, unless it was written in Chinese.
                (own ?: e.text(r.text("reviewChinese"))?.takeIf { chinese })?.let {
                    SourceReview(
                        it, SourceCheck.rating(e.number(r.text("reviewRating")), 5.0, null)?.value, e.text(r.text("reviewName")), SourceCheck.date(e.text(r.text("reviewTime")), nowMs),
                        language = if (own == null) "zh" else null, photos = e.rows(r.text("reviewPhotos")).mapNotNull { i -> SourceCheck.link(i.text(r.text("reviewPhoto"))) },
                        id = SourceCheck.id(e.number(r.text("reviewId"))),
                    )
                }
            },
        )
    }

    private fun rating(e: JsonElement?, r: SourceRules, value: String, count: String) = SourceCheck.rating(e.number(r.text(value)), 5.0, e.number(r.text(count)))
}

/** Komoot, outdoors only: what hikers say about a peak, lake or trail, with photos. No stars. */
object KomootSource : PlaceReader {
    override val breaker = SourceHealth.Site.KOMOOT
    override val label = "Komoot"
    override val gives = setOf(SourceNeed.REVIEWS, SourceNeed.PHOTOS)

    override fun suits(ask: SourceAsk, rules: SourceRules): Boolean = rules.find("outdoors", ask.place.category.orEmpty()).isNotEmpty()

    override suspend fun read(place: Place, need: Set<SourceNeed>, net: SourceNet, nowMs: Long): SourcePlace? {
        val r = net.rules
        val find = r.url("urlFind", "LAT" to place.location.lat.toString(), "LNG" to place.location.lng.toString())
        // Within the kilometre asked for a natural feature has one name, give or take "View of", "Lake" or "Summit".
        val mine = core(place.name, r)
        val spot = SourceText.json(net.page(find, r.text("mark"))).rows(r.text("rows"))
            .filter { e -> val at = hit(e, r).at; mine.isNotEmpty() && core(e.text(r.text("name")).orEmpty(), r) == mine && at != null && place.location.distanceTo(at) <= 1_000 }
            .maxByOrNull { PlaceMatcher.nameScore(place.name, it.text(r.text("name")).orEmpty()) } ?: return null
        val id = SourceCheck.id(spot.number(r.text("id"))) ?: return null
        val tips = if (SourceNeed.REVIEWS !in need) null else net.extra { SourceText.json(net.page(r.url("urlTips", "ID" to id), r.text("mark"), mayMiss = true)) }
        val pictures = if (SourceNeed.PHOTOS !in need) null else net.extra { SourceText.json(net.page(r.url("urlPhotos", "ID" to id), r.text("mark"), mayMiss = true)) }
        return SourcePlace(
            label, readAt = nowMs, photos = (listOf(spot.text(r.text("front"))) + pictures.rows(r.text("rows")).map { it.text(r.text("photo")) }).mapNotNull { photo(it) }.distinct(),
            reviews = tips.rows(r.text("rows")).mapNotNull { e ->
                val translation = e.text(r.text("reviewTranslation"))?.takeIf { e.text(r.text("reviewTranslated")) == net.language }
                e.text(r.text("reviewText"))?.let {
                    SourceReview(it, null, e.text(r.text("reviewName")), SourceCheck.date(e.text(r.text("reviewTime")), nowMs), e.text(r.text("reviewLanguage")), translation, id = SourceCheck.id(e.number(r.text("reviewId"))))
                }
            },
        )
    }

    private fun core(name: String, r: SourceRules): Set<String> = PlaceMatcher.normalizeName(name).split(' ').filter { it.isNotEmpty() && it !in r.list("filler") }.toSet()

    private fun photo(s: String?): String? = SourceCheck.link(s?.replace("{width}", "1200")?.replace("{height}", "900")?.replace("{crop}", "false"))
}
