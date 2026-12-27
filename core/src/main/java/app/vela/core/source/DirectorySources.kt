package app.vela.core.source

import app.vela.core.data.google.str
import app.vela.core.model.MenuItem
import app.vela.core.model.MenuSection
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
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.net.URI
import java.net.URLEncoder
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * A national or specialist directory, read by its rules alone ([DirectoryDefaults]): one question about the place, the rows of the reply, the
 * row that is the place, and at some sites the place's own page behind it. `boxes`, `mail` (its postal code's form) and `kinds` say where and for
 * which categories it may be asked, `shape` how its rows are found. With `strict` = own the list only names candidates and the place's own page, which has the position or
 * the phone, decides.
 */
class DirectorySource(
    override val breaker: SourceHealth.Site, override val label: String, override val gives: Set<SourceNeed>, override val heavy: Boolean = true,
    override val whole: Boolean = true, private val facts: ((JsonElement, SourceRules, Long) -> SourceFacts?)? = null,
) : PlaceReader {

    override fun suits(ask: SourceAsk, rules: SourceRules): Boolean {
        val p = ask.place
        if (rules.text("kinds").isNotEmpty() && rules.find("kinds", p.category.orEmpty()).isEmpty()) return false
        if (rules.text("written").isNotEmpty() && rules.find("written", p.name).isEmpty()) return false // a Japanese site does not know the English name
        if (rules.text("mail").isNotEmpty() && rules.find("mail", p.address.orEmpty()).isEmpty()) return false // the boxes of neighbors overlap, their addresses do not
        return LiveText.inBoxes(rules.text("boxes"), p.location) && address(p, rules) != null
    }

    override suspend fun read(place: Place, need: Set<SourceNeed>, net: SourceNet, nowMs: Long): SourcePlace? {
        val r = net.rules
        val body = net.page(address(place, r) ?: return null, r.text("mark"), mayMiss = true) ?: return null
        // A page that names its region in its text only (SafariBookings) is held to it as well.
        if (r.text("regionText").isNotEmpty() && r.find("regionText", body).none { inRegion(place, it.getOrNull(1)) }) return null
        val around = rows(body, r, "").map { it to (point(place, it, r)?.distanceTo(place.location) ?: 0.0) }.filter { it.second <= PlaceMatcher.FARTHEST_M }.toList()
        val first = around.firstOrNull()?.first // the site's own first answer
        // The nearest ones, not the first ones: in a town one list has hundreds within a kilometer (Cardiff 151, the place was the 92nd).
        val near = around.sortedBy { it.second }.take(MAX_ROWS).map { it.first }
        if (r.text("strict") != "own") {
            val row = near.map { it to fit(place, it, r, it === first) }.filter { it.second > 0.0 }.maxByOrNull { it.second }?.first ?: return null
            val own = if (SourceNeed.REVIEWS !in need || r.text("shapeOwn").isEmpty()) null else ownPage(row, r)?.let { url -> net.extra { rows(net.page(url, r.text("markOwn"), mayMiss = true).orEmpty(), r, "Own").firstOrNull { fit(place, it, r, true) > 0.0 } } }
            return answer(place, row, own, need, net, nowMs)
        }
        for (row in near.filter { candidate(place, it, r) }.take(2)) {
            val page = net.page(ownPage(row, r) ?: continue, r.text("markOwn"), mayMiss = true) ?: continue
            val own = rows(page, r, "Own").firstOrNull() ?: throw SourceStop(SourceTrouble.BROKEN)
            if (fit(place, own, r, true) > 0.0) return answer(place, row, own, need, net, nowMs)
        }
        return null
    }

    private suspend fun answer(place: Place, row: JsonElement, own: JsonElement?, need: Set<SourceNeed>, net: SourceNet, nowMs: Long): SourcePlace {
        val r = net.rules
        val id = LiveText.plain(row, r.text("id")).orEmpty()
        val told = if (SourceNeed.REVIEWS !in need || r.text("urlReviews").isEmpty()) own else net.extra { SourceText.json(net.page(r.url("urlReviews", "ID" to id), r.text("markReviews"), mayMiss = true)) }
        val phone = if (SourceNeed.PHONE !in gives) null else listOfNotNull(own, row).firstNotNullOfOrNull { e -> phones(place, e, r).firstNotNullOfOrNull { SourceCheck.phone(it) } }
        return SourcePlace(
            label, rating = SourceCheck.agree(rating(row, r), rating(own, r)), phone = phone, readAt = nowMs,
            reviews = (told ?: row).rows(r.text("reviews")).mapNotNull { review(it, r, nowMs) }.distinct(),
            photos = row.rows(r.text("photos")).mapNotNull { SourceCheck.link(it.text(r.text("photo"))) }.distinct(),
            page = SourceCheck.link(if (r.text("urlPage").isNotEmpty()) r.url("urlPage", "ID" to (row.text(r.text("pageId")) ?: id)) else ownPage(row, r) ?: row.text(r.text("page"))),
            facts = facts?.invoke(row, r, nowMs), until = r.number("freshMs", 0L).takeIf { it > 0 }?.let { nowMs + it },
            menu = if (SourceNeed.MENU in need && r.text("urlMenu").isNotEmpty()) net.extra { JustEatMenu.read(row.text(r.text("pageId")).orEmpty(), net) }.orEmpty() else emptyList(),
        )
    }

    private fun rating(e: JsonElement?, r: SourceRules): SourceRating? =
        SourceCheck.rating(e.number(r.text("rating")), e.number(r.text("best")) ?: r.number("scale", 5L).toDouble(), e.number(r.text("count")))

    private fun review(e: JsonElement, r: SourceRules, nowMs: Long): SourceReview? {
        val text = e.text(r.text("reviewText")) ?: return null
        val stars = SourceCheck.rating(e.number(r.text("reviewRating")), e.number(r.text("reviewBest")) ?: 5.0, null)?.takeIf { it.best == 5.0 }
        return SourceReview(
            listOfNotNull(e.text(r.text("reviewTitle")), text).joinToString("\n"), stars?.value, e.text(r.text("reviewName")), SourceCheck.date(e.text(r.text("reviewTime")), nowMs),
            id = e.text(r.text("reviewId")),
        )
    }

    // ---- is it the place

    private fun fit(place: Place, e: JsonElement, r: SourceRules, top: Boolean): Double {
        val mine = place.copy(name = tidy(place.name, r))
        val at = point(place, e, r)
        val address = r.list("address").mapNotNull { LiveText.plain(e, it) }.joinToString(", ").ifEmpty { null }
        return names(e, r).maxOfOrNull { SourceMatch.score(mine, SourceHit(it, at, address, phones(place, e, r)), top) } ?: 0.0
    }

    /** Worth opening: the name fits, or cannot be compared (a site can write 叙々苑 as "Jojoen") and the list puts it on the spot. */
    private fun candidate(place: Place, e: JsonElement, r: SourceRules): Boolean {
        val at = point(place, e, r) ?: return names(e, r).any { PlaceMatcher.nameScore(tidy(place.name, r), it) == 1.0 }
        if (at.distanceTo(place.location) > PlaceMatcher.MAX_DISTANCE_M) return false
        return fit(place, e, r, false) > 0.0 || PlaceNames.hasCjk(place.name) != names(e, r).any { PlaceNames.hasCjk(it) }
    }

    /** What the row calls itself, whole and, with `split`, in its parts: "Domino's - Leeds - Central". */
    private fun names(e: JsonElement, r: SourceRules): List<String> = r.list("name").mapNotNull { e.text(it) }
        .flatMap { n -> listOf(n) + if (r.text("split") == "1") n.split(" - ") else emptyList() }.map { tidy(it, r) }.filter { it.isNotEmpty() }.distinct()

    /** [name] with the site's own habits taken out, on both sides alike: `tidy` = "pattern=>text;;pattern=>text". */
    private fun tidy(name: String, r: SourceRules): String = r.text("tidy").split(";;").filter { "=>" in it }.fold(name) { n, rule ->
        runCatching { n.replace(Regex(rule.substringBefore("=>"), RegexOption.IGNORE_CASE), rule.substringAfter("=>")) }.getOrDefault(n)
    }.trim().ifEmpty { name }

    /** The row's position; "3m from current location" when it was asked from the place; the place itself when all it has is a region, and that is right. */
    private fun point(place: Place, e: JsonElement, r: SourceRules): LatLng? = when {
        r.text("region").isNotEmpty() -> place.location.takeIf { inRegion(place, e.text(r.text("region"))) }
        r.text("regionText").isNotEmpty() -> place.location
        else -> LiveText.point(e, r) ?: e.number(r.text("meters"))?.let { LatLng(place.location.lat + it / 111_195, place.location.lng) }
    }

    private fun phones(place: Place, e: JsonElement, r: SourceRules): List<String> {
        val prefix = r.text("prefix") // Hong Kong's eight digits are nobody's number without it
        return (e.rows(r.text("phones")).mapNotNull { it.str() } + listOfNotNull(e.text(r.text("phone")))).map { prefix + it }
    }

    // ---- the reply

    /** The rows of a reply. A list that is not there is a changed page; an empty one is "not found". */
    private fun rows(body: String, r: SourceRules, page: String): Sequence<JsonElement> = when (r.text("shape$page")) {
        "schema" -> SourceText.schemaBlocks(body).asSequence().filter { it.text("@type") in r.list("types$page") }
        "stream" -> LiveText.rows(body, r.text("json")) // two megabytes: row by row
        "cards" -> body.split(r.text("card")).drop(1).asSequence().map { piece ->
            buildJsonObject { r.list("cardFields").forEach { f -> r.find("card_$f", piece).firstOrNull()?.getOrNull(1)?.let { put(f, it) } } }
        }
        else -> {
            val all = if (r.text("json").isEmpty()) SourceText.json(body) else SourceText.jsonAfter(body, r.text("json"))
            ((if (r.text("rows").isEmpty()) all else all.at(r.text("rows"))) as? JsonArray ?: throw SourceStop(SourceTrouble.BROKEN)).asSequence()
        }
    }

    /** The address of the row's own page, on a host of this site only. */
    private fun ownPage(row: JsonElement, r: SourceRules): String? {
        val url = if (r.text("urlOwn").isNotEmpty()) r.url("urlOwn", "ID" to (LiveText.plain(row, r.text("id")) ?: return null))
        else row.text(r.text("page"))?.let { if (it.startsWith("/")) r.text("base") + it else it } ?: return null
        return url.takeIf { u -> runCatching { URI(u).let { it.scheme == "https" && it.host in r.list("hosts") } }.getOrDefault(false) }
    }

    // ---- the question

    private fun address(p: Place, r: SourceRules): String? {
        val url = r.text("urlFind"); val name = tidy(p.name, r); val d = BOX_DEG
        val lat = p.location.lat; val lng = p.location.lng
        fun deg(v: Double) = String.format(Locale.US, "%.4f", v)
        val parts = mapOf<String, () -> String?>(
            "NAME" to { r.text("charset").let { cs -> if (cs.isEmpty()) name else runCatching { URLEncoder.encode(name, cs).replace("+", "%20") }.getOrNull() } },
            "TOWN" to { town(p.address) }, "ZIP" to { r.find("zip", p.address.orEmpty()).lastOrNull()?.first()?.replace(" ", "") },
            "LAT" to { deg(lat) }, "LNG" to { deg(lng) }, "S" to { deg(lat - d) }, "W" to { deg(lng - d) }, "N" to { deg(lat + d) }, "E" to { deg(lng + d) },
            "SET" to { choice("sets", p.category.orEmpty(), r) },
            "REGION" to { state(p)?.lowercase(Locale.ROOT)?.replace(' ', '-') },
            "SLUG" to { PlaceMatcher.normalizeName(name).split(' ').filter { it.isNotEmpty() && it !in r.list("filler") }.joinToString("-").ifEmpty { null } },
        )
        val used = parts.filterKeys { "{$it}" in url }.mapValues { it.value.invoke() ?: return null }
        return r.url("urlFind", *used.map { it.key to it.value }.toTypedArray())
    }

    /** The first of "pattern=text;pattern=text" whose pattern is in [key]. */
    private fun choice(name: String, key: String, r: SourceRules): String? =
        r.text(name).split(';').firstOrNull { "=" in it && runCatching { Regex(it.substringBefore('='), RegexOption.IGNORE_CASE).containsMatchIn(key) }.getOrDefault(false) }?.substringAfter('=')

    companion object {
        private const val MAX_ROWS = 60
        private const val BOX_DEG = 0.01
        /** States and provinces by their code, as an address has them and a site spells them out. */
        private const val STATES = "AL=Alabama;AK=Alaska;AZ=Arizona;AR=Arkansas;CA=California;CO=Colorado;CT=Connecticut;DE=Delaware;FL=Florida;GA=Georgia;HI=Hawaii;ID=Idaho;IL=Illinois;IN=Indiana;IA=Iowa;KS=Kansas;KY=Kentucky;LA=Louisiana;ME=Maine;MD=Maryland;MA=Massachusetts;MI=Michigan;MN=Minnesota;" +
            "MS=Mississippi;MO=Missouri;MT=Montana;NE=Nebraska;NV=Nevada;NH=New Hampshire;NJ=New Jersey;NM=New Mexico;NY=New York;NC=North Carolina;ND=North Dakota;OH=Ohio;OK=Oklahoma;OR=Oregon;PA=Pennsylvania;RI=Rhode Island;SC=South Carolina;SD=South Dakota;TN=Tennessee;" +
            "TX=Texas;UT=Utah;VT=Vermont;VA=Virginia;WA=Washington;WV=West Virginia;WI=Wisconsin;WY=Wyoming;AB=Alberta;BC=British Columbia;MB=Manitoba;NB=New Brunswick;NL=Newfoundland and Labrador;NS=Nova Scotia;ON=Ontario;PE=Prince Edward Island;QC=Quebec;SK=Saskatchewan"
        private val STATE = Regex("""\b([A-Z]{2}),? +(?:\d{5}\b|[A-Z]\d[A-Z])""")

        /** The town's words out of "Lipová 589/24, 603 00 Brno, Czechia". */
        private fun town(address: String?): String {
            val parts = address.orEmpty().split(',').drop(1)
            return (if (parts.size > 1) parts.dropLast(1) else parts).flatMap { it.trim().split(' ') }.filter { w -> w.isNotEmpty() && w.none { it.isDigit() } && !(w.length == 2 && w.all { it.isUpperCase() }) }.joinToString(" ")
        }

        /** "Colorado" out of "..., Keystone, CO 80435". */
        private fun state(p: Place): String? = STATE.findAll(p.address.orEmpty()).lastOrNull()?.groupValues?.get(1)?.let { code -> STATES.split(";").firstOrNull { it.startsWith("$code=") }?.substringAfter("=") }

        /** The page's region is the place's: its state, its town as the address writes it, or its country. */
        private fun inRegion(p: Place, region: String?): Boolean {
            val said = region?.trim()?.takeIf { it.length >= 2 } ?: return false
            val code = STATE.findAll(p.address.orEmpty()).lastOrNull()?.groupValues?.get(1)
            return listOf(code, state(p), p.countryCode?.let { Locale("", it).getDisplayCountry(Locale.ENGLISH) }).any { said.equals(it, ignoreCase = true) } ||
                (PlaceNames.hasCjk(said) && said in p.address.orEmpty())
        }
    }
}

