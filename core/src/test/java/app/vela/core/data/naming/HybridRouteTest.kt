package app.vela.core.data.naming

import app.vela.core.model.LatLng
import app.vela.core.model.Lane
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.RoadRename
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.model.RouteSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HybridRouteTest {
    // The Davis fixture corner; 0.001 deg of latitude is about 111 m, of longitude about 87 m.
    private fun p(dLat: Double, dLng: Double) = LatLng(38.54 + dLat, -121.74 + dLng)

    // The open route: north 4.4 km, with a left turn at 3.3 km (kept going north for the test's
    // purposes; only the maneuver matters).
    private val openLine = listOf(p(0.0, 0.0), p(0.04, 0.0))
    // Google: the same, except it steps one block east between 1.1 km and 2.2 km.
    private val googleLine = listOf(p(0.0, 0.0), p(0.01, 0.0), p(0.01, 0.003), p(0.02, 0.003), p(0.02, 0.0), p(0.04, 0.0))

    private fun man(type: ManeuverType, at: LatLng, dist: Double, road: String? = null, lanes: List<Lane> = emptyList()) =
        Maneuver(type, type.name, at, dist, dist / 10, road = road, lanes = lanes)

    private fun route(line: List<LatLng>, ms: List<Maneuver>, source: RouteSource) = Route(
        polyline = line, legs = listOf(RouteLeg(4500.0, 450.0, 500.0, ms)), distanceMeters = 4500.0,
        durationSeconds = 450.0, durationInTrafficSeconds = 500.0, source = source,
    )

    private val lanes = listOf(Lane(listOf("left"), true), Lane(listOf("straight"), false))
    private val open = route(
        openLine,
        listOf(
            man(ManeuverType.DEPART, p(0.0, 0.0), 3330.0, "First St"),
            man(ManeuverType.TURN_LEFT, p(0.03, 0.0), 1110.0, "Oak Ave", lanes),
            man(ManeuverType.ARRIVE, p(0.04, 0.0), 0.0),
        ),
        RouteSource.OSRM,
    )
    private val google = route(googleLine, emptyList(), RouteSource.GOOGLE_NAMED)

    @Test fun findsTheBlockWhereGoogleStepsAside() {
        val s = HybridRoute.stretches(googleLine, openLine)
        assertEquals(1, s.size)
        // The jog starts 1.1 km along and is about 1.6 km of line; padded 90 m each side.
        assertTrue("from ${s[0].fromM}", s[0].fromM in 950.0..1150.0)
        assertTrue("to ${s[0].toM}", s[0].toM in 2600.0..2900.0)
    }

    @Test fun aLaneBesideTheStreetIsADifferentWay() {
        // Google drives an aisle about 18 m east of the open route's street for 300 m.
        val aisle = listOf(p(0.0, 0.0), p(0.001, 0.0002), p(0.0037, 0.0002), p(0.0047, 0.0), p(0.04, 0.0))
        assertEquals(1, HybridRoute.stretches(aisle, openLine).size)
    }

    @Test fun twoShortDeparturesCloseTogetherAreOne() {
        // Off for 70 m, across the open route, off again for 70 m: one stretch, not none.
        val weave = listOf(p(0.0, 0.0), p(0.0002, 0.0003), p(0.0008, 0.0003), p(0.001, -0.0003), p(0.0016, -0.0003), p(0.0018, 0.0), p(0.04, 0.0))
        assertEquals(1, HybridRoute.stretches(weave, openLine).size)
    }

    @Test fun twoTurnsOfOneSourceAFewMetersApartBothStay() {
        val s = HybridRoute.stretches(googleLine, openLine).single()
        val len = s.toM - s.fromM
        val named = listOf(
            man(ManeuverType.DEPART, p(0.01, 0.0), 100.0),
            man(ManeuverType.TURN_RIGHT, p(0.01, 0.0), 20.0),
            man(ManeuverType.TURN_LEFT, p(0.01, 0.0002), len - 120.0, "G Street"),
            man(ManeuverType.ARRIVE, p(0.02, 0.0), 0.0),
        )
        val r = HybridRoute.stitch(google, open, listOf(s to named))
        assertNotNull(r)
        assertTrue("the left onto the street survives: ${r!!.maneuvers.map { it.type to it.road }}", r.maneuvers.any { it.road == "G Street" })
        assertTrue(r.maneuvers.any { it.type == ManeuverType.TURN_RIGHT })
    }

    @Test fun theSameRoadDrawnALaneOverIsNot() {
        val lane = listOf(p(0.0, 0.0), p(0.001, 0.00008), p(0.039, 0.00008), p(0.04, 0.0)) // about 7 m
        assertTrue(HybridRoute.stretches(lane, openLine).isEmpty())
    }

    @Test fun comingBackAlongTheOpenRoutesStreetIsADifferentWay() {
        // Google: north 600 m up the open route's street, a U-turn in the road, back down it and
        // on south. The way back runs on the open route's line, the other way.
        val back = listOf(p(0.0, 0.0), p(0.0054, 0.0), p(0.0054, 0.00002), p(0.0, 0.00002), p(-0.01, 0.00002))
        val s = HybridRoute.stretches(back, openLine)
        assertEquals(1, s.size)
        assertTrue("from ${s[0].fromM}: the U-turn and the way back are in it", s[0].fromM in 400.0..600.0)
    }

    @Test fun theSameWayHasNoStretches() {
        assertTrue(HybridRoute.stretches(openLine, openLine).isEmpty())
    }

    @Test fun aStretchThatStartsWithARampOntoTheRoadTheCarIsOnSaysToStayOnIt() {
        // The open router's step on the Interstate carries its name only, no ref. Google's line
        // leaves the open route by a left-hand ramp that carries the same Interstate, and the
        // stretch's steps begin with that ramp, so the step before it is the open router's.
        val onI80 = route(
            openLine,
            listOf(man(ManeuverType.DEPART, p(0.0, 0.0), 4440.0, "I 80"), man(ManeuverType.ARRIVE, p(0.04, 0.0), 0.0)),
            RouteSource.OSRM,
        )
        val s = HybridRoute.stretches(googleLine, openLine).single()
        val len = s.toM - s.fromM
        val rampText = app.vela.core.data.RouteGeometry.osrmPhrase("on ramp", "slight left", "I 80", null, null, null)
        val named = listOf(
            man(ManeuverType.DEPART, p(0.01, 0.0), 100.0),
            Maneuver(
                ManeuverType.RAMP_LEFT, rampText, p(0.01, 0.0), len - 100.0, (len - 100.0) / 25.0, road = "I 80", ref = "I 80",
                instructionNoRoad = app.vela.core.data.RouteGeometry.osrmPhrase("on ramp", "slight left", null, null, null, null),
            ),
            man(ManeuverType.ARRIVE, p(0.02, 0.0), 0.0),
        )
        assertEquals("Take the ramp on the left onto I 80", rampText)
        // On its own the piece has nothing before the ramp to say which road the car is on.
        assertEquals(named, app.vela.core.data.RouteGeometry.stayOnForks(named))
        val out = HybridRoute.stitch(google, onI80, listOf(s to named))!!
        val keep = out.maneuvers.single { it.type != ManeuverType.DEPART && it.type != ManeuverType.ARRIVE }
        assertEquals(ManeuverType.KEEP_LEFT, keep.type)
        assertEquals("Keep left to stay on I 80", keep.instruction)
        assertEquals("Keep left", keep.instructionNoRoad)
        // A second run over the stitched steps changes nothing.
        assertEquals(out.maneuvers, app.vela.core.data.RouteGeometry.stayOnForks(out.maneuvers))
    }

    @Test fun stitchKeepsTheOpenTurnsOutsideAndTheNamedTurnsInside() {
        val s = HybridRoute.stretches(googleLine, openLine).single()
        val len = s.toM - s.fromM
        // What LineNamer would return for the slice: its own depart, four turns, its own arrive.
        val named = listOf(
            man(ManeuverType.DEPART, p(0.0, 0.0), 100.0),
            man(ManeuverType.TURN_RIGHT, p(0.01, 0.0), 260.0, "Elm St"),
            man(ManeuverType.TURN_LEFT, p(0.01, 0.003), 1110.0, "Second St"),
            man(ManeuverType.TURN_LEFT, p(0.02, 0.003), 260.0, "Pine St"),
            man(ManeuverType.TURN_RIGHT, p(0.02, 0.0), len - 1730.0, "First St"),
            man(ManeuverType.ARRIVE, p(0.021, 0.0), 0.0),
        )
        val out = HybridRoute.stitch(google, open, listOf(s to named))
        assertNotNull(out)
        val types = out!!.maneuvers.map { it.type }
        assertEquals(
            listOf(
                ManeuverType.DEPART, ManeuverType.TURN_RIGHT, ManeuverType.TURN_LEFT, ManeuverType.TURN_LEFT,
                ManeuverType.TURN_RIGHT, ManeuverType.TURN_LEFT, ManeuverType.ARRIVE,
            ),
            types,
        )
        assertEquals(RouteSource.GOOGLE_HYBRID, out.source)
        assertEquals(googleLine, out.polyline)
        // The open router's turn kept its lanes; the named ones have none.
        assertEquals(lanes, out.maneuvers[5].lanes)
        assertEquals("Elm St", out.maneuvers[1].road)
        // The step lengths tile Google's line.
        val total = out.maneuvers.sumOf { it.distanceMeters }
        assertEquals(4960.0, total, 80.0)
        assertEquals(0.0, out.maneuvers.last().distanceMeters, 0.0)
    }

    @Test fun aRenameBeforeTheStretchsFirstTurnIsKeptOnTheStepThatRunsPastIt() {
        val s = HybridRoute.stretches(googleLine, openLine).single()
        val len = s.toM - s.fromM
        // The slice's own start (dropped: the slice begins mid-road) carries the road's new name
        // 50 m in, before the slice's first turn.
        val named = listOf(
            man(ManeuverType.DEPART, p(0.0, 0.0), 100.0).copy(renames = listOf(RoadRename(50.0, "Main St", null))),
            man(ManeuverType.TURN_RIGHT, p(0.01, 0.0), 260.0, "Elm St"),
            man(ManeuverType.TURN_LEFT, p(0.01, 0.003), 1110.0, "Second St"),
            man(ManeuverType.TURN_LEFT, p(0.02, 0.003), 260.0, "Pine St"),
            man(ManeuverType.TURN_RIGHT, p(0.02, 0.0), len - 1730.0, "First St"),
            man(ManeuverType.ARRIVE, p(0.021, 0.0), 0.0),
        )
        val out = HybridRoute.stitch(google, open, listOf(s to named))!!
        val dep = out.maneuvers.first()
        assertEquals("First St", dep.road)
        assertEquals(listOf("Main St"), dep.renames.map { it.road })
        assertEquals(s.fromM + 50.0, dep.renames.single().atMeters, 1.0)
        assertEquals("Main St", dep.roadAt(s.fromM + 60.0).first)
        assertEquals("First St", dep.roadAt(s.fromM + 40.0).first)
    }

    @Test fun anOpenExitKeepsOnlyTheLaneThatLeadsToTheForkOnItsRamp() {
        // Past Google's jog, an exit with five lanes at the gore (the right two usable by the
        // router's flags) and its ramp forking right 345 m on (two lanes, the right one usable).
        val gore = listOf(
            Lane(listOf("none"), false), Lane(listOf("none"), false), Lane(listOf("none"), false),
            Lane(listOf("straight", "slight right"), true), Lane(listOf("slight right"), true),
        )
        val split = listOf(Lane(listOf("slight left"), false), Lane(listOf("slight right"), true))
        val openX = route(
            openLine,
            listOf(
                man(ManeuverType.DEPART, p(0.0, 0.0), 3000.0, "First St"),
                man(ManeuverType.RAMP_RIGHT, p(0.027, 0.0), 345.0, lanes = gore),
                man(ManeuverType.FORK_RIGHT, p(0.0301, 0.0), 1100.0, lanes = split),
                man(ManeuverType.ARRIVE, p(0.04, 0.0), 0.0),
            ),
            RouteSource.OSRM,
        )
        val s = HybridRoute.stretches(googleLine, openLine).single()
        val len = s.toM - s.fromM
        val named = listOf(
            man(ManeuverType.DEPART, p(0.0, 0.0), 100.0),
            man(ManeuverType.TURN_RIGHT, p(0.01, 0.0), 260.0, "Elm St"),
            man(ManeuverType.TURN_LEFT, p(0.01, 0.003), 1110.0, "Second St"),
            man(ManeuverType.TURN_LEFT, p(0.02, 0.003), 260.0, "Pine St"),
            man(ManeuverType.TURN_RIGHT, p(0.02, 0.0), len - 1730.0, "First St"),
            man(ManeuverType.ARRIVE, p(0.021, 0.0), 0.0),
        )
        val out = HybridRoute.stitch(google, openX, listOf(s to named))!!
        val ramp = out.maneuvers.single { it.type == ManeuverType.RAMP_RIGHT }
        assertEquals(listOf(false, false, false, false, true), ramp.lanes.map { it.valid })
        assertEquals(split, out.maneuvers.single { it.type == ManeuverType.FORK_RIGHT }.lanes)
    }

    @Test fun anOpenRenameInsideAStretchIsNotCarried() {
        val s = HybridRoute.stretches(googleLine, openLine).single()
        val len = s.toM - s.fromM
        // The open router renames its road where Google's line has stepped aside: not Google's road.
        val openR = route(
            openLine,
            listOf(
                man(ManeuverType.DEPART, p(0.0, 0.0), 3330.0, "First St").copy(renames = listOf(RoadRename(s.fromM + 300.0, "Other St", null))),
                man(ManeuverType.TURN_LEFT, p(0.03, 0.0), 1110.0, "Oak Ave", lanes),
                man(ManeuverType.ARRIVE, p(0.04, 0.0), 0.0),
            ),
            RouteSource.OSRM,
        )
        val named = listOf(
            man(ManeuverType.DEPART, p(0.0, 0.0), 100.0),
            man(ManeuverType.TURN_RIGHT, p(0.01, 0.0), 260.0, "Elm St"),
            man(ManeuverType.TURN_LEFT, p(0.01, 0.003), 1110.0, "Second St"),
            man(ManeuverType.TURN_LEFT, p(0.02, 0.003), 260.0, "Pine St"),
            man(ManeuverType.TURN_RIGHT, p(0.02, 0.0), len - 1730.0, "First St"),
            man(ManeuverType.ARRIVE, p(0.021, 0.0), 0.0),
        )
        val out = HybridRoute.stitch(google, openR, listOf(s to named))!!
        assertTrue(out.maneuvers.none { m -> m.renames.any { it.road == "Other St" } })
    }

    @Test fun aTurnOntoTheRoadTheStepBeforeNamedDropsTheNameAcrossTheSeam() {
        val s = HybridRoute.stretches(googleLine, openLine).single()
        val len = s.toM - s.fromM
        fun turn(type: ManeuverType, at: LatLng, dist: Double, road: String) =
            Maneuver(type, "Turn onto $road", at, dist, dist / 10, road = road, instructionNoRoad = "Turn")
        fun named(first: String) = listOf(
            man(ManeuverType.DEPART, p(0.0, 0.0), 100.0),
            turn(ManeuverType.TURN_RIGHT, p(0.01, 0.0), 260.0, first),
            turn(ManeuverType.TURN_LEFT, p(0.01, 0.003), 1110.0, "Second St"),
            turn(ManeuverType.TURN_LEFT, p(0.02, 0.003), 260.0, "Pine St"),
            turn(ManeuverType.TURN_RIGHT, p(0.02, 0.0), len - 1730.0, "First St"),
            man(ManeuverType.ARRIVE, p(0.021, 0.0), 0.0),
        )
        // The open route's own first step names First St to the driver.
        val told = open.copy(legs = listOf(open.legs.single().let { l ->
            l.copy(maneuvers = l.maneuvers.mapIndexed { i, m -> if (i == 0) m.copy(instruction = "Head out on First St", instructionNoRoad = "Start your route") else m })
        }))
        val same = HybridRoute.stitch(google, told, listOf(s to named("First St")))!!
        assertEquals("the driver was just told First St", "Turn", same.maneuvers[1].instruction)
        assertEquals("the road is still known for the banner", "First St", same.maneuvers[1].road)
        val other = HybridRoute.stitch(google, told, listOf(s to named("Elm St")))!!
        assertEquals("Turn onto Elm St", other.maneuvers[1].instruction)
        assertEquals("inside one source the rule is that source's own", "Turn onto First St", same.maneuvers[4].instruction)
    }

    @Test fun anOpenTurnInsideTheStretchIsDropped() {
        // The open router turns at 1.6 km, in the block Google went around: that turn is not Google's.
        val open2 = open.copy(
            legs = listOf(
                RouteLeg(4500.0, 450.0, 500.0, listOf(
                    man(ManeuverType.DEPART, p(0.0, 0.0), 1600.0, "First St"),
                    man(ManeuverType.TURN_RIGHT, p(0.0145, 0.0), 2800.0, "Closed Rd"),
                    man(ManeuverType.ARRIVE, p(0.04, 0.0), 0.0),
                )),
            ),
        )
        val s = HybridRoute.stretches(googleLine, openLine).single()
        val named = listOf(
            man(ManeuverType.DEPART, p(0.0, 0.0), 100.0),
            man(ManeuverType.TURN_RIGHT, p(0.01, 0.0), 1000.0, "Elm St"),
            man(ManeuverType.ARRIVE, p(0.021, 0.0), 0.0),
        )
        val out = HybridRoute.stitch(google, open2, listOf(s to named))!!
        assertTrue(out.maneuvers.none { it.road == "Closed Rd" })
    }

    @Test fun anOpenExitThatGoogleDoesNotTakeIsNeverReadOut() {
        // The open router leaves the shared road on a slow fork: its line peels off at 1.1 km and
        // is only 25 m away some 300 m later. Google goes straight on.
        val straight = listOf(p(0.0, 0.0), p(0.04, 0.0))
        val forked = listOf(p(0.0, 0.0), p(0.01, 0.0), p(0.013, 0.0003), p(0.02, 0.004), p(0.04, 0.004))
        val openForked = route(
            forked,
            listOf(
                man(ManeuverType.DEPART, p(0.0, 0.0), 1110.0, "First St"),
                man(ManeuverType.RAMP_RIGHT, p(0.01, 0.0), 3500.0, "Exit 12"),
                man(ManeuverType.ARRIVE, p(0.04, 0.004), 0.0),
            ),
            RouteSource.OSRM,
        )
        val g = route(straight, emptyList(), RouteSource.GOOGLE_NAMED)
        val st = HybridRoute.stretches(straight, forked)
        assertTrue(st.isNotEmpty())
        // The stretch reaches back toward the fork, well before where the lines are 25 m apart.
        assertTrue("from ${st[0].fromM}", st[0].fromM <= 1200.0)
        val named = st.map { it to listOf(man(ManeuverType.DEPART, p(0.0, 0.0), it.toM - it.fromM), man(ManeuverType.ARRIVE, p(0.04, 0.0), 0.0)) }
        val out = HybridRoute.stitch(g, openForked, named)!!
        assertTrue(out.maneuvers.none { it.road == "Exit 12" })
    }

    @Test fun aTurnBothMakeBeforeGoogleLeavesIsCoveredByTheStretch() {
        // Both turn right at 550 m; Google leaves that street 220 m later, the open route does not.
        val openL = listOf(p(0.0, 0.0), p(0.005, 0.0), p(0.005, 0.03))
        val googleL = listOf(p(0.0, 0.0), p(0.005, 0.0), p(0.005, 0.0025), p(0.02, 0.0025), p(0.02, 0.03))
        val o = route(
            openL,
            listOf(man(ManeuverType.DEPART, p(0.0, 0.0), 555.0, "First St"), man(ManeuverType.TURN_RIGHT, p(0.005, 0.0), 2600.0, "Pine St"), man(ManeuverType.ARRIVE, p(0.005, 0.03), 0.0)),
            RouteSource.OSRM,
        )
        val st = HybridRoute.stretchesFor(googleL, o)
        assertTrue("the shared right turn is inside a stretch: $st", st.any { 555.0 >= it.fromM && 555.0 <= it.toM })
    }

    // A freeway north along the open route. Google takes an exit at 2 km whose ramp runs 8 m beside
    // the freeway (inside OFF_M and TIGHT_M) to a fork at about 2.27 km, keeps left there (the
    // other branch bears off harder) and bears off east. The open route goes straight on with no
    // step at the gore, so Google's line leaves it only past the fork.
    private val gore = p(0.018, 0.0)
    private val rampFork = p(0.0204, 0.000092)
    private val exitLine = listOf(p(0.0, 0.0), gore, p(0.0185, 0.000092), rampFork, p(0.0225, 0.0006), p(0.024, 0.004), p(0.04, 0.004))
    private val goreM get() = HybridRoute.lengthOf(listOf(p(0.0, 0.0), gore))
    private val forkM get() = HybridRoute.lengthOf(listOf(p(0.0, 0.0), gore, p(0.0185, 0.000092), rampFork))
    private val straightOn = route(openLine, listOf(man(ManeuverType.DEPART, p(0.0, 0.0), 4440.0, "I 80"), man(ManeuverType.ARRIVE, p(0.04, 0.0), 0.0)), RouteSource.OSRM)
    private val exit4 = app.vela.core.model.ExitSign(gore, "4", "Covell Blvd", left = false)

    @Test fun anExitWhoseGoreIsOnTheOpenRoutesPartGetsAStretchBackToBeforeIt() {
        // Without Google's exit the stretch begins near the fork on the ramp, past the gore.
        val plain = HybridRoute.stretchesFor(exitLine, straightOn)
        assertEquals(1, plain.size)
        assertTrue("from ${plain[0].fromM}, gore $goreM", plain[0].fromM > goreM)
        // With it, the stretch reaches back onto the freeway before the gore.
        val st = HybridRoute.stretchesFor(exitLine, straightOn, exits = listOf(exit4))
        assertEquals(1, st.size)
        assertTrue("from ${st[0].fromM}, gore $goreM", st[0].fromM <= goreM - 150.0)
        assertEquals(plain[0].toM, st[0].toM, 1.0)
    }

    @Test fun theExitIsSaidOnceItsStretchReachesBackOverTheGore() {
        val google = route(exitLine, emptyList(), RouteSource.GOOGLE_NAMED).copy(exitSigns = listOf(exit4))
        // What the matcher gives for the stretch: the exit when the slice starts before the gore,
        // and the keep left at the fork on the ramp.
        fun named(s: HybridRoute.Stretch, withExit: Boolean) = s to listOfNotNull(
            man(ManeuverType.DEPART, p(0.0, 0.0), (if (withExit) goreM else forkM) - s.fromM),
            if (withExit) Maneuver(ManeuverType.RAMP_RIGHT, "Take exit 4 toward Covell Blvd", gore, forkM - goreM, 15.0) else null,
            Maneuver(ManeuverType.KEEP_LEFT, "Keep left toward Covell Blvd", rampFork, 2000.0, 90.0),
            man(ManeuverType.ARRIVE, p(0.04, 0.004), 0.0),
        )
        fun unsaid(r: app.vela.core.model.Route): List<HybridRoute.GoogleStep> {
            var at = 0.0
            return HybridRoute.googleStepsWithout(r.maneuvers.map { m -> HybridRoute.StepAt(at, m.type, app.vela.core.nav.ExitLabel.of(m.instruction)).also { at += m.distanceMeters } }, exitLine, listOf(exit4), emptyList())
        }
        // The stretch as it was: its steps begin at the fork, and the exit has no step.
        val before = HybridRoute.stitch(google, straightOn, listOf(named(HybridRoute.stretchesFor(exitLine, straightOn).single(), withExit = false)))!!
        assertTrue(before.maneuvers.none { it.type == ManeuverType.RAMP_RIGHT })
        assertEquals(1, unsaid(before).size)
        // Widened back over the gore, the stretch's own exit step is kept, at the gore.
        val st = HybridRoute.stretchesFor(exitLine, straightOn, exits = google.exitSigns).single()
        val after = HybridRoute.stitch(google, straightOn, listOf(named(st, withExit = true)))!!
        assertEquals(listOf(ManeuverType.DEPART, ManeuverType.RAMP_RIGHT, ManeuverType.KEEP_LEFT, ManeuverType.ARRIVE), after.maneuvers.map { it.type })
        assertEquals(goreM, after.maneuvers[0].distanceMeters, 30.0)
        assertTrue(unsaid(after).isEmpty())
    }

    @Test fun anExitTheOpenRouteAlreadySaysAddsNoStretch() {
        val takes = route(
            exitLine,
            listOf(
                man(ManeuverType.DEPART, p(0.0, 0.0), 2000.0, "I 80"),
                Maneuver(ManeuverType.RAMP_RIGHT, "Take exit 4 toward Covell Blvd", gore, 2700.0, 150.0),
                man(ManeuverType.ARRIVE, p(0.04, 0.004), 0.0),
            ),
            RouteSource.OSRM,
        )
        assertTrue(HybridRoute.stretchesFor(exitLine, takes, exits = listOf(exit4)).isEmpty())
        // Google's exit on the other side, with no number to tie it to this one, is not this one.
        assertEquals(1, HybridRoute.stretchesFor(exitLine, takes, exits = listOf(exit4.copy(left = true, number = null))).size)
        // Google's point for the exit 250 m past the router's step, outside the window that starts
        // 150 m before Google's point: the exit's own number still says it is this one.
        val late = exit4.copy(at = p(0.02025, 0.000092))
        assertTrue(HybridRoute.stretchesFor(exitLine, takes, exits = listOf(late)).isEmpty())
        assertEquals(1, HybridRoute.stretchesFor(exitLine, takes, exits = listOf(late.copy(number = "5"))).size)
    }

    @Test fun aGoogleTurnTheOpenRouteDoesNotSayGetsAStretch() {
        // North 1.1 km, a right-angle right, east 1.3 km: both routes, and the open router says
        // nothing at the corner.
        val corner = p(0.01, 0.0)
        val line = listOf(p(0.0, 0.0), corner, p(0.01, 0.015))
        val cornerM = HybridRoute.lengthOf(listOf(p(0.0, 0.0), corner))
        val silent = route(line, listOf(man(ManeuverType.DEPART, p(0.0, 0.0), 2400.0, "First St"), man(ManeuverType.ARRIVE, p(0.01, 0.015), 0.0)), RouteSource.OSRM)
        val right = app.vela.core.model.StepName(corner, "B Street", left = false)
        assertTrue(HybridRoute.stretchesFor(line, silent).isEmpty())
        val st = HybridRoute.stretchesFor(line, silent, turns = listOf(right)).single()
        assertTrue("$st", st.fromM <= cornerM - 60.0 && st.toM >= cornerM + 60.0)
        // The open router's own right turn there is that turn.
        val says = route(line, listOf(man(ManeuverType.DEPART, p(0.0, 0.0), cornerM, "First St"), man(ManeuverType.TURN_RIGHT, corner, 1300.0, "B Street"), man(ManeuverType.ARRIVE, p(0.01, 0.015), 0.0)), RouteSource.OSRM)
        assertTrue(HybridRoute.stretchesFor(line, says, turns = listOf(right)).isEmpty())
        // A Google step with a side where the line does not bend (a keep on a straight road) is no turn.
        val keep = app.vela.core.model.StepName(p(0.005, 0.0), "First St", left = true)
        assertTrue(HybridRoute.stretchesFor(line, silent, turns = listOf(keep)).isEmpty())
    }

    // One freeway north 1.1 km, then a split: the line bears 10 degrees right onto another freeway
    // for 1.1 km. The open router drives the same way and says nothing at the split.
    private val split = p(0.01, 0.0)
    private val splitLine = listOf(p(0.0, 0.0), split, p(0.02, 0.00225))
    private val splitM get() = HybridRoute.lengthOf(listOf(p(0.0, 0.0), split))
    private val splitEnd get() = HybridRoute.lengthOf(splitLine)
    private val noStep = route(splitLine, listOf(man(ManeuverType.DEPART, p(0.0, 0.0), 2240.0, "I 80"), man(ManeuverType.ARRIVE, p(0.02, 0.00225), 0.0)), RouteSource.OSRM)
    private val slightRight = app.vela.core.model.StepName(split, "US-50 E", left = false, kind = app.vela.core.model.StepKind.SLIGHT)

    @Test fun aKeepOntoAnotherRoadCountsWhereTheLineHardlyBends() {
        // Google's "Turn slightly right onto US-50 E" at the gore gets a stretch from 150 + 90 m
        // before it to 400 + 90 m after, as an exit does.
        val st = HybridRoute.stretchesFor(splitLine, noStep, turns = listOf(slightRight)).single()
        assertTrue("$st, split $splitM", st.fromM <= splitM - 240.0 && st.toM >= minOf(splitM + 490.0, splitEnd) - 1.0)
        val unsaid = HybridRoute.googleStepsWithout(listOf(HybridRoute.StepAt(0.0, ManeuverType.DEPART), HybridRoute.StepAt(splitEnd, ManeuverType.ARRIVE)), splitLine, emptyList(), listOf(slightRight))
        assertEquals(listOf(true to false), unsaid.map { it.keep to it.left })
        // The open router's keep right 100 m past Google's point is that step.
        val forkAt = p(0.010887, 0.0002)
        val keeps = route(
            splitLine,
            listOf(man(ManeuverType.DEPART, p(0.0, 0.0), splitM + 100.0, "I 80"), man(ManeuverType.FORK_RIGHT, forkAt, 1030.0, "US 50"), man(ManeuverType.ARRIVE, p(0.02, 0.00225), 0.0)),
            RouteSource.OSRM,
        )
        assertTrue(HybridRoute.stretchesFor(splitLine, keeps, turns = listOf(slightRight)).isEmpty())
    }

    @Test fun aKeepThatStaysOnTheRoadOrAPlainStepWithNoBendIsNoStep() {
        assertTrue(HybridRoute.stretchesFor(splitLine, noStep, turns = listOf(slightRight.copy(stays = true))).isEmpty())
        assertTrue(HybridRoute.stretchesFor(splitLine, noStep, turns = listOf(slightRight.copy(kind = null))).isEmpty())
        app.vela.core.config.TuneOverride.reader = { key -> if (key == "googleKeepSteps") 0.0 else null }
        try {
            assertTrue(HybridRoute.stretchesFor(splitLine, noStep, turns = listOf(slightRight)).isEmpty())
        } finally {
            app.vela.core.config.TuneOverride.reader = null
        }
    }

    @Test fun aForkThatFollowsTheExitsSignFoldsOnlyWhereGooglesStepsHaveNone() {
        // Past Google's jog: an exit at 3.0 km signed toward I 5 South, then a keep left 800 m down
        // its ramp signed toward the same.
        val openX = route(
            openLine,
            listOf(
                man(ManeuverType.DEPART, p(0.0, 0.0), 3000.0, "First St"),
                Maneuver(ManeuverType.RAMP_RIGHT, "Take the exit toward I 5 South: Stockton, Pocket Rd", p(0.027, 0.0), 800.0, 40.0),
                Maneuver(ManeuverType.KEEP_LEFT, "Keep left toward I 5 South: Stockton", p(0.0342, 0.0), 640.0, 30.0),
                man(ManeuverType.ARRIVE, p(0.04, 0.0), 0.0),
            ),
            RouteSource.OSRM,
        )
        val s = HybridRoute.stretches(googleLine, openLine).single()
        val named = listOf(
            man(ManeuverType.DEPART, p(0.0, 0.0), 100.0),
            man(ManeuverType.TURN_RIGHT, p(0.01, 0.0), 260.0, "Elm St"),
            man(ManeuverType.TURN_LEFT, p(0.01, 0.003), 1110.0, "Second St"),
            man(ManeuverType.TURN_LEFT, p(0.02, 0.003), 260.0, "Pine St"),
            man(ManeuverType.TURN_RIGHT, p(0.02, 0.0), s.toM - s.fromM - 1730.0, "First St"),
            man(ManeuverType.ARRIVE, p(0.021, 0.0), 0.0),
        )
        fun keeps(points: List<LatLng>) = HybridRoute.stitch(google.copy(stepPoints = points), openX, listOf(s to named))!!
            .maneuvers.any { it.type == ManeuverType.KEEP_LEFT }
        // Google's steps: the start, the exit, the end. Nothing at the fork: it is part of the exit.
        assertTrue(!keeps(listOf(p(0.0, 0.0), p(0.027, 0.0), p(0.04, 0.0))))
        // A step of Google's at the fork: Google says it, and so does Vela.
        assertTrue(keeps(listOf(p(0.0, 0.0), p(0.027, 0.0), p(0.0342, 0.0), p(0.04, 0.0))))
        // No Google steps to ask: kept.
        assertTrue(keeps(emptyList()))
    }

    @Test fun theStepsLengthsAddUpToWhereEachTurnIs() {
        // A stretch from the trip's start whose matched path begins 90 m along the line.
        val g = route(listOf(p(0.0, 0.0), p(0.01, 0.0), p(0.01, 0.01)), emptyList(), RouteSource.GOOGLE_NAMED)
        val o = route(listOf(p(0.0, 0.0), p(0.0, 0.01), p(0.01, 0.01)), listOf(man(ManeuverType.DEPART, p(0.0, 0.0), 870.0), man(ManeuverType.TURN_LEFT, p(0.0, 0.01), 1110.0), man(ManeuverType.ARRIVE, p(0.01, 0.01), 0.0)), RouteSource.OSRM)
        val s = HybridRoute.Stretch(0.0, 2100.0)
        val named = listOf(
            man(ManeuverType.DEPART, p(0.0008, 0.0), 1020.0),
            man(ManeuverType.TURN_RIGHT, p(0.01, 0.0), 870.0, "B Street"),
            man(ManeuverType.ARRIVE, p(0.01, 0.01), 0.0),
        )
        val r = HybridRoute.stitch(g, o, listOf(s to named))!!
        assertEquals("the right turn is 1110 m in", 1110.0, r.maneuvers.first().distanceMeters, 25.0)
    }

    @Test fun aRampNamedTwiceIsOneStep() {
        val s = HybridRoute.stretches(googleLine, openLine).single()
        val named = listOf(
            man(ManeuverType.DEPART, p(0.0, 0.0), 100.0),
            man(ManeuverType.RAMP_RIGHT, p(0.01, 0.0), 40.0, "Big Highway"),
            man(ManeuverType.RAMP_RIGHT, p(0.0101, 0.0003), 1500.0, "Big Highway"),
            man(ManeuverType.ARRIVE, p(0.021, 0.0), 0.0),
        )
        val out = HybridRoute.stitch(google, open, listOf(s to named))!!
        assertEquals(1, out.maneuvers.count { it.road == "Big Highway" })
    }

    @Test fun theTripEndSlackGoesByTheLinesOwnLength() {
        // Google leaves the open route 3.3 km in and stays a block east of it, so the last stretch
        // runs to the end of its line. The route states 4500 m; its line measures about 4.7 km.
        val g = route(listOf(p(0.0, 0.0), p(0.03, 0.0), p(0.03, 0.003), p(0.04, 0.003)), emptyList(), RouteSource.GOOGLE_NAMED)
        val lineM = HybridRoute.lengthOf(g.polyline)
        val last = HybridRoute.stretches(g.polyline, openLine).last()
        assertEquals(lineM, last.toM, 0.01)
        assertEquals(0.0 to 150.0, HybridRoute.tripEndSlack(last, lineM, 150.0))
        // From the trip's start to 100 m short of the line's end. That is past the stated distance
        // and still not the trip's end: the start only.
        val short = HybridRoute.Stretch(0.0, lineM - 100.0)
        assertTrue(short.toM > g.distanceMeters)
        assertEquals(150.0 to 0.0, HybridRoute.tripEndSlack(short, lineM, 150.0))
        // In the middle of the trip: neither end.
        assertEquals(0.0 to 0.0, HybridRoute.tripEndSlack(HybridRoute.Stretch(900.0, 2700.0), lineM, 150.0))
    }

    @Test fun withNoStretchTheOpenStepsGoOnGooglesLine() {
        // A leg of a trip with stops that never leaves the open route (StopLegs).
        val r = HybridRoute.stitch(google, open, emptyList())!!
        assertEquals(RouteSource.GOOGLE_HYBRID, r.source)
        assertEquals(google.polyline, r.polyline)
        assertEquals(ManeuverType.DEPART, r.maneuvers.first().type)
        assertEquals(ManeuverType.ARRIVE, r.maneuvers.last().type)
    }

    @Test fun sliceCutsTheLineBetweenTwoDistances() {
        val s = HybridRoute.slice(openLine, 1000.0, 2000.0)
        assertEquals(2, s.size)
        assertTrue(s.first().lat > 38.548 && s.first().lat < 38.5495)
    }

    /** What the matcher gives for the stretch when the map joins the cross street to the far side
     *  of a divided road only: on 18 m past the corner, a U-turn, and "Turn right" into the street,
     *  where Google's line turns left (east, then north at p(0.01, 0.003)). */
    private fun spurStitch(): Route? {
        val s = HybridRoute.stretches(googleLine, openLine).single()
        val len = s.toM - s.fromM
        val named = listOf(
            man(ManeuverType.DEPART, p(0.0, 0.0), 100.0),
            man(ManeuverType.TURN_RIGHT, p(0.01, 0.0), 278.0, "Elm St"),
            man(ManeuverType.UTURN, p(0.01, 0.0032), 18.0, "Elm St"),
            man(ManeuverType.TURN_RIGHT, p(0.01, 0.003), 1110.0, "Second St"),
            man(ManeuverType.TURN_LEFT, p(0.02, 0.003), 260.0, "Pine St"),
            man(ManeuverType.TURN_RIGHT, p(0.02, 0.0), len - 1766.0, "First St"),
            man(ManeuverType.ARRIVE, p(0.021, 0.0), 0.0),
        )
        return HybridRoute.stitch(google, open, listOf(s to named))
    }

    @Test fun theTurnAfterAUTurnTheLineDoesNotMakeTakesTheLinesSide() {
        val out = spurStitch()!!
        assertEquals(
            listOf(
                ManeuverType.DEPART, ManeuverType.TURN_RIGHT, ManeuverType.TURN_LEFT, ManeuverType.TURN_LEFT,
                ManeuverType.TURN_RIGHT, ManeuverType.TURN_LEFT, ManeuverType.ARRIVE,
            ),
            out.maneuvers.map { it.type },
        )
        assertEquals("Second St", out.maneuvers[2].road)
        assertEquals("Turn left onto Second St", out.maneuvers[2].instruction)
        assertEquals("Turn left", out.maneuvers[2].instructionNoRoad)
    }

    @Test fun withUturnSpurMAt0TheTurnKeepsTheMatchsSide() {
        app.vela.core.config.TuneOverride.reader = { k -> if (k == "uturnSpurM") 0.0 else null }
        try {
            assertEquals(ManeuverType.TURN_RIGHT, spurStitch()!!.maneuvers[2].type)
        } finally {
            app.vela.core.config.TuneOverride.reader = null
        }
    }
}
