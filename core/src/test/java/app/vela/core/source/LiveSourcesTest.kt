package app.vela.core.source

import app.vela.core.config.Calibration
import app.vela.core.model.DayBusyness
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.source.SourceHealth.Site as Source
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Instant

/** Recorded replies, cut to a few rows (`source/live/`), read for a place near one of their rows; then damaged, refused and offline. */
class LiveSourcesTest {
    @get:Rule val tmp = TemporaryFolder()
    private var now = 0L

    private val ORDER = listOf("Regular", "Midgrade", "Premium", "Diesel", "E10")

    @Before fun fresh() = SourceHealth.reset()

    private fun res(name: String) = checkNotNull(javaClass.getResource("/source/$name")) { name }.readText()

    /**
     * [files] = "part of the address>file"; anything else answers 404. [want] = what a person reads in them: for the usual week "day.hour=percent",
     * for a crowd "site, people, percent", for fuel the prices, for parking "name, price, free/total" of every car park.
     */
    private inner class Case(val key: String, at: String, files: String, val want: String, val name: String, val lat: Double, val lng: Double, val category: String = "", val address: String? = null, val phone: String? = null) {
        val at = Instant.parse("2026-12-22T${at}Z").toEpochMilli()
        val place get() = Place("p", name, LatLng(lat, lng), category = category, address = address, phone = phone)
        val web: Map<String, String> = files.split(' ').associate { it.substringBefore('>') to res("live/" + it.substringAfter('>')) }

        fun read(web: Map<String, String> = this.web, dir: File = tmp.newFolder(), cal: Calibration = Calibration.DEFAULT): String {
            SourceHealth.reset()
            now = this.at
            return ask(web, dir, cal)
        }

        fun ask(web: Map<String, String>, dir: File, cal: Calibration = Calibration.DEFAULT, answer: ((String) -> SourceAnswer)? = null): String = runBlocking {
            val s = LiveSources({ url, _ -> answer?.invoke(url) ?: web.entries.firstOrNull { it.key in url }.let { SourceAnswer.Page(if (it == null) 404 else 200, "", it?.value.orEmpty()) } }, dir, { now }, { cal })
            when {
                key.startsWith("park") || key == "spothero" -> s.parking(place.location).joinToString("; ") { o -> "${o.name}, ${o.booking ?: o.hourly ?: "-"}, ${o.free ?: "-"}/${o.total ?: "-"}" }
                key.startsWith("fuel") || key.startsWith("petrol") -> s.pumps(place.location)?.let { p -> pumpAt(place, p.stations) }?.prices.orEmpty().sortedBy { ORDER.indexOf(it.name) }.joinToString(" ") { "${it.name}=${it.text()}" }
                key == "yandexweek" -> s.week(place)?.let { p -> want.split(", ").joinToString(", ") { w -> w.substringBefore('=') + "=" + value(p.times.days, w) } }.orEmpty()
                else -> s.crowd(place)?.let { c -> listOfNotNull(c.label, c.people?.let { "$it people" }, c.percent?.let { "$it%" }, c.waitMin?.let { "$it min" }).joinToString(", ") }.orEmpty()
            }
        }

        private fun value(days: List<DayBusyness>, w: String): Int =
            w.substringBefore('=').split('.').let { (d, h) -> days.first { it.dayOfWeek == d.toInt() }.hours.first { it.hour == h.toInt() }.occupancy }
    }

