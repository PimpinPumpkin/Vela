package app.vela.core.source

import app.vela.core.model.DayBusyness
import app.vela.core.model.HourBusyness
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.PopularTimes
import app.vela.core.model.distanceTo
import app.vela.core.source.SourceText.at
import app.vela.core.source.SourceText.number
import app.vela.core.source.SourceText.rows
import app.vela.core.source.SourceText.text
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/** What an operator says about a place in words of its own, for the card to say in the reader's language. */
enum class CrowdWord { ER_WAIT, BORDER_WAIT, LIFT_WAIT, SEATS_FREE, SEATS_FEW, SEATS_FULL, QUEUE_NORMAL, QUEUE_BUSY, QUEUE_VERY_BUSY, BUSIER, QUIETER, AS_USUAL }

/** One lift with its posted wait. */
data class LiftWait(val name: String, val minutes: Int)

/**
 * More places whose operator counts people or minutes: emergency rooms, border crossings, ski lifts, campus halls, Taipei's sports centers,
 * restaurants on VACAN, London's Tube stations. Same form as [LiveDefaults]. `spots` = "its id=lat,lng", for a list that names
 * its places without a position; `urlSpots` = the operator's own second list that has the positions.
 */
internal object WaitDefaults {
    private const val EMERGENCY = "hospital,emergency,medical cent,health cent,urgent care"