/** Just Eat's menu: which dishes stand in which section, then the dishes with their lowest price in pounds. Two requests. */
internal object JustEatMenu {
    suspend fun read(name: String, net: SourceNet): List<MenuSection>? {
        val r = net.rules
        if (name.isEmpty()) return null
        val plan = SourceText.json(net.page(r.url("urlMenu", "ID" to name), r.text("markMenu")))
        val items = plan.text(r.text("menuItems")) ?: throw SourceStop(SourceTrouble.BROKEN)
        return sections(plan, SourceText.json(net.page(r.url("urlItems", "ID" to items), r.text("markItems"))), r)
    }

    internal fun sections(plan: JsonElement?, dishes: JsonElement?, r: SourceRules): List<MenuSection> {
        val byId = dishes.rows(r.text("dishes")).mapNotNull { e ->
            val name = e.text(r.text("dishName")) ?: return@mapNotNull null
            val prices = e.rows(r.text("dishSizes")).mapNotNull { it.number(r.text("dishPrice")) }.filter { it in 0.01..1_000.0 }
            val price = prices.minOrNull()?.let { String.format(Locale.UK, "\u00a3%.2f", it) }
            (LiveText.plain(e, r.text("dishId")) ?: return@mapNotNull null) to MenuItem(name, e.text(r.text("dishText")), price)
        }.toMap()
        return (plan.at(r.text("sections")) as? JsonArray).orEmpty().mapNotNull { s ->
            val rows = s.rows(r.text("sectionDishes")).mapNotNull { d -> d.str()?.let { byId[it] } }
            s.text(r.text("sectionName"))?.takeIf { rows.isNotEmpty() }?.let { MenuSection(it, rows) }
        }
    }
}

