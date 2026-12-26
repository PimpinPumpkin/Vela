package app.vela.core.source

import app.vela.core.model.Place
import app.vela.core.model.distanceTo
import app.vela.core.source.SourceText.at
import app.vela.core.source.SourceText.number
import app.vela.core.source.SourceText.rows
import app.vela.core.source.SourceText.text
import app.vela.core.util.PlaceNames
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import java.text.Normalizer
import java.time.Instant
import java.time.ZoneId

/**
 * Opening hours out of the directory of one country, asked last. Each has the week twice, for machines and in the table people read: both have to
 * say the same. [known] is what the place must bring along for a question: a town, or a phone.
 */
abstract class HoursDirectory : PlaceReader {
    override val gives = setOf(SourceNeed.HOURS)
    override fun suits(ask: SourceAsk, rules: SourceRules): Boolean =
        LiveText.inBoxes(rules.text("boxes"), ask.place.location) && known(ask.place, rules)

    protected abstract fun known(place: Place, r: SourceRules): Boolean

    protected fun town(place: Place, r: SourceRules): List<String>? = r.find("town", place.address.orEmpty()).firstOrNull()

    protected fun answer(hours: List<String>, nowMs: Long, ofWeek: Boolean = false): SourcePlace? =
        if (hours.isEmpty()) null else SourcePlace(label, hours = hours, hoursOfWeek = ofWeek, readAt = nowMs)

    protected fun table(r: SourceRules, body: String, from: Int = 0): List<String>? =
        r.find("tableRow", body).drop(from).take(r.number("tableRows", 70).toInt()).takeIf { from == 0 || it.size == 7 }?.let { rows -> SourceHours.ofTable(rows.map { it[1] to it[2] }, r.list("days")) }

    /** The schema.org entries, also those inside a `@graph`. */
    protected fun entries(body: String): List<JsonElement> = SourceText.schemaBlocks(body).flatMap { b -> b.rows("@graph").ifEmpty { listOf(b) } }

    companion object {
        private val MARKS = Regex("\\p{Mn}+")

        /** "Karmarschstr. 21" and "Karmarschstraße 21, 30159 Hannover": the same street and number, where the number stands behind the street. */
        internal fun sameHouse(a: String?, b: String?): Boolean {
            fun key(s: String?) = s?.substringBefore(',')?.lowercase()?.replace("ß", "ss")?.replace("strasse", "str")?.filter { it.isLetterOrDigit() }
                ?.takeIf { k -> k.any { it.isDigit() } && k.any { it.isLetter() } }
            return key(a)?.let { it == key(b) } == true
        }

        /** "Café 't Hoekje" as such a site writes it in an address: "Cafe-t-Hoekje". */
        internal fun slug(s: String): String = MARKS.replace(Normalizer.normalize(s, Normalizer.Form.NFD), "").replace(Regex("[^A-Za-z0-9]+"), "-").trim('-')
    }
}

/** Gelbe Seiten, Germany: the shop by name and postal code, then its page. */
object GelbeSeitenSource : HoursDirectory() {
    override val breaker = SourceHealth.Site.GELBESEITEN
    override val label = "Gelbe Seiten"

    override fun known(place: Place, r: SourceRules) = town(place, r) != null

    override suspend fun read(place: Place, need: Set<SourceNeed>, net: SourceNet, nowMs: Long): SourcePlace? {
        val r = net.rules
        val where = town(place, r)?.getOrNull(1) ?: return null
        val list = net.page(r.url("urlFind", "NAME" to place.name, "WHERE" to where), r.text("mark"), mayMiss = true) ?: return null
        // The list gives no position: a branch is this one by its phone or by street and number, and only one with hours is worth its page.
        val row = r.find("row", list).filter { (_, _, name, address, rest) ->
            rest.contains(r.text("rowHours")) && PlaceNames.agree(place.name, SourceCheck.text(name)) &&
                (HoursDirectory.sameHouse(place.address, SourceCheck.text(address)) || PlaceMatcher.samePhone(place.phone, r.find("rowPhone", rest).firstOrNull()?.getOrNull(1)?.trim()))
        }.maxWithOrNull(compareBy<List<String>>({ PlaceMatcher.nameScore(place.name, it[2]) }, { -it[2].length })) ?: return null
        val body = net.page(r.url("urlPlace", "ID" to row[1]), r.text("mark"), mayMiss = true) ?: return null
        val b = entries(body).firstOrNull { it.at(r.text("hours")) != null } ?: return null
        val at = hit(b, r).at ?: return null
        if (place.location.distanceTo(at) > SourceMatch.WIDE_M) return null
        val said = SourceHours.ofTable(b.rows(r.text("hours")).mapNotNull { it.str() }.map { it.substringBefore(' ') to it.substringAfter(' ', "") }, r.list("days"))
        return answer(SourceHours.agree(said, table(r, body)), nowMs)
    }
}

/** YellowPages.ca, Canada: the shop by name and town, then its page. */
object YellowPagesSource : HoursDirectory() {
    override val breaker = SourceHealth.Site.YELLOWPAGES
    override val label = "YellowPages.ca"

    override fun known(place: Place, r: SourceRules) = town(place, r) != null