    /** Asked in this order; the first that knows the place is enough. */
    val LIVE = mapOf(
        "erab" to emergency("ERAB", "Alberta Health Services", "www.albertahealthservices.ca", "48.9,-120.1,60.1,-109.9",
            "url" to "https://www.albertahealthservices.ca/Webapps/WaitTimes/api/waittimes/en", "mark" to "\"WaitTime\"", "name" to "Name", "pair" to "GoogleMapsLinkDirection",
            "address" to "Address", "wait" to "WaitTime", "split" to "[;]", "zone" to "America/Edmonton"), // a hospital with two doors has "a[;]b" in every field, the children's one first
        "erbc" to emergency("ERBC", "edwaittimes.ca", "www.edwaittimes.ca", "48.2,-139.1,60.1,-114.0",
            "url" to "https://www.edwaittimes.ca/api/wait-times", "mark" to "\"waitTimeMinutes\"", "name" to "name", "lat" to "latitude", "lng" to "longitude", "address" to "address",
            "phone" to "phone", "wait" to "waitTime.waitTimeMinutes", "ok" to "showWaitTimes=true;status=published", "time" to "waitTime.createdAt", "zone" to "America/Vancouver"),
        "erhk" to emergency("ERHK", "Hospital Authority", "www.ha.org.hk", "22.1,113.8,22.6,114.45",
            "urlSpots" to "https://www.ha.org.hk/opendata/facility-hosp.json", "markSpots" to "\"institution_eng\"", "nameSpots" to "institution_eng", "lat" to "latitude", "lng" to "longitude",
            "url" to "https://www.ha.org.hk/opendata/aed/aedwtdata2-en.json", "mark" to "\"waitTime\"", "name" to "hospName",
            "wait" to "t45p50", // the usual walk-in case (triage 4 and 5): half of them were seen within this
            "time" to "updateTime", "form" to "d/M/yyyy h:mma", "zone" to "Asia/Hong_Kong", "minutes" to "60"),
        "borderus" to mapOf(
            "breaker" to "BORDERUS", "label" to "US Customs and Border Protection", "way" to "border", "hosts" to "bwt.cbp.gov,data.bts.gov",
            "boxes" to "25.8,-117.4,32.9,-97.1;41.6,-83.3,47.6,-66.9;46.2,-124,49.3,-83.3", "names" to "border,port of entry,bridge,crossing,customs,tunnel",
            // The waits name the port by number; the department of transportation has the position of each port.
            "urlSpots" to "https://data.bts.gov/resource/keg4-3bc2.json?\$select=port_code,latitude,longitude&\$group=port_code,latitude,longitude&\$limit=500", "markSpots" to "\"port_code\"",
            "idSpots" to "port_code", "twins" to "3801=3800,2301=5355", "lat" to "latitude", "lng" to "longitude", "meters" to "30000",
            "url" to "https://bwt.cbp.gov/api/waittimes", "mark" to "\"port_number\"", "id" to "port_number", "name" to "crossing_name", "port" to "port_name", "clock" to "time",
            "lane" to "passenger_vehicle_lanes.standard_lanes", "wait" to "delay_minutes", "time" to "update_time", "ok" to "port_status=Open", "minutes" to "75", "say" to "BORDER_WAIT",
        ),
        "borderhk" to mapOf(
            "breaker" to "BORDERHK", "label" to "Immigration Department", "hosts" to "secure1.info.gov.hk", "boxes" to "22.2,113.9,22.6,114.3", "meters" to "450",
            "names" to "control point,boundary,port,checkpoint,口岸,管制站", "url" to "https://secure1.info.gov.hk/immd/mobileapps/2bb9ae17/data/CPQueueTimeR.json", "mark" to "\"arrQueue\"",
            "spots" to "HYW=22.5523,114.1538;HZM=22.3179,113.9541;LMC=22.5094,114.074;LSC=22.5153,114.0656;LWS=22.5297,114.1138;MKT=22.5374,114.1287;SBC=22.5014,113.9457;STK=22.5492,114.2233",
            "byKey" to "1", "level" to "depQueue", "levels" to "0=QUEUE_NORMAL,1=QUEUE_BUSY,2=QUEUE_VERY_BUSY", "zone" to "Asia/Hong_Kong", // 99 = closed
        ),
        "taipei" to mapOf(
            "breaker" to "TAIPEISPORT", "label" to "Taipei City Sports Centers", "hosts" to "booking-tpsc.sporetrofit.com", "boxes" to "24.95,121.45,25.22,121.67",
            "names" to "sports cent,sport cent,運動中心,运动中心", "meters" to "200", "url" to "https://booking-tpsc.sporetrofit.com/Home/loadLocationPeopleNum#{}", "mark" to "\"locationPeopleNums\"",
            "spots" to "BTSC=25.1166,121.5098;DASC=25.0207,121.546;DTSC=25.0653,121.5164;JJSC=25.0383,121.5196;NGSC=25.0489,121.5819;NHSC=25.0782,121.5751;SSSC=25.0488,121.5503;WSSC=24.9969,121.5594;XYSC=25.0317,121.5668",
            "id" to "LID", "name" to "LID", "people" to "swPeopleNum,gymPeopleNum", "room" to "swMaxPeopleNum,gymMaxPeopleNum", "zone" to "Asia/Taipei",
        ),
        "waitz" to mapOf(
            "breaker" to "WAITZ", "label" to "Waitz", "hosts" to "waitz.io", "boxes" to "32.8,-120,34.5,-117.1", "meters" to "2200",
            "kinds" to "librar,gym,fitness,recreation,university,cafe,coffee,restaurant,climbing", "url" to "https://waitz.io/live/{ID}", "mark" to "\"busyness\"",
            "spots" to "ucsd=32.8801,-117.234;ucsb=34.414,-119.8489", "name" to "name", "people" to "people", "room" to "capacity", "ok" to "isOpen=true;isAvailable=true", "zone" to "America/Los_Angeles",
        ),
        "vacan" to mapOf(
            "breaker" to "VACAN", "label" to "VACAN", "way" to "vacancy", "hosts" to "vshield.vacan.com", "boxes" to "30.9,129.4,45.6,145.9", "heavy" to "1",
            "kinds" to "restaurant,cafe,coffee,bar,bakery,izakaya,ramen,food,noodle,sushi",
            "urlList" to "https://vshield.vacan.com/adapter.api/v1/places?language=en&baseLocation={LAT},{LNG}&radius=1&unixtime={DAY}&countryName=jp", "markList" to "\"placeIdHash\"",
            "id" to "placeIdHash", "name" to "name", "lat" to "location.lat", "lng" to "location.lng", "phone" to "tel",
            "url" to "https://vshield.vacan.com/adapter.api/v1/places/{ID}/vacancy?language=en&target=portal", "mark" to "\"status\"",
            "level" to "status", "levels" to "vacancy=SEATS_FREE,crowded=SEATS_FEW,busy=SEATS_FULL", "zone" to "Asia/Tokyo",
        ),
        "ski" to mapOf(
            "breaker" to "VAILRESORTS", "label" to "Vail Resorts", "way" to "ski", "kinds" to "ski,snowboard", "meters" to "6000",
            "hosts" to listOf("vail", "beavercreek", "breckenridge", "keystoneresort", "parkcitymountain", "skiheavenly", "kirkwood", "northstarcalifornia", "whistlerblackcomb", "stowe", "mountsnow").joinToString(",") { "www.$it.com" },
            "spots" to "vail=39.6403,-106.3742;beavercreek=39.6042,-106.5165;breckenridge=39.4805,-106.0666;keystoneresort=39.605,-105.9516;parkcitymountain=40.6514,-111.508;skiheavenly=38.9569,-119.9426;" +
                "kirkwood=38.685,-120.0652;northstarcalifornia=39.2746,-120.1211;whistlerblackcomb=50.1149,-122.9486;stowe=44.5303,-72.7814;mountsnow=42.9602,-72.9204",
            "url" to "https://www.{ID}.com/the-mountain/mountain-conditions/terrain-and-lift-status.aspx", "mark" to "TerrainStatusFeed =", "time" to "Date", "lifts" to "Lifts", "name" to "Name",
            "ok" to "Status=1", "wait" to "WaitTimeInMinutes", "timeoutMs" to "8000",
        ),
    )