    private val cases by lazy {
        val yandex = "17:20:00"; val five = "16:30:00"; val late = "17:18:30"
        listOf(
            Case("yandexweek", yandex, "yandex.com>week_tr.html", "1.12=37, 1.13=45, 5.19=75, 6.21=100, 2.5=0", "India Gate", 41.03530, 28.98480, "Indian restaurant"),
            Case("yandexweek", yandex, "yandex.com>week_ge.html", "1.9=35, 5.18=100", "Coffee Lair", 41.71410, 44.80270, "Cafe"),
            Case("yandexweek", yandex, "yandex.com>week_kz.html", "1.8=63, 1.9=91, 4.18=100", "Traveler's Coffee", 43.22660, 76.95130, "Coffee shop"),
            Case("yandexweek", yandex, "yandex.com>week_ae.html", "1.0=31, 6.20=100", "Loona Dubai", 25.19050, 55.27320, "Restaurant"),
            Case("yandexweek", yandex, "yandex.com>week_rs.html", "1.0=50, 6.21=100", "Dva Jelena", 44.81750, 20.46420, "Restaurant"),
            Case("affluences", five, "sites/map>aff_es.json", "Affluences, 5%", "Biblioteca UAO CEU", 41.4097, 2.1263, "University library", "Carrer de Bellesguard, 30, 08022 Barcelona, Spain"),
            Case("affluences", five, "sites/map>aff_be.json", "Affluences, 35%", "Centrale Bibliotheek VUB", 50.8218, 4.3940, "Library", "Pleinlaan 2, 1050 Ixelles, Belgium"),
            Case("affluences", five, "sites/map>aff_ch.json", "Affluences, 60%", "Uni Mail", 46.1951, 6.1400, "University", "Bd du Pont-d'Arve 40, 1205 Genève, Switzerland"),
            Case("affluences", five, "sites/map>aff_fr.json", "Affluences, 45%", "Médiathèque Jean Lévy", 50.6328, 3.0662, "Library", "32-34 Rue Edouard Delesalle, 59000 Lille, France"),
            Case("crunch", late, "crunch_core>crunch_list.json locations/burbank>crunch_burbank.html", "Crunch Fitness, 144 people, 32%", "Crunch Fitness - Burbank", 34.17350, -118.29870, "Gym"),
            Case("magicline", late, "connect/v1/studio/8601067390>mag_de.json connect/v1/studio>mag_list.json", "McFIT, 100%", "McFIT", 52.54355, 13.44255, "Gym", "Greifswalder Str. 90, 10409 Berlin, Germany"),
            Case("fitx", late, "connect/v1/studio/3530938580>fitx_de.json connect/v1/studio>fitx_list.json", "FitX, 75%", "FitX Fitnessstudio", 50.77070, 6.08310, "Gym"),

            Case("fuelit", late, "ospzApi>fuel_it.json", "Regular=€1.869 Diesel=€2.129", "Eni", 41.89265, 12.50815, "Gas station", "Via Conte Verde, Roma"),
            Case("fuelfr", late, "data.economie>fuel_fr.json", "Premium=€2.109 Diesel=€1.989 E10=€1.939", "TotalEnergies", 45.7637, 4.8775, "Gas station", "72 Cr Tolstoï, 69100 Villeurbanne, France"),
            Case("fuelat", late, "fuelType=SUP>fuel_at_sup.json fuelType=DIE>fuel_at_die.json", "Regular=€1.689 Diesel=€1.969", "Eni", 47.79370, 13.02920, "Gas station", "Moosstraße 30, 5020 Salzburg, Austria"),
            Case("fuelhr", late, "data.json>fuel_hr.json", "Regular=€1.640 Premium=€2.100 Diesel=€1.720", "INA", 45.81460, 15.98180, "Gas station"),
            Case("fuelsi", late, "goriva.si>fuel_si.json", "Regular=€1.530 Premium=€1.852 Diesel=€1.657", "Petrol", 46.05800, 14.50340, "Gas station", "Tivolska cesta 43, 1000 Ljubljana, Slovenia"),
            Case("fuelcl", late, "bencinaenlinea>fuel_cl.json", "Regular=CLP 1508 Midgrade=CLP 1563 Premium=CLP 1620 Diesel=CLP 1457", "Copec", -33.45370, -70.64870, "Gas station", "Arturo Prat 683, Santiago, Chile"),
            Case("fueldk", late, "mobility-prices>fuel_dk.json", "Regular=DKK 13.49 Premium=DKK 15.99 Diesel=DKK 14.59", "OK", 55.69430, 12.57050, "Gas station", "Ryesgade 60, 2100 København Ø, Denmark"),
            Case("fuelwa", late, "fuelType=ULP>fuel_wa.json fuelType=DSL>fuel_wa_dsl.json", "Regular=A$1.92 Diesel=A$2.39", "United Petroleum Northbridge", -31.94560, 115.85250, "Gas station", "31 Fitzgerald St, Northbridge WA 6003, Australia"),
            Case("petrolspy", late, "station/box>fuel_au.json", "Regular=A$1.95 Midgrade=A$2.15 Premium=A$2.21 Diesel=A$2.51", "Budget Petrol", -33.88780, 151.20160, "Gas station", "66-70 Regent St, Chippendale NSW 2008, Australia"),
            Case("fuelmx", late, "publicaciones/places>fuel_mx_places.xml publicaciones/prices>fuel_mx_prices.xml", "Regular=$23.99 Premium=$28.99", "Pemex", 19.42410, -99.15580, "Gas station"),

            Case("parkwhiz", late, "parkwhiz>park_whiz_us.json spothero>park_hero_us.json", "25 North Michigan Avenue - Grant Park North, $26.50, -/-; 6 South Columbus Drive - Millennium Park Garage, $16.49, -/-; " +
                "Millennium Lakeside Garage, $14.98, -/-; 55 E Monroe St. - Garage, $19.08, -/-; Palmer House Garage, $22.47, -/-", "", 41.88270, -87.62360),
            Case("spothero", late, "spothero>park_hero_us.json", "25 North Michigan Avenue - Grant Park North, $26.50, -/-; 6 South Columbus Drive - Millennium Park Garage, $16.49, -/-; " +
                "5 South Columbus Drive - Millennium Lakeside Garage, $14.99, -/-; 55 E Monroe St. - Garage, $19.08, -/-", "", 41.88270, -87.62360),
            Case("parkparis", late, "opendata.paris>park_paris.json", "PYRAMIDES, €5.00, -/562; CROIX DES PETITS CHAMPS, €5.20, -/428", "", 48.86600, 2.33310),
            Case("parkgent", late, "data.stad.gent>park_gent.json", "Sint-Pietersplein, -, 291/700", "", 51.04100, 3.72600),
            Case("parkbasel", late, "data.bs.ch>park_basel.json", "Parkhaus City, -, 682/1114", "", 47.56110, 7.57800),
            Case("parkbologna", late, "comune.bologna>park_bologna.json", "Riva Reno, -, 255/470", "", 44.50100, 11.33200),
            Case("parknantes", late, "nantesmetropole>park_nantes.json", "FEYDEAU, -, 21/490", "", 47.21400, -1.54800),
            Case("parkstrasbourg", late, "data.strasbourg>park_strasbourg.json", "Parking Gare Wodli, -, 243/955", "", 48.58740, 7.73600),
        )
    }