/** Facts for the About tab out of one row. */
internal object DirectoryFacts {
    private val DAYS = listOf("Sunday") + HoursText.DAYS.dropLast(1)
    private val CLOCK = Regex("([01]\\d|2[0-3]):([0-5]\\d)(?::\\d\\d)?")
    private val STAMP = DateTimeFormatter.ofPattern("M/d/yyyy", Locale.US)

    /** "19:30:00" as "7:30 PM". */
    private fun clock(s: String?): String? = CLOCK.matchEntire(s.orEmpty())?.let { HoursText.clock(it.groupValues[1].toInt() * 3_600 + it.groupValues[2].toInt() * 60) }

    /** Mass times by day, Sunday first, with the month the parish last confirmed them; nothing older than two years. */
    fun mass(e: JsonElement, r: SourceRules, nowMs: Long): SourceFacts? {
        val seen = runCatching { LocalDate.parse(e.text(r.text("seen")).orEmpty().substringBefore(' '), STAMP) }.getOrNull() ?: return null
        val age = nowMs / 86_400_000L - seen.toEpochDay()
        if (age !in -1..r.number("maxDays", 730L)) return null
        val times = e.rows(r.text("times")).filter { it.text(r.text("service")) in r.list("services") }
        val lines = (DAYS + "Weekdays").mapNotNull { day ->
            times.filter { it.text(r.text("day")) == day }.mapNotNull { t ->
                // "First Sunday", "4th Sunday": not every week, so the note stays beside the time.
                clock(t.text(r.text("start")))?.let { c -> (t.text(r.text("start")).orEmpty()) to listOfNotNull(c, t.text(r.text("note"))?.takeIf { it.length <= 30 }?.let { "($it)" }).joinToString(" ") }
            }.sortedBy { it.first }.map { it.second }.distinct().takeIf { it.isNotEmpty() }?.let { "$day: ${it.joinToString(", ")}" }
        }
        return lines.takeIf { it.isNotEmpty() }?.let { SourceFacts("Mass times (MassTimes, ${seen.format(DateTimeFormatter.ofPattern("MMM yyyy", Locale.US))})", it) }
    }

