package app.vela.core.data.google

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.distanceTo
import app.vela.core.search.QueryIntent
import app.vela.core.search.QueryIntents
import app.vela.core.util.AddressQuery
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Search spot checks: what people type, from where they stand, through both of Vela's search paths.
 *
 *   ./gradlew :core:testDebugUnitTest --tests '*SearchSpotCheckTest' -DvelaSpot=true --rerun
 *
 * Each case is a fixture view (a point and the map window's height), a typed query and what a right
 * answer is. Both paths run with the app's own calls: the typed suggestions
 * ([GoogleMapsDataSource.suggest]) and the Enter search ([GoogleMapsDataSource.search], with the
 * nearby page, the ranking and other locations), with the window and query the map screen would
 * hand them (a wider window for an address, "nearest gas station" read as "gas station"). A case
 * misses when the wanted place is not in the top rows, when the suggestions' first place is far from
 * the Enter search's first result, or when either first row is in another state for a local query.
 *
 * Prints one `SPOT|case|PASS|MISS|KNOWN|BLOCKED|detail` line per case and a summary line, and
 * writes `core/build/search-spot-checks.md` with both paths' top rows. Only MISS fails the test.
 * KNOWN is a miss the case table expects, with its reason. BLOCKED is Google refusing the client (a
 * 429, the sorry page, a consent wall) or not answering, which says nothing about Vela. Every
 * request goes through [LiveGoogle.Pace], 5 s apart at least (`-DvelaSpotGapMs=` for more), so a
 * run takes about 20 minutes. `-DvelaSpotCase=<id>,<id>` runs only those cases. Skipped without
 * -DvelaSpot=true.
 *
 * Places are fixtures and major cities only (CLAUDE.md, Location hygiene). Google fills the
 * autocomplete's last place rows from around the requesting address, so a row far from every
 * fixture is printed without its name or address.
 */
class SearchSpotCheckTest {
    private val live = System.getProperty("velaSpot") == "true"
    private val only = System.getProperty("velaSpotCase")?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet()
    private val gapMs = (System.getProperty("velaSpotGapMs")?.toLongOrNull() ?: 5_000L).coerceAtLeast(5_000L)
    private var renewed = 0

    @org.junit.After fun resetViewport() { BrowserViewport.set(1024, 768) }

    /** Where the user stands; the map is centered there. [state] is the US state a local answer is in. */
    private class View(val name: String, val at: LatLng, val state: String?)

    private object At {
        val davis = View("Davis", LatLng(38.5449, -121.7405), "CA")
        val sacramento = View("Sacramento", LatLng(38.5816, -121.4944), "CA")
        val midtown = View("Midtown Sacramento", LatLng(38.5718, -121.4795), "CA")
        val ardenFair = View("Arden Fair, Sacramento", LatLng(38.6006, -121.4275), "CA")
        val sf = View("San Francisco", LatLng(37.7749, -122.4194), "CA")
        val dc = View("DC", LatLng(38.9072, -77.0369), "DC")
        val london = View("London", LatLng(51.5074, -0.1278), null)
        val tokyo = View("Tokyo", LatLng(35.6812, 139.7671), null)
        val all = listOf(davis, sacramento, midtown, ardenFair, sf, dc, london, tokyo)
    }

    /** The places the cases want, each as Google's own rows put it. */
    private object Spot {
        /** The fixture address, 1451 W Covell Blvd, Davis (a supermarket stands on it). */
        val covell = LatLng(38.5620, -121.7665)
        val cityHall = LatLng(37.7793, -122.4193)
        val castro = LatLng(37.7625, -122.4351)
        val covellAnderson = LatLng(38.5612, -121.7580)
        val ucDavis = LatLng(38.5382, -121.7617)
        val capitol = LatLng(38.5766, -121.4934)
        val goldenGatePark = LatLng(37.7694, -122.4862)
        val mission = LatLng(37.7486, -122.4184)
        val smf = LatLng(38.6954, -121.5908)
        val sfo = LatLng(37.6213, -122.3790)
        val whiteHouse = LatLng(38.8977, -77.0365)
        val dca = LatLng(38.8512, -77.0402)
        val ferryBuilding = LatLng(37.7955, -122.3937)
        val britishMuseum = LatLng(51.5194, -0.1270)
        val lhr = LatLng(51.4700, -0.4543)
        val shibuya = LatLng(35.6580, 139.7016)
        val hnd = LatLng(35.5494, 139.7798)
    }

    /**
     * A right answer: a row in the top [top] within [km] of [near] whose name matches [name], and whose
     * name or address holds every word of [text] (case and punctuation ignored), when those are set.
     */
    private class Want(val label: String, val near: LatLng, val km: Double, val top: Int = 3, val name: Regex? = null, val text: String? = null)

    private class Case(
        val id: String,
        val query: String,
        val view: View,
        /** The map window's height: 6 km is a town on a phone, 1.5 km a few blocks. */
        val spanM: Double = 6_000.0,
        /** What the Enter search must hold; null runs only the generic checks. */
        val enter: Want? = null,
        /** What the typed suggestions' place rows must hold; null where Google lists searches only. */
        val suggest: Want? = null,
        /** The answer is in the view's own state (abroad: within [AREA_KM]), so both first rows must be. */
        val local: Boolean = true,
        /** The suggestions' first place and the Enter search's first result at most this far apart. */
        val parityKm: Double = PARITY_KM,
        /** Run the Enter search too. Off for short prefixes, which nobody submits. */
        val entered: Boolean = true,
        /** Why this case misses today, when it does on purpose. A miss is then KNOWN and does not fail. */
        val known: String? = null,
    )

    private fun re(s: String) = Regex(s, RegexOption.IGNORE_CASE)

    private val cases = listOf(
        // A chain and the place it is at, typed while standing there, in both orders.
        Case("chain-mall", "cheesecake factory arden fair", At.ardenFair, spanM = 1_500.0,
            enter = Want("the Arden Fair one first", At.ardenFair.at, 1.0, top = 1, name = re("cheesecake factory")),
            suggest = Want("the Arden Fair one first", At.ardenFair.at, 1.0, top = 1, name = re("cheesecake factory"))),
        Case("mall-chain", "arden fair cheesecake factory", At.ardenFair, spanM = 1_500.0,
            enter = Want("the Arden Fair one first", At.ardenFair.at, 1.0, top = 1, name = re("cheesecake factory")),
            suggest = Want("the Arden Fair one first", At.ardenFair.at, 1.0, top = 1, name = re("cheesecake factory"))),
        Case("chain-area", "starbucks midtown", At.midtown, spanM = 3_000.0,
            enter = Want("a Midtown Starbucks first", At.midtown.at, 2.5, top = 1, name = re("starbucks")),
            suggest = Want("a Midtown Starbucks first", At.midtown.at, 2.5, top = 1, name = re("starbucks"))),
        Case("area-chain", "midtown starbucks", At.midtown, spanM = 3_000.0,
            enter = Want("a Midtown Starbucks first", At.midtown.at, 2.5, top = 1, name = re("starbucks")),
            suggest = Want("a Midtown Starbucks first", At.midtown.at, 2.5, top = 1, name = re("starbucks"))),
        // A chain alone: the nearest branch.
        Case("chain", "starbucks", At.davis,
            enter = Want("a Davis Starbucks first", At.davis.at, 4.0, top = 1, name = re("starbucks")),
            suggest = Want("a Davis Starbucks first", At.davis.at, 4.0, top = 1, name = re("starbucks"))),
        Case("chain-2", "chipotle", At.davis,
            enter = Want("a Davis Chipotle first", At.davis.at, 4.0, top = 1, name = re("chipotle")),
            suggest = Want("a Davis Chipotle first", At.davis.at, 4.0, top = 1, name = re("chipotle"))),
        // Google lists the next town's branches first here.
        Case("chain-next-town", "starbucks", At.midtown,
            enter = Want("a Midtown Starbucks first", At.midtown.at, 2.0, top = 1, name = re("starbucks")),
            suggest = Want("a Midtown Starbucks first", At.midtown.at, 2.0, top = 1, name = re("starbucks"))),
        Case("chain-next-town-2", "bank of america", At.midtown,
            enter = Want("a Sacramento branch first", At.midtown.at, 5.0, top = 1, name = re("bank of america")),
            suggest = Want("a Sacramento branch first", At.midtown.at, 5.0, top = 1, name = re("bank of america"))),
        // A stadium or an arena named for the chain, which Google lists over the branches.
        Case("chain-namesake", "chase", At.davis,
            suggest = Want("a Davis Chase first", At.davis.at, 5.0, top = 1, name = re("chase"))),
        Case("chain-namesake-2", "state farm", At.davis,
            suggest = Want("a Davis agent first", At.davis.at, 5.0, top = 1, name = re("state farm"))),
        Case("chain-none-in-town", "olive garden", At.davis, spanM = 20_000.0, parityKm = 60.0,
            enter = Want("an Olive Garden within 40 km first", At.davis.at, 40.0, top = 1, name = re("olive garden")),
            suggest = Want("an Olive Garden within 40 km first", At.davis.at, 40.0, top = 1, name = re("olive garden"))),
        Case("chain-none-in-town-6km", "olive garden", At.davis, parityKm = 60.0,
            enter = Want("an Olive Garden within 40 km first", At.davis.at, 40.0, top = 1, name = re("olive garden")),
            suggest = Want("an Olive Garden within 40 km first", At.davis.at, 40.0, top = 1, name = re("olive garden"))),
        Case("chain-none-in-town-2", "cheesecake factory", At.davis, spanM = 20_000.0, parityKm = 60.0,
            enter = Want("a Cheesecake Factory within 40 km first", At.davis.at, 40.0, top = 1, name = re("cheesecake factory")),
            // Google's order is kept among the near rows: a branch 48 km out led the Arden Fair one (28 km).
            suggest = Want("a Cheesecake Factory within 60 km first", At.davis.at, 60.0, top = 1, name = re("cheesecake factory"))),
        // A far city typed by name: near rows of other names never move ahead of it.
        Case("far-city", "san francisco", At.davis,
            enter = Want("San Francisco first", At.sf.at, 8.0, top = 1),
            suggest = Want("San Francisco first", At.sf.at, 8.0, top = 1)),
        // Kinds of place and a brand. Google's autocomplete lists searches for a kind of place, with
        // a place row at most, so only the Enter search has a wanted place.
        Case("category-pizza", "pizza", At.davis,
            enter = Want("a pizza place in Davis first", At.davis.at, 4.0, top = 1, name = re("pizz"))),
        Case("category-gas", "gas station", At.davis,
            enter = Want("a station in Davis first", At.davis.at, 4.0, top = 1)),
        Case("category-coffee", "coffee", At.sacramento,
            enter = Want("a coffee place in Sacramento first", At.sacramento.at, 4.0, top = 1)),
        Case("category-nearest", "nearest gas station", At.davis,
            enter = Want("a station in Davis first", At.davis.at, 4.0, top = 1)),
        Case("brand", "chevron", At.davis,
            enter = Want("a Davis Chevron first", At.davis.at, 4.0, top = 1, name = re("chevron")),
            suggest = Want("a Davis Chevron first", At.davis.at, 4.0, top = 1, name = re("chevron"))),
        // Addresses. Enter answers with the business standing on the address; the map screen then
        // puts the geocoded address row first, which this core-level check does not run.
        Case("address-full", "1451 W Covell Blvd, Davis, CA 95616", At.davis,
            enter = Want("the house first", Spot.covell, 0.15, top = 1),
            suggest = Want("the house first", Spot.covell, 0.15, top = 1, text = "1451 covell")),
        Case("address-full-far", "1451 W Covell Blvd, Davis, CA 95616", At.sf,
            enter = Want("the Davis house first", Spot.covell, 0.15, top = 1),
            suggest = Want("the Davis house first", Spot.covell, 0.15, top = 1, text = "1451 covell")),
        Case("address-partial", "1451 w covell", At.davis,
            enter = Want("the house first", Spot.covell, 0.15, top = 1),
            suggest = Want("the house first", Spot.covell, 0.15, top = 1, text = "1451 covell")),
        Case("address-city", "1451 covell blvd davis", At.sacramento,
            enter = Want("the Davis house first", Spot.covell, 0.15, top = 1),
            suggest = Want("the Davis house first", Spot.covell, 0.15, top = 1, text = "1451 covell")),
        Case("address-dc", "1600 pennsylvania ave nw", At.dc,
            enter = Want("the White House address first", Spot.whiteHouse, 0.3, top = 1, text = "1600 pennsylvania"),
            suggest = Want("the White House address first", Spot.whiteHouse, 0.3, top = 1, text = "1600 pennsylvania")),
        Case("address-sf", "1 dr carlton b goodlett pl", At.sf,
            enter = Want("City Hall first", Spot.cityHall, 0.3, top = 1),
            suggest = Want("City Hall first", Spot.cityHall, 0.3, top = 1)),
        // Cross streets.
        Case("cross-street", "market and castro", At.sf,
            enter = Want("the corner first", Spot.castro, 0.4, top = 1),
            suggest = Want("the corner first", Spot.castro, 0.4, top = 1)),
        Case("cross-street-2", "covell and anderson", At.davis,
            enter = Want("the corner first", Spot.covellAnderson, 0.5, top = 1),
            suggest = Want("the corner first", Spot.covellAnderson, 0.5, top = 1)),
        // Landmarks and a campus.
        Case("campus", "uc davis", At.davis,
            enter = Want("the campus first", Spot.ucDavis, 2.0, top = 1),
            suggest = Want("the campus first", Spot.ucDavis, 2.0, top = 1)),
        Case("landmark", "state capitol", At.sacramento,
            enter = Want("the Capitol first", Spot.capitol, 0.5, top = 1),
            suggest = Want("the Capitol in the top 3", Spot.capitol, 0.5)),
        Case("landmark-park", "golden gate park", At.sf,
            enter = Want("the park first", Spot.goldenGatePark, 3.0, top = 1),
            suggest = Want("the park first", Spot.goldenGatePark, 3.0, top = 1)),
        // Postal codes and airport codes.
        Case("zip", "95616", At.davis,
            enter = Want("Davis first", At.davis.at, 8.0, top = 1),
            suggest = Want("Davis first", At.davis.at, 8.0, top = 1)),
        Case("zip-sf", "94110", At.sf,
            enter = Want("the Mission first", Spot.mission, 3.0, top = 1),
            suggest = Want("the Mission first", Spot.mission, 3.0, top = 1)),
        Case("airport", "smf", At.davis,
            enter = Want("Sacramento's airport first", Spot.smf, 3.0, top = 1),
            suggest = Want("Sacramento's airport first", Spot.smf, 3.0, top = 1)),
        Case("airport-sf", "sfo", At.sf,
            enter = Want("SFO first", Spot.sfo, 3.0, top = 1),
            suggest = Want("SFO first", Spot.sfo, 3.0, top = 1)),
        Case("airport-dc", "dca", At.dc,
            enter = Want("Reagan National first", Spot.dca, 3.0, top = 1),
            suggest = Want("Reagan National first", Spot.dca, 3.0, top = 1)),
        // Misspellings and digits.
        Case("misspelling", "starbuks", At.davis,
            enter = Want("a Davis Starbucks first", At.davis.at, 4.0, top = 1, name = re("starbucks")),
            suggest = Want("a Davis Starbucks first", At.davis.at, 4.0, top = 1, name = re("starbucks"))),
        Case("misspelling-2", "chipolte", At.davis,
            enter = Want("a Davis Chipotle first", At.davis.at, 4.0, top = 1, name = re("chipotle")),
            suggest = Want("a Davis Chipotle first", At.davis.at, 4.0, top = 1, name = re("chipotle"))),
        Case("digits", "7 eleven", At.davis,
            enter = Want("a Davis 7-Eleven first", At.davis.at, 4.0, top = 1, name = re("7.?eleven")),
            suggest = Want("a Davis 7-Eleven first", At.davis.at, 4.0, top = 1, name = re("7.?eleven"))),
        // Another fixture city named in the query.
        Case("other-city", "olive garden sacramento", At.davis, spanM = 20_000.0,
            enter = Want("a Sacramento Olive Garden first", At.sacramento.at, 20.0, top = 1, name = re("olive garden")),
            suggest = Want("a Sacramento Olive Garden first", At.sacramento.at, 20.0, top = 1, name = re("olive garden"))),
        Case("other-city-2", "starbucks san francisco", At.davis, spanM = 20_000.0,
            enter = Want("a San Francisco Starbucks first", At.sf.at, 10.0, top = 1, name = re("starbucks"))),
        Case("other-city-3", "starbucks davis", At.sf, spanM = 20_000.0,
            enter = Want("a Davis Starbucks first", At.davis.at, 5.0, top = 1, name = re("starbucks"))),
        Case("other-city-kind", "pizza sacramento", At.davis, spanM = 20_000.0,
            enter = Want("a place in Sacramento first", At.sacramento.at, 12.0, top = 1)),
        // A chain whose name ends in a word that names towns elsewhere.
        Case("chain-town-word", "burger king", At.sacramento,
            enter = Want("a Sacramento Burger King first", At.sacramento.at, 6.0, top = 1, name = re("burger king")),
            suggest = Want("a Sacramento Burger King first", At.sacramento.at, 6.0, top = 1, name = re("burger king"))),
        // A town's name inside a name: the words are not read as a town.
        Case("town-in-name", "uc davis", At.sacramento,
            enter = Want("a UC Davis place first", At.sacramento.at, 30.0, top = 1, name = re("uc davis|university of california,? davis")),
            suggest = Want("a UC Davis place first", At.sacramento.at, 30.0, top = 1, name = re("uc davis|university of california,? davis"))),
        // Short prefixes, typed only. A prominent place in the region may lead; a local one follows.
        Case("prefix-2", "st", At.davis, entered = false, suggest = Want("a Davis place in the top 3", At.davis.at, 10.0)),
        Case("prefix-3", "sta", At.davis, entered = false, suggest = Want("a Davis place in the top 3", At.davis.at, 10.0),
            known = "Google answers three letters with one place, Stanford University, and searches for the chains"),
        Case("prefix-4", "star", At.davis, entered = false, suggest = Want("a Davis Starbucks first", At.davis.at, 10.0, top = 1, name = re("starbucks"))),
        Case("prefix-sf", "ferr", At.sf, entered = false, suggest = Want("the Ferry Building first", Spot.ferryBuilding, 1.0, top = 1)),
        // World cities.
        Case("world-landmark", "british museum", At.london,
            enter = Want("the museum first", Spot.britishMuseum, 0.5, top = 1),
            suggest = Want("the museum first", Spot.britishMuseum, 0.5, top = 1)),
        Case("world-airport", "lhr", At.london,
            enter = Want("Heathrow first", Spot.lhr, 4.0, top = 1),
            suggest = Want("Heathrow first", Spot.lhr, 4.0, top = 1)),
        Case("world-chain", "pret", At.london, spanM = 3_000.0,
            enter = Want("a Pret within 1.5 km first", At.london.at, 1.5, top = 1, name = re("pret")),
            suggest = Want("a Pret within 1.5 km first", At.london.at, 1.5, top = 1, name = re("pret"))),
        Case("world-station", "shibuya station", At.tokyo,
            enter = Want("the station first", Spot.shibuya, 1.0, top = 1),
            suggest = Want("the station first", Spot.shibuya, 1.0, top = 1)),
        Case("world-airport-2", "hnd", At.tokyo,
            enter = Want("Haneda first", Spot.hnd, 4.0, top = 1),
            suggest = Want("Haneda first", Spot.hnd, 4.0, top = 1)),
    )

    // ---- checks --------------------------------------------------------------------------------

    private fun km(a: LatLng, b: LatLng) = a.distanceTo(b) / 1000.0

    private fun words(s: String) = s.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }.toSet()

    private fun Want.holds(rows: List<Place>): Boolean = rows.take(top).any { p ->
        km(p.location, near) <= km &&
            (name == null || name.containsMatchIn(p.name)) &&
            (text == null || words("${p.name} ${p.address.orEmpty()}").containsAll(words(text)))
    }

    /** Far from every fixture: a row Google filled from around the requesting address. Its name,
     *  address and distances are never printed, since distances from a few views place it too. */
    private fun masked(p: Place) = (At.all.map { it.at } + Spot.covell).none { km(p.location, it) <= AREA_KM }

    /** The US state in a row's address ("..., Davis, CA 95616", "..., Davis, CA"), else null. */
    private fun stateOf(p: Place): String? =
        STATE.findAll("${p.name}, ${p.address.orEmpty()}").lastOrNull()?.groupValues?.get(1)

    /** Null when [p] is in [v]'s state or within [NEIGHBOR_KM] of the view (abroad: within [AREA_KM]); else why not. */
    private fun outside(p: Place, v: View): String? {
        val d = km(p.location, v.at)
        val st = stateOf(p)
        return when {
            v.state != null && st != null -> when {
                st == v.state || d <= NEIGHBOR_KM -> null
                masked(p) -> "in another state, far from every fixture"
                else -> "in $st, ${"%.0f".format(d)} km away"
            }
            d <= AREA_KM -> null
            masked(p) -> "far from every fixture"
            else -> "${"%.0f".format(d)} km away"
        }
    }

    private fun row(p: Place, from: LatLng) =
        if (masked(p)) "(a place far from every fixture)"
        else "${p.name} · ${"%.1f".format(km(p.location, from))} km" + (p.address?.takeIf { it.isNotBlank() }?.let { " · ${it.take(48)}" } ?: "")

    private fun short(p: Place?, from: LatLng) = when {
        p == null -> "none"
        masked(p) -> "a place far from every fixture"
        else -> "${p.name.take(32)} (${"%.1f".format(km(p.location, from))} km)"
    }

    // ---- the run -------------------------------------------------------------------------------

    private enum class Verdict { PASS, MISS, KNOWN, BLOCKED }

    private class Asked(val places: List<Place>? = null, val queries: List<String> = emptyList(), val blocked: String? = null)

    /**
     * One path's answer. A refusal waits out the app's own hold and asks once more. A failed reply
     * (Google can answer a whole session with HTTP 400, and the core starts a new one at most every
     * 10 minutes) starts a new session, as Settings > Privacy does, and asks once more.
     */
    private fun ask(http: okhttp3.OkHttpClient, block: () -> Asked): Asked {
        repeat(2) { attempt ->
            try {
                return block()
            } catch (e: GoogleRefusedException) {
                if (attempt == 1) return Asked(blocked = "refused: ${e.message}")
                Thread.sleep(SearchRefusal.HOLD_S.toLong() * 1_000)
                SearchRefusal.clear()
            } catch (e: Exception) {
                if (attempt == 1) return Asked(blocked = "no answer: ${e.javaClass.simpleName} ${e.message?.take(80)}")
                LiveGoogle.newSession(http)
                renewed++
                Thread.sleep(10_000)
            }
        }
        return Asked(blocked = "no answer")
    }

    @Test
    fun searchesAnswerFromWhereTheUserIs() {
        assumeTrue("set -DvelaSpot=true to reach Google", live)
        val pace = LiveGoogle.Pace(gapMs)
        val http = LiveGoogle.client(pace)
        val (source, cal) = LiveGoogle.source(http)
        SearchRefusal.clear()
        val started = System.currentTimeMillis()
        val out = StringBuilder()
        out.appendLine("# Search spot checks").appendLine()
        out.appendLine("calibration v${cal.version}, ${java.time.LocalDateTime.now().withNano(0)}. Distances are from the view.").appendLine()
        val lines = mutableListOf<String>()
        var blockedRun = 0
        for (c in cases.filter { only == null || it.id in only }) {
            val v = c.view
            val term = c.query.trim()
            // The map screen's own windows and words (MapViewModel.onQueryChange, runSearch).
            val span = if (AddressQuery.parse(term) != null) maxOf(c.spanM, ADDRESS_SPAN_M) else c.spanM
            val asked = when (val i = QueryIntents.parse(term, "en")) {
                is QueryIntent.Search -> i.query
                is QueryIntent.NavigateTo -> i.query
                else -> term
            }
            val checks = mutableListOf<Pair<String, Boolean>>()
            var sug = Asked()
            var ent = Asked()
            var verdict: Verdict
            if (blockedRun >= BLOCKED_STOP) {
                verdict = Verdict.BLOCKED
                sug = Asked(blocked = "not asked: Google refused or did not answer the last $BLOCKED_STOP cases")
            } else {
                sug = ask(http) { runBlocking { source.suggest(term, v.at, span) }.let { Asked(it.places, it.queries) } }
                if (c.entered) ent = ask(http) { Asked(runBlocking { source.search(asked, v.at, span, rankFrom = v.at) }.places) }
                val s = sug.places
                val e = ent.places
                if (s == null || (c.entered && e == null)) {
                    verdict = Verdict.BLOCKED
                } else {
                    c.suggest?.let { w -> checks += "suggestions: ${w.label}" to w.holds(s) }
                    if (e != null) {
                        c.enter?.let { w -> checks += "Enter: ${w.label}" to w.holds(e) }
                        if (e.isEmpty()) checks += "Enter: any result" to false
                    }
                    if (c.local) {
                        s.firstOrNull()?.let { p -> outside(p, v).let { why -> checks += "suggestions: first place local${why?.let { " ($it)" } ?: ""}" to (why == null) } }
                        e?.firstOrNull()?.let { p -> outside(p, v).let { why -> checks += "Enter: first result local${why?.let { " ($it)" } ?: ""}" to (why == null) } }
                    }
                    val sp = s.firstOrNull()
                    val ep = e?.firstOrNull()
                    if (sp != null && ep != null) {
                        val apart = km(sp.location, ep.location)
                        val shown = if (masked(sp) || masked(ep)) "far" else "${"%.1f".format(apart)} km"
                        checks += "suggestions' first place within ${"%.0f".format(c.parityKm)} km of Enter's first ($shown)" to (apart <= c.parityKm)
                    }
                    verdict = when {
                        checks.all { it.second } -> Verdict.PASS
                        c.known != null -> Verdict.KNOWN
                        else -> Verdict.MISS
                    }
                }
            }
            blockedRun = if (verdict == Verdict.BLOCKED) blockedRun + 1 else 0
            val detail = when (verdict) {
                Verdict.BLOCKED -> "\"${c.query}\": " + listOfNotNull(sug.blocked, ent.blocked).joinToString("; ")
                else -> {
                    val failed = checks.filterNot { it.second }.joinToString("; ") { it.first }
                    "\"${c.query}\" from ${v.name}: suggest ${short(sug.places?.firstOrNull(), v.at)}" +
                        (if (c.entered) ", Enter ${short(ent.places?.firstOrNull(), v.at)}" else "") +
                        (if (failed.isNotEmpty()) " | missed: $failed" else "") +
                        (if (verdict == Verdict.KNOWN) " | known: ${c.known}" else "")
                }
            }
            val line = "SPOT|${c.id}|$verdict|$detail"
            println(line)
            lines += line
            out.appendLine("## ${c.id}: \"${c.query}\" from ${v.name} ($verdict)").appendLine()
            c.known?.let { out.appendLine("_Known: ${it}._").appendLine() }
            out.appendLine("Window ${"%.1f".format(span / 1000)} km${if (asked != term) ", searched as \"$asked\"" else ""}.").appendLine()
            listOfNotNull(sug.blocked, ent.blocked).forEach { out.appendLine("- $it") }
            for ((text, ok) in checks) out.appendLine("- ${if (ok) "ok" else "**no**"}: $text")
            out.appendLine()
            val s = sug.places.orEmpty()
            val e = ent.places.orEmpty()
            out.appendLine("| # | Suggestions (place rows) | Enter |").appendLine("|---|---|---|")
            for (i in 0 until maxOf(minOf(s.size, 5), minOf(e.size, 5))) {
                out.appendLine("| ${i + 1} | ${s.getOrNull(i)?.let { row(it, v.at) } ?: ""} | ${e.getOrNull(i)?.let { row(it, v.at) } ?: ""} |")
            }
            out.appendLine().appendLine("Suggestions ${s.size} place rows" +
                (if (sug.queries.isNotEmpty()) " and searches \"${sug.queries.take(3).joinToString("\", \"")}\"" else "") +
                ", Enter ${e.size} results.").appendLine()
        }
        val count = Verdict.values().associateWith { v -> lines.count { "|$v|" in it } }
        val mins = (System.currentTimeMillis() - started) / 60_000.0
        val summary = "SPOT|summary|${if (count.getValue(Verdict.MISS) == 0) "PASS" else "MISS"}|" +
            "${count[Verdict.PASS]} pass, ${count[Verdict.MISS]} miss, ${count[Verdict.KNOWN]} known, ${count[Verdict.BLOCKED]} blocked; " +
            "${pace.sent.get()} requests in ${"%.1f".format(mins)} min, ${SessionHeal.count.get() + renewed} new sessions after a failed reply"
        println(summary)
        out.appendLine("## Summary").appendLine()
        lines.forEach { out.appendLine("- ${it.removePrefix("SPOT|")}") }
        out.appendLine().appendLine(summary.removePrefix("SPOT|"))
        val report = File("build/search-spot-checks.md").apply { parentFile.mkdirs(); writeText(out.toString()) }
        // The verdict lines alone, for the workflow's annotations.
        File("build/search-spot-checks.txt").writeText((lines + summary).joinToString("\n", postfix = "\n"))
        println("SPOT|report|${report.absolutePath}")
        val misses = lines.filter { "|MISS|" in it }
        assertTrue("Search spot checks missed:\n" + misses.joinToString("\n"), misses.isEmpty())
    }

    private companion object {
        /** The map screen's least window for a typed address (MapViewModel.ADDRESS_SEARCH_SPAN_M). */
        const val ADDRESS_SPAN_M = 40_000.0
        /** How far apart the two paths' first places may be for the same words. */
        const val PARITY_KM = 30.0
        /** A first row in a neighboring state is still local this close to the view (DC's airport is in Virginia). */
        const val NEIGHBOR_KM = 50.0
        /** Abroad, or for a row without a state: how far from the view a local answer may be. */
        const val AREA_KM = 150.0
        /** Cases in a row Google refused or did not answer before the run stops asking. */
        const val BLOCKED_STOP = 3
        val STATE = Regex(""",\s*([A-Z]{2})(?:\s+\d{5}(?:-\d{4})?)?\s*(?:,|$)""")
    }
}