    private fun case(key: String) = cases.first { it.key == key }

    @Test fun `Affluences is asked where it counts, not in the British Isles`() {
        fun asked(lat: Double, lng: Double) = LiveText.inBoxes(LiveDefaults.ALL.getValue("affluences").getValue("boxes"), LatLng(lat, lng))
        for ((lat, lng) in listOf(48.86 to 2.35, 41.39 to 2.17, 50.63 to 3.07, 50.95 to 1.86, 49.63 to -1.62, 50.85 to 4.35, 46.2 to 6.14, 38.72 to -9.14, 53.55 to 10.0)) assertTrue("$lat $lng", asked(lat, lng))
        for ((lat, lng) in listOf(51.5194 to -0.127, 53.35 to -6.26, 51.13 to 1.31, 55.95 to -3.19)) assertTrue("$lat $lng", !asked(lat, lng))
    }

    @Test fun `every real reply gives what a person reads in it`() {
        for (c in cases) assertEquals("${c.key} ${c.name}", c.want, c.read())
    }

    /** Every value in [a] is one of the undamaged [b]. */
    private fun within(a: String, b: String, key: String): Boolean = a.isEmpty() || when {
        // Without one of the two booking sites, the other's price of the same garage shows.
        key == "parkwhiz" -> a.split("; ").all { x -> x.split(", ")[1] in listOf("$26.50", "$26.75", "$16.49", "$19.26", "$14.98", "$14.99", "$19.08", "$22.47") }
        key.startsWith("park") || key == "spothero" -> a.split("; ").all { x ->
            val own = x.split(", ", "/"); val whole = b.split("; ").map { it.split(", ", "/") }.first { it[0] == own[0] }
            own.indices.all { own[it] == "-" || own[it] == whole[it] }
        }
        key.startsWith("fuel") || key.startsWith("petrol") -> a.split(Regex(" (?=[A-Z][a-z0-9]+=)")).all { it.trimEnd('*') in b.split(Regex(" (?=[A-Z][a-z0-9]+=)")).map { x -> x.trimEnd('*') } }
        else -> a == b
    }