    /** What lifesavers and councils tell about a beach. A 0 there means "not said", so only a yes is taken. */
    fun beach(e: JsonElement, r: SourceRules, nowMs: Long): SourceFacts? {
        val from = clock(e.text(r.text("patrolFrom"))); val to = clock(e.text(r.text("patrolTo")))
        val patrol = if (LiveText.plain(e, r.text("patrolled")) == "true" && from != null && to != null) "Patrolled today $from–$to" else null
        val water = e.number(r.text("water"))?.takeIf { it in 5.0..40.0 }?.let { "Water ${Math.round(it)} °C" }
        val yes = r.text("yes").split(';').filter { e.number(it.substringBefore('=')) == 1.0 }.map { it.substringAfter('=') }
        val lines = listOfNotNull(patrol, water) + e.rows(r.text("hazards")).mapNotNull { it.text(r.text("hazard"))?.let { h -> "Hazard: $h" } }.distinct() + yes
        // Said only when the site says so itself: a missing field is not an unwatched beach.
        val no = if (LiveText.plain(e, r.text("patrolled")) == "false" && e.text(r.text("status")) == r.text("unpatrolled")) listOf("Not patrolled by lifesavers") else emptyList()
        return (lines + no).takeIf { it.isNotEmpty() }?.let { SourceFacts("Beach (BeachSafe)", it) }
    }
}