    val STATIONS = mapOf(
        "tfl" to mapOf(
            "breaker" to "TFL", "label" to "Transport for London", "hosts" to "api.tfl.gov.uk", "boxes" to "51.28,-0.62,51.72,0.26", "digits" to "4", "meters" to "350",
            "kinds" to "subway,metro,underground,tube station,train station,transit station",
            "urlNear" to "https://api.tfl.gov.uk/StopPoint?lat={LAT}&lon={LNG}&stopTypes=NaptanMetroStation&radius=350", "markNear" to "\"stopPoints\"", "rows" to "stopPoints", "id" to "naptanId",
            "name" to "commonName", "lat" to "lat", "lng" to "lon",
            "urlWeek" to "https://api.tfl.gov.uk/crowding/{ID}", "markWeek" to "\"daysOfWeek\"", "week" to "daysOfWeek", "day" to "dayOfWeek", "bands" to "timeBands", "band" to "timeBand", "share" to "percentageOfBaseLine",
            "url" to "https://api.tfl.gov.uk/crowding/{ID}/Live", "mark" to "\"dataAvailable\"", "now" to "percentageOfBaseline", "time" to "timeUtc", "zone" to "Europe/London",
        ),
    )

    private fun emergency(breaker: String, label: String, host: String, boxes: String, vararg more: Pair<String, String>) = mapOf(
        "breaker" to breaker, "label" to label, "hosts" to host, "boxes" to boxes, "kinds" to EMERGENCY, "say" to "ER_WAIT", *more,
    )

    val ALL = LIVE + STATIONS
}

internal object WaitReaders {
    private const val DAY_MS = 86_400_000L
    private val PAIR = Regex("""(-?\d{1,3}\.\d+),\s*(-?\d{1,3}\.\d+)""")
    private val HOURS = Regex("""(\d+(?:\.\d+)?) ?h""")
    private val MINUTES = Regex("""(\d+) ?min""")
    private val CLOCK = Regex("""(\d{1,2}):(\d\d) (am|pm)|(noon)|(midnight)""", RegexOption.IGNORE_CASE)
    private val STATION = Regex("(?i) (underground |tube |metro |subway )?station$|\\(.*\\)")
    private val COMMON = setOf("bridge", "international", "port", "of", "entry", "the", "border", "crossing", "facility", "ssm")
    private val DAYS = listOf("MON", "TUE", "WED", "THU", "FRI", "SAT", "SUN")

    suspend fun read(ask: LiveAsk, place: Place): Crowd? = when (ask.rules.text("way")) {
        "ski" -> lifts(ask, place)
        "vacancy" -> vacancy(ask, place)
        "border" -> border(ask, place)
        else -> counted(ask, place)
    }

    /** Every object below [e] that has the field [key]: these lists stand at a different depth in each reply. */
    private fun objects(e: JsonElement?, key: String): List<JsonObject> = when (e) {
        is JsonObject -> if (key in e) listOf(e) else e.values.flatMap { objects(it, key) }
        is JsonArray -> e.flatMap { objects(it, key) }
        else -> emptyList()
    }

    /** "1 hr 3 min", "1.5 hours", "25 minutes" or a plain number of minutes; anything else is no wait. */
    internal fun minutes(s: String?): Int? {
        val t = s?.trim()?.lowercase() ?: return null
        t.toDoubleOrNull()?.let { return it.takeIf { m -> m in 0.0..1_440.0 }?.roundToInt() }
        val h = HOURS.find(t)?.groupValues?.get(1)?.toDoubleOrNull(); val m = MINUTES.find(t)?.groupValues?.get(1)?.toDoubleOrNull()
        return if (h == null && m == null) null else ((h ?: 0.0) * 60 + (m ?: 0.0)).roundToInt().takeIf { it in 0..1_440 }
    }