    @Test fun `a damaged reply gives less, never something else`() {
        val word = Regex("[A-Za-z0-9_:-]+")
        for (c in cases) for ((part, body) in c.web) {
            fun ok(what: String, damaged: String) { val got = c.read(c.web + (part to damaged)); assertTrue("${c.key} ${c.name} $what: $got", within(got, c.want, c.key)) }
            for (i in 0..19) ok("$part cut at $i/20", body.take(body.length * i / 20))
            LiveDefaults.ALL.getValue(c.key).values.flatMap { v -> word.findAll(v).map { it.value } }.toSet().filter { "\"$it\":" in body }.forEach { n -> ok("without $n", body.replace("\"$n\":", "\"new_$n\":")) }
        }
    }

    @Test fun `a refusal is never read and pauses the source at once, an empty or strange reply counts as one failure`() {
        val walls = listOf(res("wall_cloudflare.html"), res("wall_datadome.html"), "<html><title>Sign in</title><input type=\"password\">")
        for (c in cases) for ((body, paused) in walls.map { it to true } + listOf("", "<html>Hello</html>", "[1,2").map { it to false }) {
            val source = Source.valueOf(LiveDefaults.ALL.getValue(c.key).getValue("breaker"))
            if (c.key == "parkwhiz") continue // two sites; the other has a case of its own
            assertEquals(c.key, "", c.read(c.web.mapValues { body }))
            assertEquals("${c.key}: $body".take(200), !paused, SourceHealth.canTry(source, now))
        }
    }

    @Test fun `values that cannot be true are left out`() {
        fun with(key: String, vararg swaps: Pair<String, String>) = case(key).let { c -> c.read(c.web.mapValues { (_, b) -> swaps.fold(b) { s, (from, to) -> s.replace(from, to) } }) }
        assertEquals("Premium=€2.109 E10=€1.939", with("fuelfr", "\\\"1.989\\\"" to "\\\"1.899\\\"")) // the two readings of diesel disagree
        fun dated(month: String) = case("fuelfr").let { c -> c.read(c.web.mapValues { it.value.replace("2026-12-", month) }) }
        assertEquals("", dated("2026-11-")) // a month old
        assertEquals("", dated("2027-01-")) // not yet
        assertEquals("", with("fuelhr", "\"long\":" to "\"was\":", "\"lat\":" to "\"long\":", "\"was\":" to "\"lat\":")) // their mix-up put right: outside the country, not a wrong station
        assertEquals("", with("parkgent", "2026-12-22T18:16:09" to "2026-12-22T17:16:09")) // an hour old
        assertEquals("", with("parkgent", "\"totalcapacity\":700" to "\"totalcapacity\":200")) // more free than there are
        assertEquals("", with("affluences", "HIGHEST" to "ESTIMATED"))
        assertEquals("", with("crunch", "&quot;moderate" to "&quot;full")) // the word and the count disagree
        assertEquals("", with("magicline", "\"isCurrent\":true" to "\"isCurrent\":false"))
        assertEquals("", with("fitx", "18:00:00" to "11:00:00"))
        assertEquals("1.12=37, 1.13=45, 5.19=75, 6.21=100, 2.5=0", with("yandexweek", "\"title\":\"Izaka" to "\"title\":\"India Gate "))
    }

    @Test fun `the line a station shows has its first grade and diesel, and the older of their times`() {
        val p = Pump("1", "Eni", null, null, LatLng(41.9, 12.5), listOf(PumpPrice("Diesel", 2.129, "EUR", 5_000L), PumpPrice("Premium", 2.3, "EUR", 1L), PumpPrice("E10", 1.869, "EUR", 9_000L)))
        assertEquals("€1.869/E10 · €2.129/Diesel", p.line())
        assertEquals(5L, p.atS())
        assertEquals(null, p.copy(prices = listOf(PumpPrice("Regular", 1.7, "EUR", null))).atS()) // a list without times
        assertEquals(null, p.copy(prices = emptyList()).line())
    }