/** Wikimedia Commons, the last stand-in for photos: pictures taken at the place that name it, each with its author and license. */
object CommonsSource : PlaceReader {
    override val breaker = SourceHealth.Site.COMMONS
    override val label = "Wikimedia Commons"
    override val gives = setOf(SourceNeed.PHOTOS)

    /** Sights, hospitals, schools, churches: a shop's name in a caption is chance. */
    override fun suits(ask: SourceAsk, rules: SourceRules): Boolean = rules.find("kinds", ask.place.category.orEmpty()).isNotEmpty()

    override suspend fun read(place: Place, need: Set<SourceNeed>, net: SourceNet, nowMs: Long): SourcePlace? {
        val r = net.rules
        val all = SourceText.json(net.page(r.url("urlFind", "LAT" to place.location.lat.toString(), "LNG" to place.location.lng.toString()), r.text("mark")))
        if (all == null || all.at(r.text("error")) != null) throw SourceStop(SourceTrouble.BROKEN)
        // Every word of the name, but the town may be left out of the caption.
        val mine = PlaceNames.tokens(place.name).filter { it.length > 1 && it !in r.list("filler") }.toSet()
        val named = (mine - PlaceNames.cityWords(place.address)).takeIf { it.size > 1 } ?: mine
        if (named.isEmpty()) return null
        val shots = (all.at(r.text("rows")) as? JsonObject)?.values.orEmpty().mapNotNull { e ->
            val words = PlaceNames.tokens(r.list("words").mapNotNull { e.text(it) }.joinToString(" ").replace('|', ' ')).toSet()
            val url = SourceCheck.link(e.text(r.text("photo")))
            val author = e.text(r.text("author")); val license = e.text(r.text("license"))
            // No author or no license stated: not ours to show.
            if (url == null || author == null || license == null || e.text(r.text("type")) !in r.list("types") || !words.containsAll(named)) null else url to "${author.take(60)}, $license"
        }.distinctBy { it.first }.take(MAX_PHOTOS)
        return if (shots.isEmpty()) null else SourcePlace(label, photos = shots.map { it.first }, credits = shots.toMap(), readAt = nowMs)
    }

