package app.vela.core.data.transit

import app.vela.core.model.TransitMode
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TransitousTest {

    private fun st(
        route: String?, headsign: String?, iso: String,
        realtime: Boolean = false, color: String? = null, mode: String = "BUS", canceled: Boolean = false,
    ) = Transitous.StopTime(
        place = Transitous.StPlace(departure = iso, scheduledDeparture = iso, tz = "UTC", cancelled = canceled),
        mode = mode, realTime = realtime, headsign = headsign, routeShortName = route, routeColor = color,
    )

    @Test
    fun `groups by route and headsign, sorts lines soonest first`() {
        val board = Transitous.buildBoard(
            listOf(
                st("42", "Downtown", "2026-01-01T10:20:00Z"),
                st("Rapid Blue", "Airport", "2026-01-01T10:05:00Z", realtime = true, color = "00aa00"),
                st("42", "Downtown", "2026-01-01T10:40:00Z"),
                st("42", "Uptown", "2026-01-01T10:30:00Z"),
            ),
            stationName = "Main St Station",
        )!!
        assertEquals("Main St Station", board.stationName)
        assertEquals(3, board.lines.size)
        // soonest line leads: the named line at 10:05
        assertEquals("Rapid Blue", board.lines[0].label)
        assertEquals("#00aa00", board.lines[0].colorHex)   // hex prefix added
        assertTrue(board.lines[0].upcoming[0].realtime)
        // route 42 Downtown keeps BOTH its times, sorted
        val downtown = board.lines.first { it.label == "42" && it.headsign == "Downtown" }
        assertEquals(2, downtown.upcoming.size)
        assertTrue(downtown.upcoming[0].epochSec!! < downtown.upcoming[1].epochSec!!)
        assertEquals(TransitMode.BUS, downtown.mode)
    }

    // #946: a bus waiting to start its run reports its position, and the feed predicts it as on
    // its way. Twelve minutes early is that; one minute early is a bus running early.
    @Test
    fun `a live time far ahead of the timetable shows the timetable, without the live mark`() {
        fun early(live: String, sched: String) = Transitous.StopTime(
            place = Transitous.StPlace(departure = live, scheduledDeparture = sched, tz = "UTC"),
            mode = "BUS", realTime = true, headsign = "Depot", routeShortName = "7",
        )
        val board = Transitous.buildBoard(
            listOf(early("2026-01-01T10:02:00Z", "2026-01-01T10:12:00Z"), early("2026-01-01T10:29:00Z", "2026-01-01T10:30:00Z")),
            stationName = null,
        )!!
        val ups = board.lines.single().upcoming
        assertEquals(Transitous.parseIso("2026-01-01T10:12:00Z"), ups[0].epochSec)
        assertTrue(!ups[0].realtime)
        assertEquals(Transitous.parseIso("2026-01-01T10:29:00Z"), ups[1].epochSec)
        assertTrue(ups[1].realtime)
        // Late is always trusted, and no timetable leaves the live time alone.
        assertEquals(100L, Transitous.trustLive(100L, 40L))
        assertEquals(100L, Transitous.trustLive(100L, null))
        assertNull(Transitous.trustLive(100L, 100L + Transitous.EARLY_DOUBT_S + 1))
    }

    @Test
    fun `canceled runs are dropped, empty board is null`() {
        assertNull(Transitous.buildBoard(listOf(st("1", "A", "2026-01-01T10:00:00Z", canceled = true)), null))
        assertNull(Transitous.buildBoard(emptyList(), null))
    }

    private fun ts(name: String, id: String, lat: Double, lng: Double, dep: String, sched: String = dep, canceled: Boolean = false) =
        Transitous.TripStop(
            name = name, stopId = id, lat = lat, lon = lng,
            departure = dep, scheduledDeparture = sched, tz = "UTC", cancelled = canceled,
        )

    @Test
    fun `trip step trims to the tapped stop and maps realtime plus canceled`() {
        val leg = Transitous.TripLeg(
            from = ts("Origin Terminal", "s1", 37.00, -122.00, "2026-01-01T10:00:00Z"),
            intermediateStops = listOf(
                ts("Main St", "s2", 37.01, -122.00, "2026-01-01T10:10:00Z"),
                // realtime moved this call 3 min late
                ts("Oak Ave", "s3", 37.02, -122.00, "2026-01-01T10:23:00Z", sched = "2026-01-01T10:20:00Z"),
                ts("Pine Rd", "s4", 37.03, -122.00, "2026-01-01T10:30:00Z", canceled = true),
            ),
            to = ts("End Terminal", "s5", 37.04, -122.00, "2026-01-01T10:40:00Z"),
            mode = "BUS", headsign = "End Terminal", routeShortName = "42", routeColor = "00aa00",
        )
        // Tapped at Main St -> the timeline BOARDS there; the origin terminal it already
        // passed goes into priorStops (shown grayed above, Google-style).
        val step = Transitous.buildTripStep(leg, atLat = 37.01, atLng = -122.00)!!
        assertEquals("Main St", step.boardStop?.name)
        assertEquals(listOf("Origin Terminal"), step.priorStops.map { it.name })
        assertEquals("End Terminal", step.alightStop?.name)
        assertEquals(listOf("Oak Ave", "Pine Rd"), step.intermediateStops.map { it.name })
        assertEquals(3, step.numStops)
        assertEquals("42", step.line?.name)
        assertEquals("#00aa00", step.line?.colorHex)
        // Realtime stop keeps the differing timetable time + a signed delay (3 min late here);
        // on-time stops carry neither.
        val oak = step.intermediateStops[0]
        assertEquals("10:23 AM", oak.timeText)
        assertEquals("10:20 AM", oak.scheduledText)
        assertEquals(3, oak.delayMin)
        assertNull(step.boardStop?.scheduledText)
        assertNull(step.boardStop?.delayMin)
        assertTrue(step.intermediateStops[1].canceled)
        // An EARLY call carries a negative delay.
        val earlyLeg = leg.copy(
            intermediateStops = listOf(
                ts("Main St", "s2", 37.01, -122.00, "2026-01-01T10:08:00Z", sched = "2026-01-01T10:10:00Z"),
            ),
        )
        val early = Transitous.buildTripStep(earlyLeg, atLat = 37.00, atLng = -122.00)!!
        assertEquals(-2, early.intermediateStops[0].delayMin)
        // Tapping the terminus keeps the whole run boarding at the origin, nothing prior.
        val full = Transitous.buildTripStep(leg, atLat = 37.04, atLng = -122.00)!!
        assertEquals("Origin Terminal", full.boardStop?.name)
        assertTrue(full.priorStops.isEmpty())
    }

    @Test
    fun `a looping trip boards at the lap matching the tapped departure and shows one lap`() {
        // One GTFS trip for a whole day of laps: the terminal is called at every lap.
        val term = { t: String -> ts("Terminal", "s1", 37.00, -122.00, t) }
        val leg = Transitous.TripLeg(
            from = term("2026-01-01T07:00:00Z"),
            intermediateStops = listOf(
                ts("North", "s2", 37.01, -122.00, "2026-01-01T07:10:00Z"),
                term("2026-01-01T07:20:00Z"),
                ts("North", "s2", 37.01, -122.00, "2026-01-01T07:30:00Z"),
                term("2026-01-01T07:40:00Z"),
                ts("North", "s2", 37.01, -122.00, "2026-01-01T07:50:00Z"),
            ),
            to = term("2026-01-01T08:00:00Z"),
            mode = "BUS", routeShortName = "A",
        )
        val at = java.time.Instant.parse("2026-01-01T07:20:00Z").epochSecond
        val step = Transitous.buildTripStep(leg, atLat = 37.00, atLng = -122.00, atEpochSec = at)!!
        assertEquals("7:20 AM", step.boardStop?.timeText)
        assertEquals(listOf("Terminal", "North"), step.priorStops.map { it.name })
        assertEquals(listOf("North"), step.intermediateStops.map { it.name })
        assertEquals("7:40 AM", step.alightStop?.timeText)
        // Without a time the first pass boards, and the lap still ends at the next pass.
        val first = Transitous.buildTripStep(leg, atLat = 37.00, atLng = -122.00)!!
        assertEquals("7:00 AM", first.boardStop?.timeText)
        assertEquals("7:20 AM", first.alightStop?.timeText)
    }

    @Test
    fun `board departures carry the trip id and drop canceled runs`() {
        val live = st("7", "Uptown", "2026-01-01T10:00:00Z").copy(tripId = "t-1")
        val gone = st("7", "Uptown", "2026-01-01T10:30:00Z").copy(tripId = "t-2", tripCancelled = true)
        val board = Transitous.buildBoard(listOf(live, gone), null)!!
        assertEquals(1, board.lines[0].upcoming.size)
        assertEquals("t-1", board.lines[0].upcoming[0].tripId)
    }

    @Test
    fun `board collapses the same run fed in twice by merged siblings`() {
        // Two feed copies of the same physical stop (two agencies, or a parent + curb twin)
        // deliver the same departures with different trip ids; the board must not list 7:25 twice.
        val a = st("102", "Downtown", "2026-01-01T10:00:00Z").copy(tripId = "ct-1")
        val b = st("102", "Downtown", "2026-01-01T10:00:00Z").copy(tripId = "et-1")
        val later = st("102", "Downtown", "2026-01-01T11:00:00Z").copy(tripId = "ct-2")
        val board = Transitous.buildBoard(listOf(a, b, later), null)!!
        assertEquals(listOf(2), board.lines.map { it.upcoming.size })
    }

    @Test
    fun `iso parse and clock text`() {
        val epoch = Transitous.parseIso("2026-01-01T20:26:00Z")!!
        assertEquals(1767299160L, epoch)
        assertEquals("8:26 PM", Transitous.clockText(epoch, "UTC"))
        assertNull(Transitous.parseIso("not-a-time"))
    }

    // Guards the SHIPPED calibration word list: v0.4.670 installs join transitCategoryWords into
    // one regex with no exclusion support, so the guarded "station"-family tokens pushed in v17
    // must reject fuel/EV/emergency categories while keeping real transit matching. Reads the
    // real calibration.json so an edit that breaks the pattern fails CI, not the fleet.
    @Test
    fun `calibration transit words reject fuel stations`() {
        val raw = java.io.File("../calibration.json").takeIf { it.exists() }
            ?: java.io.File("calibration.json")
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val root = json.parseToJsonElement(raw.readText()).jsonObject
        val words = root["transitCategoryWords"]!!.jsonArray.map { it.jsonPrimitive.content }
        val gate = Regex(words.joinToString("|"), RegexOption.IGNORE_CASE)
        // must NOT match (the doubled-board report: a fuel stop next to a bus stop)
        for (bad in listOf(
            "Gas station", "Fuel station", "Filling station", "Service station", "Charging station",
            "Fire station", "Police station", "Radio station", "Television station",
            "Tankstation", "Bensinstation", "Stazione di servizio", "Estación de servicio",
            "Заправочная станция", "תחנת דלק", "Station-service",
        )) assertTrue("should reject: $bad", !gate.containsMatchIn(bad))
        // must still match
        for (good in listOf(
            "Bus stop", "Bus station", "Train station", "Transit station", "Subway station",
            "Light rail station", "Treinstation", "Tågstation", "Gare", "Bahnhof",
            "Stazione ferroviaria", "Estación de tren", "Станция метро", "תחנת אוטובוס",
        )) assertTrue("should match: $good", gate.containsMatchIn(good))
    }

    @Test
    fun `directional pairs merge into one stop with siblings`() {
        fun stop(id: String, name: String, lat: Double, lng: Double, parent: String? = null) =
            Transitous.MapStop(name = name, stopId = id, parentId = parent, lat = lat, lon = lng)
        val merged = Transitous.stopIcons(
            listOf(
                // a directional pair ~25 m apart, same name -> one icon at the midpoint
                stop("a1", "Main St & 1st Ave", 37.0000, -122.0000),
                stop("a2", "Main St & 1st Ave", 37.0002, -122.0001),
                // same name across town -> stays its own stop
                stop("b1", "Main St & 1st Ave", 37.1000, -122.0000),
                // direction-suffixed names differ -> never merged
                stop("c1", "Hub NB Station", 37.0500, -122.0000),
                stop("c2", "Hub SB Station", 37.0501, -122.0000),
            ),
        )
        assertEquals(4, merged.size)
        val pair = merged.first { it.stopId == "a1" }
        assertEquals(listOf("a2"), pair.siblingIds)
        assertEquals(37.0001, pair.lat, 1e-9)
        assertTrue(merged.any { it.stopId == "b1" && it.siblingIds.isEmpty() })
        assertTrue(merged.any { it.stopId == "c1" } && merged.any { it.stopId == "c2" })
    }

    // One corner published by several feeds (the MTA's per-borough bus feeds at the same point, NY
    // Waterway spelling it its own way) is ONE icon; streets in the other order are the same corner;
    // the ALL-CAPS feed name reads in normal case; NB and SB platforms 11 m apart stay two stops.
    @Test fun `one corner from several feeds is one stop`() {
        fun stop(id: String, name: String, lat: Double, lng: Double) = Transitous.MapStop(name = name, stopId = id, lat = lat, lon = lng)
        val merged = Transitous.stopIcons(
            listOf(
                stop("m1", "W 42 ST/5 AV", 40.7530, -73.9810),
                stop("s1", "W 42 ST/5 AV", 40.7530, -73.9810),
                stop("w1", "W 42nd St & 5th Ave", 40.7530, -73.9810),
                stop("m2", "5 AV/W 42 ST", 40.7532, -73.9812),
                stop("c1", "Hub NB Station", 40.7600, -73.9800),
                stop("c2", "Hub SB Station", 40.7601, -73.9800),
            ),
        )
        assertEquals(3, merged.size)
        val corner = merged.first { it.stopId in setOf("m1", "s1", "w1", "m2") }
        assertEquals(setOf("m1", "s1", "w1", "m2"), (listOf(corner.stopId) + corner.siblingIds).toSet())
        assertEquals("W 42nd St & 5th Ave", corner.name)
        assertEquals(Transitous.stopKey("E 42nd St & Madison Ave"), Transitous.stopKey("MADISON AV/E 42 ST"))
        assertEquals("E 42 St/Madison Av", Transitous.displayName(listOf("E 42 ST/MADISON AV")))
    }
    // Issue #900: a merged icon keeps every mode of the stops in it, so a station's badge and the
    // Settings stop filter see the subway under a colocated bus stop.
    @Test fun `a merged stop keeps the modes of every stop in it`() {
        fun stop(id: String, name: String, lat: Double, lng: Double, modes: List<String>) =
            Transitous.MapStop(name = name, stopId = id, lat = lat, lon = lng, modes = modes)
        val colocated = Transitous.stopIcons(listOf(
            stop("b", "Times Sq", 40.75550, -73.98700, listOf("BUS")),
            stop("s", "Times Sq-42 St", 40.75551, -73.98701, listOf("SUBWAY")),
        ))
        assertEquals(1, colocated.size)
        assertEquals(setOf("BUS", "SUBWAY"), colocated[0].modes.toSet())
        val paired = Transitous.stopIcons(listOf(
            stop("n", "Main St", 38.5450, -121.7400, listOf("BUS")),
            stop("x", "Main St", 38.5452, -121.7401, listOf("TRAM")),
        ))
        assertEquals(1, paired.size)
        assertEquals(setOf("BUS", "TRAM"), paired[0].modes.toSet())
    }

    // Issue #999: one station listed under two names 15 m apart drew two badges on top of each
    // other. Stations fold by name without the station words; a bus stop with the station's bare
    // name and a different line's station keep their own icons.
    @Test fun `one station under two names is one badge`() {
        fun stop(id: String, name: String, lat: Double, lng: Double, modes: List<String>) =
            Transitous.MapStop(name = name, stopId = id, lat = lat, lon = lng, modes = modes)
        val merged = Transitous.stopIcons(listOf(
            stop("u", "Bond Street Underground Station", 51.51442, -0.14944, listOf("SUBWAY")),
            stop("p", "Bond Street Station", 51.51430, -0.14938, listOf("SUBWAY")),
            stop("e", "Bond Street (Elizabeth line)", 51.51400, -0.15000, listOf("REGIONAL_RAIL")),
            stop("b", "Bond Street", 51.51460, -0.14900, listOf("BUS")),
        ))
        assertEquals(3, merged.size)
        val station = merged.first { it.stopId == "u" || it.stopId == "p" }
        assertEquals(setOf("u", "p"), (listOf(station.stopId) + station.siblingIds).toSet())
        assertTrue(merged.any { it.stopId == "e" } && merged.any { it.stopId == "b" })
        assertEquals("bond st", Transitous.stationKey("Bond Street Underground Station"))
    }

    // --- Issue #1114: one station in several feeds. Stops and ids from Transitous `map/stops`,
    // 2026-12-08. -------------------------------------------------------------------------------

    private fun ms(id: String, parent: String?, lat: Double, lng: Double, mode: String, name: String) =
        Transitous.MapStop(name = name, stopId = id, parentId = parent, lat = lat, lon = lng, modes = mode.split(','))

    private val highbury = listOf(
        ms("gb-national-rail_9100HIGHBYA8", "gb-national-rail_910GHGHI", 51.546177, -0.103764, "REGIONAL_RAIL", "Highbury & Islington"),
        ms("gb-national-rail_9100HGHI4", "gb-national-rail_910GHGHI", 51.546177, -0.103764, "REGIONAL_RAIL", "Highbury & Islington"),
        ms("gb-national-rail_9100HIGHBYE2", "gb-national-rail_910GHGHI", 51.546177, -0.103764, "REGIONAL_RAIL", "Highbury & Islington"),
        ms("gb-dft-bods_490000108B", null, 51.546790, -0.104230, "BUS", "Highbury & Islington Station"),
        ms("gb-dft-bods_9400ZZLUHAI2", "gb-dft-bods_940GZZLUHAI", 51.545580, -0.104322, "SUBWAY", "Highbury & Islington Underground Station"),
        ms("gb-dft-bods_9400ZZLUHAI1", "gb-dft-bods_940GZZLUHAI", 51.545555, -0.104337, "SUBWAY", "Highbury & Islington Underground Station"),
        ms("gb-dft-bods_490000108A", null, 51.546860, -0.104660, "BUS", "Highbury & Islington Station"),
        ms("gb-dft-bods_490000108F", null, 51.544980, -0.103400, "BUS", "Highbury Corner"),
    )

    // The national rail stop (Overground, Great Northern) and the Underground station (Victoria
    // line) share no ids and are 77 m apart: one badge whose board asks for both. The bus pair named
    // for the station keeps its own icon (issue #999's choice).
    @Test fun `highbury and islington is one station badge with both feeds and its own bus stop`() {
        val icons = Transitous.stopIcons(highbury)
        val stations = icons.filter { Transitous.isStation(it) }
        assertEquals(1, stations.size)
        val station = stations.single()
        assertEquals(setOf("gb-national-rail_910GHGHI", "gb-dft-bods_940GZZLUHAI"), Transitous.boardIds(station).toSet())
        assertEquals("Highbury & Islington", station.name)
        val bus = icons.single { it.name == "Highbury & Islington Station" }
        assertEquals(setOf("gb-dft-bods_490000108A", "gb-dft-bods_490000108B"), Transitous.boardIds(bus).toSet())
        assertEquals(listOf("BUS"), bus.modes)
        assertEquals(3, icons.size)
    }

    // A basemap station badge or a Google station listing opens the whole station, from wherever
    // its point is: on the Underground platforms or beside the bus stops. A bus stop listing opens
    // its bus stop.
    @Test fun `a place at a station opens the station's board ids, a bus stop its own`() {
        val fromUnderground = Transitous.pickStop(highbury, 51.54557, -0.10433, station = true)!!
        assertEquals(setOf("gb-national-rail_910GHGHI", "gb-dft-bods_940GZZLUHAI"), Transitous.boardIds(fromUnderground).toSet())
        val fromBusStop = Transitous.pickStop(highbury, 51.546790, -0.104230, station = true)!!
        assertEquals(Transitous.boardIds(fromUnderground).toSet(), Transitous.boardIds(fromBusStop).toSet())
        val busListing = Transitous.pickStop(highbury, 51.546790, -0.104230, station = false)!!
        assertEquals(setOf("gb-dft-bods_490000108A", "gb-dft-bods_490000108B"), Transitous.boardIds(busListing).toSet())
        // No station near: the nearest stop's own group.
        val corner = Transitous.pickStop(highbury.filter { !Transitous.isStation(it) }, 51.544980, -0.103400, station = true)!!
        assertEquals(listOf("gb-dft-bods_490000108F"), Transitous.boardIds(corner))
    }

    // The service links the bus pair to the Underground station: a reply for 490000108B carries the
    // Victoria line, and a reply for 940GZZLUHAI carries the buses. A bus stop's board keeps its own
    // calls; a station's keeps everything (its board has had the linked buses).
    @Test fun `a bus stop's board keeps its own calls only`() {
        fun call(stop: String, parent: String?, route: String, mode: String) = Transitous.StopTime(
            place = Transitous.StPlace(departure = "2026-12-09T12:00:00Z", scheduledDeparture = "2026-12-09T12:00:00Z", tz = "Europe/London", stopId = stop, parentId = parent),
            mode = mode, routeShortName = route, headsign = "x",
        )
        val reply = listOf(
            call("gb-dft-bods_490000108A", null, "43", "BUS"),
            call("gb-dft-bods_490000108B", null, "21", "BUS"),
            call("gb-dft-bods_9400ZZLUHAI1", "gb-dft-bods_940GZZLUHAI", "Victoria", "SUBWAY"),
        )
        val bus = Transitous.stopIcons(highbury).single { it.name == "Highbury & Islington Station" }
        assertTrue(!Transitous.isStation(bus))
        assertEquals(listOf("43", "21"), Transitous.ownTimes(reply, Transitous.boardIds(bus)).map { it.routeShortName })
        // By parent station: a call at a platform counts for its station's id.
        assertEquals(listOf("Victoria"), Transitous.ownTimes(reply, listOf("gb-dft-bods_940GZZLUHAI")).map { it.routeShortName })
        // A reply with no stop ids is kept whole.
        val bare = reply.map { it.copy(place = it.place.copy(stopId = null, parentId = null)) }
        assertEquals(3, Transitous.ownTimes(bare, Transitous.boardIds(bus)).size)
    }

    // National rail's "Stratford (London)", the DLR and the Underground were three station badges
    // within about 105 m. Stratford International (rail and DLR, about 500 m away) is a station of
    // its own; the bus station and the International's bus stop keep their icons.
    @Test fun `stratford is one station badge and stratford international another`() {
        val stops = listOf(
            ms("gb-national-rail_9100STFD", "gb-national-rail_910GSTFD", 51.541897, -0.003397, "BUS", "Stratford (London)"),
            ms("gb-national-rail_9100STFD1", "gb-national-rail_910GSTFD", 51.541897, -0.003397, "REGIONAL_RAIL", "Stratford (London)"),
            ms("gb-national-rail_9100STFD10", "gb-national-rail_910GSTFD", 51.541897, -0.003397, "REGIONAL_RAIL", "Stratford (London)"),
            ms("gb-dft-bods_9400ZZDLSTD3", "gb-dft-bods_940GZZDLSTD", 51.541016, -0.003075, "REGIONAL_RAIL", "Stratford DLR Station"),
            ms("gb-dft-bods_9400ZZDLSTD1", "gb-dft-bods_940GZZDLSTD", 51.540745, -0.004413, "REGIONAL_RAIL", "Stratford DLR Station"),
            ms("gb-dft-bods_490012904N", null, 51.541440, -0.002380, "BUS", "Stratford Bus Station"),
            ms("gb-dft-bods_490012904T", null, 51.540940, -0.002460, "BUS", "Stratford Bus Station"),
            ms("gb-dft-bods_9400ZZLUSTD3", "gb-dft-bods_940GZZLUSTD", 51.542330, -0.002541, "SUBWAY", "Stratford Underground Station"),
            ms("gb-dft-bods_9400ZZLUSTD1", "gb-dft-bods_940GZZLUSTD", 51.542328, -0.002311, "SUBWAY", "Stratford Underground Station"),
            ms("gb-national-rail_9100STFODOM2", "gb-national-rail_910GSTFODOM", 51.544827, -0.008778, "REGIONAL_RAIL", "Stratford International"),
            ms("gb-dft-bods_9400ZZDLSIT1", "gb-dft-bods_940GZZDLSIT", 51.545193, -0.009641, "REGIONAL_RAIL", "Stratford International DLR Station"),
            ms("gb-dft-bods_490018554C", null, 51.545450, -0.006630, "BUS", "Stratford International Station"),
        )
        assertEquals("stratford", Transitous.stationKey("Stratford (London)"))
        assertEquals("stratford", Transitous.stationKey("Stratford DLR Station"))
        assertEquals("stratford international", Transitous.stationKey("Stratford International DLR Station"))
        val icons = Transitous.stopIcons(stops)
        val stations = icons.filter { Transitous.isStation(it) }
        assertEquals(2, stations.size)
        val main = stations.single { "gb-national-rail_910GSTFD" in Transitous.boardIds(it) }
        assertEquals(setOf("gb-national-rail_910GSTFD", "gb-dft-bods_940GZZDLSTD", "gb-dft-bods_940GZZLUSTD"), Transitous.boardIds(main).toSet())
        assertEquals("Stratford (London)", main.name)
        val intl = stations.single { it !== main }
        assertEquals(setOf("gb-national-rail_910GSTFODOM", "gb-dft-bods_940GZZDLSIT"), Transitous.boardIds(intl).toSet())
        assertEquals(4, icons.size) // the two stations, the bus station, the International's bus stop
    }

    // Keys match whole, never by prefix, at any distance. Shepherd's Bush's Central line platforms
    // (one listed with no parent) are one station; the Overground's "Shepherds Bush" is another,
    // apart by the "(Central)" BODS puts in its name; Shepherd's Bush Market is a third.
    @Test fun `shepherds bush and shepherds bush market stay apart at any distance`() {
        assertEquals("shepherds bush", Transitous.stationKey("Shepherds Bush"))
        assertEquals(Transitous.stationKey("Shepherd's Bush"), Transitous.stationKey("Shepherds Bush"))
        assertTrue(Transitous.stationKey("Shepherd's Bush") != Transitous.stationKey("Shepherd's Bush Market Underground Station"))
        // Side by side, 40 m apart: still two.
        val close = Transitous.stopIcons(listOf(
            ms("a", null, 51.50500, -0.22000, "SUBWAY", "Shepherd's Bush Underground Station"),
            ms("b", null, 51.50536, -0.22000, "SUBWAY", "Shepherd's Bush Market Underground Station"),
        ))
        assertEquals(2, close.size)
        val icons = Transitous.stopIcons(listOf(
            ms("gb-dft-bods_9400ZZLUSBC1", "gb-dft-bods_940GZZLUSBC", 51.504562, -0.218129, "SUBWAY", "Shepherd's Bush (Central) Underground Station"),
            ms("gb-dft-bods_9400ZZLUSBC2", null, 51.504360, -0.217964, "SUBWAY", "Shepherd's Bush (Central Line)"),
            ms("gb-national-rail_9100SHPDSB1", "gb-national-rail_910GSHPDSB", 51.505283, -0.217654, "REGIONAL_RAIL", "Shepherds Bush"),
            ms("gb-dft-bods_9400ZZLUSBM2", "gb-dft-bods_940GZZLUSBM", 51.505993, -0.226330, "SUBWAY", "Shepherd's Bush Market Underground Station"),
            ms("gb-dft-bods_9400ZZLUSBM1", "gb-dft-bods_940GZZLUSBM", 51.505955, -0.226360, "SUBWAY", "Shepherd's Bush Market Underground Station"),
        ))
        assertEquals(3, icons.size)
        val central = icons.single { "gb-dft-bods_940GZZLUSBC" in Transitous.boardIds(it) }
        assertEquals(setOf("gb-dft-bods_940GZZLUSBC", "gb-dft-bods_9400ZZLUSBC2"), Transitous.boardIds(central).toSet())
    }

    // Two stations under one name with different lines in brackets, 168 m and 188 m apart: two
    // badges each. A bracket with a line in it stays in the key.
    @Test fun `edgware road and hammersmith keep their two stations each`() {
        val icons = Transitous.stopIcons(listOf(
            ms("gb-dft-bods_9400ZZLUERB1", "gb-dft-bods_940GZZLUERB", 51.520454, -0.170273, "SUBWAY", "Edgware Road (Bakerloo) Underground Station"),
            ms("gb-dft-bods_9400ZZLUERB2", "gb-dft-bods_940GZZLUERB", 51.520490, -0.170185, "SUBWAY", "Edgware Road (Bakerloo) Underground Station"),
            ms("gb-dft-bods_9400ZZLUERC1", "gb-dft-bods_940GZZLUERC", 51.519802, -0.167748, "SUBWAY", "Edgware Road (Circle Line) Underground Station"),
            ms("gb-dft-bods_9400ZZLUERC2", "gb-dft-bods_940GZZLUERC", 51.519802, -0.167734, "SUBWAY", "Edgware Road (Circle Line) Underground Station"),
            ms("gb-dft-bods_9400ZZLUHSC1", "gb-dft-bods_940GZZLUHSC", 51.493843, -0.225130, "SUBWAY", "Hammersmith (H&C Line) Underground Station"),
            ms("gb-dft-bods_9400ZZLUHSD1", "gb-dft-bods_940GZZLUHSD", 51.492496, -0.224073, "SUBWAY", "Hammersmith (Dist&Picc Line) Underground Station"),
            ms("gb-dft-bods_9400ZZLUHSD2", "gb-dft-bods_940GZZLUHSD", 51.492450, -0.224018, "SUBWAY", "Hammersmith (Dist&Picc Line) Underground Station"),
        ))
        assertEquals(4, icons.size)
        assertEquals(
            setOf("gb-dft-bods_940GZZLUERB", "gb-dft-bods_940GZZLUERC", "gb-dft-bods_940GZZLUHSC", "gb-dft-bods_940GZZLUHSD"),
            icons.map { Transitous.boardIds(it).single() }.toSet(),
        )
        assertTrue(Transitous.stationKey("Edgware Road (Bakerloo) Underground Station") != Transitous.stationKey("Edgware Road (Circle Line) Underground Station"))
        assertTrue(Transitous.stationKey("Hammersmith (H&C Line) Underground Station") != Transitous.stationKey("Hammersmith (Dist&Picc Line) Underground Station"))
        assertEquals("bond st elizabeth", Transitous.stationKey("Bond Street (Elizabeth line)"))
    }

    // Bond Street in the live feeds: the Underground station and a platform listed on its own fold;
    // the Elizabeth line (named for its line) and the bus stop keep their own icons (issue #999).
    @Test fun `bond street keeps the elizabeth line and its bus stop apart`() {
        val icons = Transitous.stopIcons(listOf(
            ms("gb-national-rail_9100BONDSTA", "gb-national-rail_910GBONDST", 51.514000, -0.150000, "REGIONAL_RAIL", "Bond Street (Elizabeth line)"),
            ms("gb-dft-bods_9400ZZLUBND1", "gb-dft-bods_940GZZLUBND", 51.514416, -0.149444, "SUBWAY", "Bond Street Underground Station"),
            ms("gb-dft-bods_9400ZZLUBND4", null, 51.514297, -0.149377, "SUBWAY", "Bond Street Station"),
            ms("b", null, 51.51460, -0.14900, "BUS", "Bond Street"),
        ))
        assertEquals(3, icons.size)
        val tube = icons.single { "gb-dft-bods_940GZZLUBND" in Transitous.boardIds(it) }
        assertEquals(setOf("gb-dft-bods_940GZZLUBND", "gb-dft-bods_9400ZZLUBND4"), Transitous.boardIds(tube).toSet())
    }

    // Vienna's main station in every feed that lists it ("Wien Hbf", "Wien HBF (AT)", "Wien
    // Hauptbahnhof", the city's trams and U1 under one parent) is one badge. The tram stop
    // "Hauptbahnhof Ost", the bus stop "Hauptbahnhof Süd" and a coach stop keep their icons, and the
    // board asks for at most BOARD_MAX_IDS ids.
    @Test fun `wien hauptbahnhof is one station badge`() {
        val at26 = "at-Railway-Current-Reference-Data-2026_Pat:49:1349"
        val pta = "at-PTA-Eastern-Region-Flex-2026_Pat:49:1349"
        val icons = Transitous.stopIcons(listOf(
            ms("it-trenitalia_810001003", null, 48.185088, 16.377053, "NIGHT_RAIL", "Wien HBF"),
            ms("de-DELFI_at:49:1349", null, 48.185100, 16.377113, "HIGHSPEED_RAIL,LONG_DISTANCE", "Wien Hbf"),
            ms("ch-opentransportdataswiss27_8101003", "ch-opentransportdataswiss27_Parent8101003", 48.185097, 16.377113, "LONG_DISTANCE", "Wien Hbf"),
            ms("hu-mav_1:008101003_0", "hu-mav_1:008101003", 48.185000, 16.377222, "LONG_DISTANCE,NIGHT_RAIL,REGIONAL_RAIL", "Wien Hbf"),
            ms("pl-Polish-Trains_243509_FALLBACK", "pl-Polish-Trains_243509", 48.184845, 16.378105, "LONG_DISTANCE", "Wien Hauptbahnhof"),
            ms("at-Railway-Current-Reference-Data-2026_at:49:1349:0:31", at26, 48.184960, 16.378479, "REGIONAL_RAIL", "Wien Hauptbahnhof"),
            ms("at-Railway-Current-Reference-Data-2027_at:49:1349:0:31", "at-Railway-Current-Reference-Data-2027_Pat:49:1349", 48.184960, 16.378479, "REGIONAL_RAIL", "Wien Hauptbahnhof"),
            ms("at-Railway-Current-Reference-Data-2026_at:49:1349:0:34", at26, 48.185966, 16.375147, "REGIONAL_RAIL,SUBURBAN", "Wien Hauptbahnhof"),
            ms("at-PTA-Eastern-Region-Flex-2026_at:49:1349:0:2", pta, 48.186062, 16.374761, "TRAM", "Wien Hauptbahnhof"),
            ms("at-PTA-Eastern-Region-Flex-2026_at:49:1349:0:3", pta, 48.187128, 16.373584, "SUBWAY", "Wien Hauptbahnhof"),
            ms("at-PTA-Eastern-Region-Flex-2026_at:49:1349:0:26", pta, 48.186080, 16.375524, "BUS", "Wien Hauptbahnhof"),
            ms("be-sncb_8101003", null, 48.184586, 16.379010, "HIGHSPEED_RAIL", "Wien HBF (AT)"),
            ms("at-PTA-Eastern-Region-Flex-2026_at:49:1358:0:2", null, 48.184343, 16.376979, "BUS", "Wien Hauptbahnhof Süd"),
            ms("at-PTA-Eastern-Region-Flex-2026_at:49:905:0:2", "at-PTA-Eastern-Region-Flex-2026_Pat:49:905", 48.184781, 16.380573, "TRAM", "Wien Hauptbahnhof Ost"),
            ms("eu-flixbus_af45857c-7c7e-4f0e-bae2-3646074c0a3d", null, 48.185257, 16.372524, "COACH", "Vienna Central Station"),
        ))
        assertEquals("wien hauptbahnhof", Transitous.stationKey("Wien HBF (AT)"))
        val hbf = icons.filter { Transitous.isStation(it) && it.name != "Wien Hauptbahnhof Ost" }
        assertEquals(1, hbf.size)
        assertEquals("Wien Hauptbahnhof", hbf.single().name)
        val ids = Transitous.boardIds(hbf.single())
        assertEquals(Transitous.BOARD_MAX_IDS, ids.size)
        assertTrue(pta in ids && at26 in ids)
        assertEquals(4, icons.size)
    }

    // A stop with no modes has nothing calling at it: an entrance or a generic node, should the
    // service list one. It never joins, starts or links a group, and no board asks for it. Platforms
    // with one name and no parent, one per direction, are still one badge.
    @Test fun `a stop with no modes links nothing and platforms under one name are one badge`() {
        val icons = Transitous.stopIcons(listOf(
            ms("p", "P", 38.5440, -121.7400, "SUBWAY", "Main Street Station"),
            ms("t", null, 38.5444, -121.7400, "REGIONAL_RAIL", "Depot"),
            // An entrance of P, on top of the rail stop T: it would chain the two.
            Transitous.MapStop(name = "Main Street Station Entrance A", stopId = "e", parentId = "P", lat = 38.54440, lon = -121.74000),
            // Platforms of one station, one per direction, no parent, 40 m apart.
            ms("nb", null, 38.5500, -121.7400, "SUBWAY", "Oak Station"),
            ms("sb", null, 38.5500, -121.7395, "SUBWAY", "Oak Station"),
        ))
        assertEquals(3, icons.size)
        assertTrue(icons.none { "e" in Transitous.boardIds(it) || it.stopId == "e" })
        assertEquals(setOf("nb", "sb"), Transitous.boardIds(icons.single { it.name == "Oak Station" }).toSet())
        // A reply with no modes at all (an older reply shape) keeps every stop.
        assertEquals(1, Transitous.stopIcons(listOf(Transitous.MapStop(name = "X", stopId = "x", lat = 1.0, lon = 1.0))).size)
    }
}