    @Test fun `not this place, not this kind of place, no data`() {
        fun none(c: Case) = assertEquals(c.name, "", c.read())
        none(Case("yandexweek", "17:20:00", "yandex.com>week_ge.html", "", "Tbilisuri Ezo", 41.70090, 44.78930, "Restaurant")) // busy on the Monday it is closed
        none(Case("yandexweek", "17:20:00", "yandex.com>week_none.html", "", "Restaurant Julchen Hoppe", 52.51727, 13.40477, "Department store"))
        none(Case("yandexweek", "17:20:00", "yandex.com>week_tr.html", "", "India Gate", 41.05000, 28.98480, "Restaurant")) // another branch
        none(Case("affluences", "16:30:00", "sites/map>aff_it.json", "", "Biblioteca Mario Costa", 41.8969, 12.4869, "Library", "Via Ventiquattro Maggio 7, 00186 Roma RM, Italy")) // stands in Latina
        none(Case("affluences", "16:30:00", "sites/map>aff_it.json", "", "Pantheon di Roma", 41.8986, 12.4769, "Museum", "Piazza della Rotonda, 00186 Roma RM, Italy")) // their guess
        none(Case("affluences", "16:30:00", "sites/map>aff_none.json", "", "British Library", 51.5300, -0.1270, "Library"))
        none(Case("crunch", "17:18:30", "crunch_core>crunch_list.json locations/tampa>crunch_tampa.html", "", "Crunch Fitness - Tampa Palms", 28.08870, -82.40510, "Gym")) // room for 5,000
        none(Case("crunch", "17:18:30", "crunch_core>crunch_list.json locations/freehold>crunch_freehold.html", "", "Crunch Fitness", 40.24670, -74.27990, "Gym"))
        none(Case("magicline", "17:18:30", "connect/v1/studio/8347461430>mag_zero.json connect/v1/studio>mag_list.json", "", "McFIT", 45.51580, 12.23150, "Gym")) // switched off
        none(Case("petrolspy", "17:18:30", "station/box>fuel_nz.json", "", "Gull Kingsland", -36.8720, 174.7440, "Gas station"))
        none(Case("fuelit", "17:18:30", "ospzApi>fuel_it.json", "", "IP", 41.8947, 12.49348, "Gas station")) // four stations on one spot
        none(Case("fuelit", "17:18:30", "ospzApi>fuel_it.json", "", "Q8", 41.89120, 12.50240, "Gas station")) // the next one is a Tamoil
    }

    @Test fun `a gym that switched its counter off is an answer, not a refusal`() {
        val c = case("magicline")
        now = c.at
        val off = res("live/mag_off.json"); val list = res("live/mag_list.json")
        assertEquals("", c.ask(emptyMap(), tmp.newFolder()) { url -> if ("utilization" in url) SourceAnswer.Page(403, "", off) else SourceAnswer.Page(200, "", list) })
        assertTrue(SourceHealth.canTry(Source.MAGICLINE, now) && SourceHealth.failuresOf(Source.MAGICLINE) == 0)
    }

    @Test fun `a kept answer serves offline as long as it is true`() {
        val c = case("affluences"); val week = case("yandexweek")
        now = c.at
        for ((case, later, want) in listOf(Triple(case("fuelfr"), 86_400_000L, "Premium=€2.109 Diesel=€1.989 E10=€1.939"), Triple(c, 3_600_000L, ""), Triple(week, 30 * 86_400_000L, week.want))) {
            val dir = tmp.newFolder()
            assertEquals(case.want, case.read(dir = dir))
            now += later
            assertEquals(want, case.ask(emptyMap(), dir) { SourceAnswer.Offline })
            assertEquals(0, SourceHealth.failuresOf(Source.valueOf(LiveDefaults.ALL.getValue(case.key).getValue("breaker"))))
        }
    }

    @Test fun `the calibration repairs a renamed field, switches a source off, and cannot send a reader elsewhere`() {
        val c = case("fuelsi"); val moved = c.web.mapValues { it.value.replace("\"dizel\":", "\"diesel\":") }
        fun cal(vararg v: Pair<String, String>) = Calibration.DEFAULT.copy(sources = mapOf("fuelsi" to mapOf(*v)))
        assertEquals("Regular=€1.530 Premium=€1.852", c.read(moved))
        assertEquals(c.want, c.read(moved, cal = cal("grades" to "Regular=prices.95,Premium=prices.100,Diesel=prices.diesel", "url" to "https://elsewhere.example/?p={LAT}")))
        assertEquals("", c.read(cal = cal("off" to "1")))
    }
}