    override suspend fun read(place: Place, need: Set<SourceNeed>, net: SourceNet, nowMs: Long): SourcePlace? {
        val r = net.rules
        val (_, city, province) = town(place, r) ?: return null
        val list = net.page(r.url("urlFind", "NAME" to place.name, "WHERE" to "${city.trim()} $province"), r.text("mark"), mayMiss = true) ?: return null
        val rows = entries(list).flatMap { it.rows(r.text("rows")) }.mapNotNull { it.at(r.text("rowItem")) }
        val page = SourceMatch.best(place, rows) { hit(it, r) }?.text(r.text("rowLink"))?.let { r.find("link", it).firstOrNull()?.getOrNull(1) } ?: return null
        val body = net.page(r.text("urlPlace") + page, r.text("mark"), mayMiss = true) ?: return null
        val b = entries(body).firstOrNull { it.at(r.text("hours")) != null } ?: return null
        return answer(SourceHours.agree(SourceHours.ofSchema(b.rows(r.text("hours"))), table(r, body)), nowMs)
    }
}

/**
 * local.ch, Switzerland, by the shop's phone number: 15 of 16 numbers led to the shop, where its name and town found none of 15. Hours the site
 * guessed by itself ("AiGeneratedOpeningHours", every second shop) are not taken, only those the shop gave.
 */
object LocalChSource : HoursDirectory() {
    override val breaker = SourceHealth.Site.LOCALCH
    override val label = "local.ch"
    private val ESCAPED = Regex("""\\(["\\/])""")

    /** A French number has ten digits too, but a French address a postal code of five. */
    override fun known(place: Place, r: SourceRules) = phone(place) != null && r.find("abroad", place.address.orEmpty()).isEmpty()

    private fun phone(place: Place): String? = place.phone?.filter { it.isDigit() || it == '+' }?.replace(Regex("^(\\+|00)41"), "0")?.takeIf { it.matches(Regex("0\\d{9}")) }

    override suspend fun read(place: Place, need: Set<SourceNeed>, net: SourceNet, nowMs: Long): SourcePlace? {
        val r = net.rules
        val list = plain(net.page(r.url("urlFind", "PHONE" to (phone(place) ?: return null)), r.text("mark"), mayMiss = true) ?: return null)
        val rows = r.find("entry", list).mapNotNull { m -> list.indexOf(m[0]).takeIf { it >= 0 }?.let { SourceText.jsonAfter(list.substring(it), r.text("entryMark")) } }
        val row = SourceMatch.best(place, rows) { e ->
            val h = hit(e, r); SourceHit(h.name, h.at, h.address, e.rows(r.text("contacts")).mapNotNull { SourceCheck.phone(it.text(r.text("contact"))) })
        }?.takeIf { it.text(r.text("kind")) == r.text("kindGiven") } ?: return null
        val page = r.find("link", list, Regex.escape(row.text(r.text("id")) ?: return null)).firstOrNull()?.getOrNull(1) ?: return null
        val body = net.page(r.text("urlPlace") + page, r.text("markPlace"), mayMiss = true) ?: return null
        val b = entries(body).firstOrNull { it.at(r.text("hours")) != null } ?: return null
        val week = SourceHours.ofClockWeek((SourceText.jsonAfter(plain(body), r.text("week")) as? JsonArray).orEmpty(), r)
        return answer(SourceHours.agree(SourceHours.ofSchema(b.rows(r.text("hours"))), week), nowMs)
    }

    /** The page's data stands in it as a string in a script. */
    private fun plain(body: String): String = body.replace(ESCAPED) { it.groupValues[1] }
}

/** openingstijden.nl, the Netherlands: the shop's page straight from its name, town and street. Shows this week's hours, holidays included. */
object OpeningstijdenSource : HoursDirectory() {
    override val breaker = SourceHealth.Site.OPENINGSTIJDEN
    override val label = "Openingstijden.nl"

    override fun known(place: Place, r: SourceRules) = town(place, r) != null && place.address.orEmpty().substringBefore(',').any { it.isDigit() }

    override suspend fun read(place: Place, need: Set<SourceNeed>, net: SourceNet, nowMs: Long): SourcePlace? {
        val r = net.rules
        val city = town(place, r)?.getOrNull(1)?.trim() ?: return null
        val name = place.name.removeSuffix(city).trim().ifEmpty { place.name } // "Suitable Utrecht" is "Suitable" there
        val parts = listOf("NAME" to name, "TOWN" to city, "STREET" to place.address.orEmpty().substringBefore(',')).map { (k, v) -> k to slug(v).ifEmpty { return null } }
        // An unknown shop is a page without one, with status 200.
        val body = net.page(r.url("urlPlace", *parts.toTypedArray()), r.text("mark"), mayMiss = true) ?: return null
        val b = entries(body).firstOrNull { it.at(r.text("hours")) != null } ?: return null
        val h = hit(b, r)
        if (listOf(place.name, name).none { SourceMatch.score(place.copy(name = it), h) > 0.0 }) return null
        val week = SourceHours.agree(SourceHours.ofSchema(b.rows(r.text("hours"))), table(r, body))
        // The days of this week that are over come from its table of the next week.
        val today = Instant.ofEpochMilli(nowMs).atZone(ZoneId.of("Europe/Amsterdam")).dayOfWeek.value - 1
        val next = table(r, body, from = 7) ?: return answer(week, nowMs, ofWeek = true)
        return answer(week.mapIndexed { i, l -> if (i < today) next[i] else l }, nowMs, ofWeek = true)
    }
}