    private const val MAX_PHOTOS = 12
}

/** The directories, one line each. What each may be asked for, and where, stands in [DirectoryDefaults]. */
internal object Directories {
    private val RATED = setOf(SourceNeed.RATING, SourceNeed.PHONE)

    val ALL: List<PlaceReader> = listOf(
        DirectorySource(SourceHealth.Site.JUSTEAT, "Just Eat", setOf(SourceNeed.MENU, SourceNeed.RATING, SourceNeed.REVIEWS), whole = false),
        DirectorySource(SourceHealth.Site.FIRMY, "Firmy.cz", RATED),
        DirectorySource(SourceHealth.Site.CALOO, "Caloo", RATED + SourceNeed.REVIEWS),
        DirectorySource(SourceHealth.Site.JALAN, "Jalan", RATED),
        DirectorySource(SourceHealth.Site.OPENRICE, "OpenRice", RATED + SourceNeed.PHOTOS),
        DirectorySource(SourceHealth.Site.GREATSCHOOLS, "GreatSchools", setOf(SourceNeed.RATING, SourceNeed.REVIEWS), whole = false),
        DirectorySource(SourceHealth.Site.CMS, "Medicare, US government stars", RATED, heavy = false),
        DirectorySource(SourceHealth.Site.ONTHESNOW, "OnTheSnow", setOf(SourceNeed.RATING, SourceNeed.REVIEWS)),
        DirectorySource(SourceHealth.Site.SAFARIBOOKINGS, "SafariBookings", setOf(SourceNeed.RATING)),
        DirectorySource(SourceHealth.Site.MASSTIMES, "MassTimes", setOf(SourceNeed.FACTS), facts = DirectoryFacts::mass),
        DirectorySource(SourceHealth.Site.BEACHSAFE, "BeachSafe", setOf(SourceNeed.FACTS), heavy = false, facts = DirectoryFacts::beach),
        CommonsSource,
    )
}