    /** The id of the listed spot next to [place], for a list that has no positions of its own. */
    private fun spot(r: SourceRules, place: Place): String? = r.text("spots").split(';').mapNotNull { s ->
        val (id, lat, lng) = s.split('=', ',').takeIf { it.size == 3 } ?: return@mapNotNull null
        id to place.location.distanceTo(LatLng(lat.toDouble(), lng.toDouble()))
    }.minByOrNull { it.second }?.takeIf { it.second <= r.number("meters", 300L) }?.first

    private fun part(s: String?, r: SourceRules) = s?.let { if (r.text("split").isEmpty()) it else it.substringAfterLast(r.text("split")) }

    private fun hit(e: JsonElement, r: SourceRules, name: String): SourceHit {
        val at = e.text(r.text("pair"))?.let { PAIR.find(it) }?.destructured?.let { (a, b) -> LatLng(a.toDouble(), b.toDouble()) } ?: LiveText.point(e, r)
        return SourceHit(part(e.text(name), r).orEmpty(), at, e.text(r.text("address")), listOfNotNull(e.text(r.text("phone"))))
    }

    private suspend fun counted(ask: LiveAsk, place: Place): Crowd? {
        val r = ask.rules; val name = r.text("name"); val names = r.text("nameSpots")
        val spot = spot(r, place)
        if (spot == null && r.text("spots").isNotEmpty()) return null
        val listed = if (names.isEmpty()) null else ask.reply(r.text("urlSpots"), 30 * DAY_MS, r.text("markSpots")) { body, _ ->
            objects(SourceText.json(body), names).ifEmpty { null }?.let { all -> listOf(SourceMatch.best(place, all) { hit(it, r, names) }?.text(names)) }
        }?.first() ?: return null
        return ask.reply(r.url("url", "ID" to spot.orEmpty()), ask.keep(5)) { body, at ->
            val top = SourceText.json(body)
            val rows = if (r.text("byKey") == "1") listOfNotNull(top.at(spot.orEmpty())) else objects(top, name)
            val mine = when {
                r.text("byKey") == "1" -> rows.firstOrNull()
                r.text("id").isNotEmpty() -> rows.firstOrNull { LiveText.plain(it, r.text("id")) == spot }
                listed != null -> rows.firstOrNull { it.text(name) == listed }
                spot != null -> rows.firstOrNull { PlaceMatcher.nameScore(place.name, it.text(name).orEmpty()) > 0.0 } // a hall of the campus at that spot
                else -> SourceMatch.best(place, rows) { hit(it, r, name) }
            }
            if (rows.isEmpty()) null else listOf(mine?.let { say(it, top, r, place, at) })
        }?.first()
    }

    /** What one row says: minutes of wait, people of so many (nobody at all = closed, or the counter is), or a level in words. */
    private fun say(e: JsonElement, top: JsonElement?, r: SourceRules, place: Place, at: Long): Crowd? {
        if (!LiveText.holds(e, r.text("ok"))) return null
        if (r.text("time").isNotEmpty() && at - (time(e.at(r.text("time")) ?: top.at(r.text("time")), r) ?: return null) !in -300_000L..r.number("minutes", 40L) * 60_000L) return null
        val level = LiveText.plain(e, r.text("level"))
        val word = r.list("levels").firstOrNull { it.substringBefore('=') == level }?.substringAfter('=')
        val people = r.list("people").sumOf { e.number(it) ?: return null }; val room = r.list("room").sumOf { e.number(it) ?: return null }
        return when {
            word != null -> Crowd(r.key, r.text("label"), null, null, null, at, CrowdWord.valueOf(word))
            room >= 10 && people in 1.0..room * 1.5 -> Crowd(r.key, r.text("label"), (people * 100 / room).roundToInt(), people.roundToInt(), null, at)
            else -> waited(minutes(part(LiveText.plain(e, r.text("wait")), r)), r, at)
        }
    }

    private fun waited(min: Int?, r: SourceRules, at: Long): Crowd? = min?.let { Crowd(r.key, r.text("label"), null, null, it, at, CrowdWord.valueOf(r.text("say"))) }

    private fun time(e: JsonElement?, r: SourceRules): Long? = if (r.text("form").isEmpty()) LiveText.time(e, r.text("zone"), local = false) else runCatching {
        LocalDateTime.parse(SourceCheck.text((e as? JsonPrimitive)?.content), DateTimeFormatter.ofPattern(r.text("form"), Locale.US)).atZone(ZoneId.of(r.text("zone"))).toInstant().toEpochMilli()
    }.getOrNull()

    /** The port next to the place, and of its crossings the one whose own words all stand in the place's name; a wait measured over an hour ago is not live. */
    private suspend fun border(ask: LiveAsk, place: Place): Crowd? {
        val r = ask.rules
        val ports = ask.reply(r.text("urlSpots"), 30 * DAY_MS, r.text("markSpots")) { body, _ ->
            objects(SourceText.json(body), r.text("idSpots")).ifEmpty { null }?.filter { p -> LiveText.point(p, r)?.let { it.distanceTo(place.location) <= r.number("meters", 30_000L) } == true }?.mapNotNull { it.text(r.text("idSpots")) }
        }.orEmpty().let { own -> own + r.list("twins").filter { it.substringBefore('=') in own }.map { it.substringAfter('=') } } // Detroit's and Brownsville's bridges run under a second number
        if (ports.isEmpty()) return null
        val mine = words(place.name)
        return ask.reply(r.text("url"), ask.keep(5)) { body, at ->
            val here = LiveText.rows(body, "^").filter { row -> ports.any { LiveText.plain(row, r.text("id"))?.startsWith(it) == true } }.toList()
            fun fits(name: String?) = words(name).let { it.isNotEmpty() && mine.containsAll(it) }
            val row = here.filter { fits(it.text(r.text("name"))) }.maxByOrNull { words(it.text(r.text("name"))).size }
                ?: here.filter { it.text(r.text("name")) == null && fits(it.text(r.text("port"))) && LiveText.plain(it.at(r.text("lane")), r.text("wait")).orEmpty().isNotEmpty() }.singleOrNull()
            listOf(row?.takeIf { LiveText.holds(it, r.text("ok")) }?.let { crossing(it, r, at) })
        }?.first()
    }

    private fun words(s: String?) = PlaceMatcher.normalizeName(s.orEmpty()).split(' ').filter { it.isNotEmpty() && it !in COMMON }.toSet()

    /** "At 5:57 pm EST" beside the port's own clock ("18:05:24"), both of that day. */
    private fun crossing(e: JsonElement, r: SourceRules, at: Long): Crowd? {
        val lane = e.at(r.text("lane"))
        val (h, m, half, noon, midnight) = CLOCK.find(lane.text(r.text("time")) ?: return null)?.destructured ?: return null
        val measured = if (noon.isNotEmpty()) 720 else if (midnight.isNotEmpty()) 0 else (h.toInt() % 12 + if (half.equals("pm", true)) 12 else 0) * 60 + m.toInt()
        val clock = LiveText.plain(e, r.text("clock"))?.let { runCatching { LocalTime.parse(it) }.getOrNull() } ?: return null
        val age = Math.floorMod(clock.hour * 60 + clock.minute - measured, 1_440)
        if (age > r.number("minutes", 75L)) return null
        // The card says when it was measured, not when it was read.
        return waited(minutes(LiveText.plain(lane, r.text("wait"))), r, at)?.copy(measuredMs = at - age * 60_000L)
    }

    private suspend fun vacancy(ask: LiveAsk, place: Place): Crowd? {
        val r = ask.rules; val day = ask.now() / DAY_MS * 86_400
        val id = ask.reply(ask.url("urlList", place.location, "DAY" to "$day"), DAY_MS, r.text("markList")) { body, _ ->
            objects(SourceText.json(body), r.text("id")).ifEmpty { null }?.let { all -> listOf(SourceMatch.best(place, all) { hit(it, r, r.text("name")) }?.text(r.text("id"))) }
        }?.first() ?: return null
        return ask.reply(r.url("url", "ID" to id), ask.keep(5)) { body, at ->
            objects(SourceText.json(body), r.text("level")).ifEmpty { null }?.let { all -> listOf(all.firstOrNull { it.text(r.text("id")) == id }?.let { say(it, null, r, place, at) }) }
        }?.first()
    }

    /** The lifts that run now with a posted wait, and their mean; under three say nothing about a mountain. */
    private suspend fun lifts(ask: LiveAsk, place: Place): Crowd? {
        val r = ask.rules
        val id = spot(r, place) ?: return null
        return ask.reply(r.url("url", "ID" to id), ask.keep(5)) { body, at ->
            val feed = SourceText.jsonAfter(body, r.text("mark"))
            val all = feed.rows(r.text("lifts")).ifEmpty { return@reply null }
            val read = feed.text(r.text("time"))?.filter { it.isDigit() }?.toLongOrNull() ?: return@reply null
            val waits = all.filter { LiveText.holds(it, r.text("ok")) }.mapNotNull { l -> l.number(r.text("wait"))?.takeIf { it in 0.0..180.0 }?.let { w -> l.text(r.text("name"))?.let { LiftWait(it, w.toInt()) } } }.sortedByDescending { it.minutes }
            val mean = waits.map { it.minutes }.average()
            listOf(if (waits.size < 3 || at - read !in -300_000L..1_800_000L) null else Crowd(r.key, r.text("label"), null, null, mean.roundToInt(), at, CrowdWord.LIFT_WAIT, waits))
        }?.first()
    }

    class Station(val week: PopularTimes, val now: Crowd?)

    /** A Tube station's usual week (shares of a fixed baseline, drawn against its own busiest hour) and how it is now against the same quarter of an hour of that week. */
    suspend fun station(ask: LiveAsk, place: Place): Station? {
        val r = ask.rules
        fun core(s: String?) = s.orEmpty().replace(STATION, "").trim()
        val id = ask.reply(ask.url("urlNear", place.location), 30 * DAY_MS, r.text("markNear")) { body, _ ->
            val all = SourceText.json(body)?.takeIf { it.at(r.text("rows")) is JsonArray } ?: return@reply null
            listOf(all.rows(r.text("rows")).firstOrNull { s -> (LiveText.point(s, r)?.distanceTo(place.location) ?: 1e9) <= r.number("meters", 350L) && PlaceMatcher.nameScore(core(place.name), core(s.text(r.text("name")))) > 0.0 }?.text(r.text("id")))
        }?.first() ?: return null
        val week = ask.reply(r.url("urlWeek", "ID" to id), 7 * DAY_MS, r.text("markWeek")) { body, _ -> quarters(SourceText.json(body), r) } ?: return null
        val hours = week.map { d -> d.chunked(4).map { it.average() } }
        val top = hours.maxOf { it.max() }.takeIf { it > 0 } ?: return null
        val usual = PopularTimes(hours.mapIndexed { i, d -> DayBusyness(i + 1, d.mapIndexed { h, v -> HourBusyness(h, (v / top * 100).roundToInt()) }) })
        val now = ask.reply(r.url("url", "ID" to id), ask.keep(5)) { body, _ ->
            val e = SourceText.json(body); val share = e.number(r.text("now")); val at = LiveText.time(e.at(r.text("time")), "", local = false)
            if (e == null) return@reply null
            if (LiveText.plain(e, "dataAvailable") != "true" || share == null || share !in 0.0..3.0 || at == null) return@reply listOf<Crowd?>(null)
            val t = java.time.Instant.ofEpochMilli(at).atZone(ZoneId.of(r.text("zone")))
            val normal = week[t.dayOfWeek.value - 1][t.hour * 4 + t.minute / 15]
            val word = if (share > normal * 1.25 + 0.02) CrowdWord.BUSIER else if (share < normal * 0.75 - 0.02) CrowdWord.QUIETER else CrowdWord.AS_USUAL
            listOf(Crowd(r.key, r.text("label"), null, null, null, at, word))
        }?.first()
        return Station(usual, now)
    }

    /** Monday to Sunday, 96 shares a day. */
    private fun quarters(e: JsonElement?, r: SourceRules): List<List<Double>>? = DAYS.map { d ->
        val bands = e.rows(r.text("week")).singleOrNull { it.text(r.text("day")) == d }.rows(r.text("bands")).sortedBy { it.text(r.text("band")) }
        if (bands.size != 96) return null
        bands.mapIndexed { i, b ->
            if (b.text(r.text("band"))?.startsWith("%02d:%02d".format(Locale.ROOT, i / 4, i % 4 * 15)) != true) return null
            b.at(r.text("share")).num()?.takeIf { it in 0.0..3.0 } ?: return null
        }
    }
}
