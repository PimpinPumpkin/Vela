package app.vela.core.data.naming

import app.vela.core.model.LatLng
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.model.RouteSource
import app.vela.core.model.TravelMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LineNamerTest {
    // A small grid at the Davis fixture: A Street runs north, Main runs east from its top end.
    private val o = LatLng(38.5400, -121.7400)
    private fun north(m: Double) = m / 111_320.0
    private fun east(m: Double) = m / (111_320.0 * Math.cos(Math.toRadians(38.54)))
    private val aStreet = NamedLine("A Street", null, "minor", listOf(o, LatLng(o.lat + north(600.0), o.lng)))
    private val main = NamedLine("Main Street", null, "secondary", listOf(LatLng(o.lat + north(400.0), o.lng - east(100.0)), LatLng(o.lat + north(400.0), o.lng + east(700.0))))

    private fun route(poly: List<LatLng>) = Route(poly, listOf(RouteLeg(1000.0, 800.0, null, emptyList())), 1000.0, 800.0, null, source = RouteSource.GOOGLE_PROVISIONAL, provisional = true)

    /** Walk north up A Street 400 m (drawn 8 m to the side of it, like a sidewalk), turn right onto Main for 500 m. */
    private fun lShape(offset: Double = 8.0): List<LatLng> {
        val pts = ArrayList<LatLng>()
        var m = 0.0
        while (m <= 400.0) { pts += LatLng(o.lat + north(m), o.lng + east(offset)); m += 20.0 }
        m = 20.0
        while (m <= 500.0) { pts += LatLng(o.lat + north(400.0 + offset), o.lng + east(offset + m)); m += 20.0 }
        return pts
    }

    @Test fun anLShapeIsDepartTurnRightArrive() {
        val r = LineNamer.name(route(lShape()), listOf(aStreet, main), TravelMode.WALK)!!
        val m = r.maneuvers
        assertEquals(listOf(ManeuverType.DEPART, ManeuverType.TURN_RIGHT, ManeuverType.ARRIVE), m.map { it.type })
        assertEquals("A Street", m[0].road)
        assertEquals("Main Street", m[1].road)
        assertTrue(m[1].instruction.contains("Main Street"))
        assertTrue(m[1].location.lat > o.lat + north(370.0))
        assertEquals(RouteSource.GOOGLE_LINE_NAMED, r.source)
        assertEquals(false, r.provisional)
        assertEquals(r.polyline, lShape()) // the line itself is never moved
    }

    @Test fun aDriveOntoARouteNumberTakesGooglesCompassLetter() {
        // Main Street is CA 1 in the tiles; Google's step at the corner signs it "CA-1 E".
        val ca1 = NamedLine("Main Street", "CA 1", "primary", main.points)
        val corner = LatLng(o.lat + north(400.0), o.lng)
        val r = route(lShape(offset = 0.0)).copy(stepNames = listOf(app.vela.core.model.StepName(corner, "CA-1 E", false)))
        val m = LineNamer.name(r, listOf(aStreet, ca1), TravelMode.DRIVE)!!.maneuvers
        val turn = m.single { it.type == ManeuverType.TURN_RIGHT }
        assertEquals("CA 1", turn.ref)
        assertEquals("E", turn.refHeading)
        // On foot the letter is not looked up.
        val walk = LineNamer.name(r, listOf(aStreet, ca1), TravelMode.WALK)!!.maneuvers
        assertNull(walk.single { it.type == ManeuverType.TURN_RIGHT }.refHeading)
    }

    @Test fun aLineAwayFromAnyNamedStreetIsNotNamed() {
        val far = lShape().map { LatLng(it.lat + north(300.0), it.lng + east(300.0)) }
        assertNull(LineNamer.name(route(far), listOf(aStreet, main), TravelMode.WALK))
    }

    @Test fun aRenameWithNoTurnIsFoldedNotAnnounced() {
        val south = NamedLine("A Street", null, "minor", listOf(o, LatLng(o.lat + north(300.0), o.lng)))
        val northPart = NamedLine("Oak Avenue", null, "minor", listOf(LatLng(o.lat + north(300.0), o.lng), LatLng(o.lat + north(800.0), o.lng)))
        val straight = (0..35).map { LatLng(o.lat + north(it * 20.0), o.lng + east(6.0)) }
        val r = LineNamer.name(route(straight), listOf(south, northPart), TravelMode.WALK)!!
        assertEquals(listOf(ManeuverType.DEPART, ManeuverType.ARRIVE), r.maneuvers.map { it.type })
        assertEquals("Oak Avenue", r.maneuvers[0].renames.single().road)
    }

    // A street the way a tile draws it: a vertex every 25 m, running north [offset] m east of A Street.
    private fun northStreet(name: String, offset: Double) =
        NamedLine(name, null, "minor", (0..24).map { LatLng(o.lat + north(it * 25.0), o.lng + east(offset)) })
    private fun northLine(offset: Double) = (0..20).map { LatLng(o.lat + north(it * 20.0), o.lng + east(offset)) }
    private fun pieces(lines: List<NamedLine>) = lines.flatMap { l -> l.points.zipWithNext().map { (a, b) -> l.copy(points = listOf(a, b)) } }
    private fun strictRoads(line: List<LatLng>, lines: List<NamedLine>): List<Pair<ManeuverType, String?>> =
        LineNamer.name(route(line), lines, TravelMode.DRIVE, strict = true)!!.maneuvers.map { it.type to it.road }

    @Test fun strictNamingIsTheSameInAnyOrderOfTheSegments() {
        // The line runs 4 m from A Street and 14 m from B Street. B is past the match distance and
        // still about as close as A, so the map is not sure and strict naming gives no name.
        val a = northStreet("A Street", 0.0)
        val b = northStreet("B Street", 18.0)
        val unnamed = listOf<Pair<ManeuverType, String?>>(ManeuverType.DEPART to null, ManeuverType.ARRIVE to null)
        val segments = pieces(listOf(a, b))
        for (order in listOf(listOf(a, b), listOf(b, a), segments, segments.reversed())) {
            assertEquals(unnamed, strictRoads(northLine(4.0), order))
        }
    }

    @Test fun aStreetWellFartherOffLeavesTheNearOneNamed() {
        // B Street 30 m from the line is not about as close as A Street at 4 m.
        val a = northStreet("A Street", 0.0)
        val b = northStreet("B Street", 34.0)
        for (order in listOf(listOf(a, b), listOf(b, a))) {
            assertEquals(listOf(ManeuverType.DEPART to "A Street", ManeuverType.ARRIVE to null), strictRoads(northLine(4.0), order))
        }
    }

    @Test fun theOtherCarriagewayOfTheSameStreetIsNotAnotherStreet() {
        val near = northStreet("A Street", 0.0)
        val far = northStreet("A Street", 18.0)
        for (order in listOf(listOf(near, far), listOf(far, near))) {
            assertEquals("A Street", strictRoads(northLine(4.0), order).first().second)
        }
    }

    // Highway junctions at the Davis fixture. East along 2nd Street for 400 m, then north from
    // (400, 0): straight onto the highway at grade, or onto a 250 m link that then becomes it.
    private fun pt(e: Double, n: Double) = LatLng(o.lat + north(n), o.lng + east(e))
    private fun path(vararg p: Pair<Double, Double>): List<LatLng> {
        val out = ArrayList<LatLng>()
        for ((a, b) in p.toList().zipWithNext()) {
            val steps = (Math.hypot(b.first - a.first, b.second - a.second) / 20.0).toInt().coerceAtLeast(1)
            for (k in 0 until steps) out += pt(a.first + (b.first - a.first) * k / steps, a.second + (b.second - a.second) * k / steps)
        }
        out += pt(p.last().first, p.last().second)
        return out
    }
    private val second = NamedLine("2nd Street", null, "secondary", listOf(pt(-100.0, 0.0), pt(400.0, 0.0)))
    private fun highway(fromN: Double) = NamedLine("Interstate 80", "I 80", "motorway", listOf(pt(400.0, fromN), pt(400.0, 1000.0)))
    private val link = NamedLine("", null, "motorway", listOf(pt(400.0, 0.0), pt(400.0, 250.0)), link = true)
    private fun drive(line: List<LatLng>, lines: List<NamedLine>) =
        LineNamer.name(route(line), lines, TravelMode.DRIVE)!!.maneuvers.filter { it.type != ManeuverType.DEPART && it.type != ManeuverType.ARRIVE }

    @Test fun aTurnStraightOntoAHighwayIsATurnNotARamp() {
        val m = drive(path(0.0 to 0.0, 400.0 to 0.0, 400.0 to 900.0), listOf(second, highway(0.0))).single()
        assertEquals(ManeuverType.TURN_LEFT, m.type)
        assertEquals("Interstate 80", m.road)
        assertTrue(m.instruction, m.instruction.startsWith("Turn left"))
    }

    @Test fun aTurnFromADrivewayOntoAHighwayIsATurn() {
        // The driveway has no name in the tiles, so nothing names the line before the turn.
        val m = drive(path(330.0 to 0.0, 400.0 to 0.0, 400.0 to 900.0), listOf(highway(0.0))).single()
        assertEquals(ManeuverType.TURN_LEFT, m.type)
    }

    @Test fun aTurnOntoALinkRoadIsARamp() {
        val m = drive(path(0.0 to 0.0, 400.0 to 0.0, 400.0 to 900.0), listOf(second, link, highway(250.0))).single()
        assertEquals(ManeuverType.RAMP_LEFT, m.type)
        assertEquals("Interstate 80", m.road)
        assertTrue(m.instruction, m.instruction.contains("ramp"))
    }

    @Test fun aLinkWithARouteNumberStillMakesARamp() {
        // The names layer carries a numbered link as a named line on top of the link itself.
        val numbered = NamedLine("I 80", "I 80", "motorway", link.points)
        val m = drive(path(0.0 to 0.0, 400.0 to 0.0, 400.0 to 900.0), listOf(second, link, numbered, highway(250.0))).single()
        assertEquals(ManeuverType.RAMP_LEFT, m.type)
    }

    @Test fun leavingAHighwayAtGradeIsATurnAndByALinkAnExitThenATurn() {
        // South down the highway, then west onto 2nd Street: the same junctions driven the other way.
        val atGrade = drive(back, listOf(second, highway(0.0))).single()
        assertEquals(ManeuverType.TURN_RIGHT, atGrade.type)
        assertEquals("2nd Street", atGrade.road)
        // By the link: the exit where the line leaves the highway, then the turn where the link
        // meets the street, as Google says them ("Take exit 75", "Turn left onto Chiles Rd").
        val (exit, turn) = drive(back, listOf(second, link, highway(250.0)))
        assertTrue(exit.instruction, exit.instruction.startsWith("Take the exit"))
        assertEquals("2nd Street", exit.road)
        assertTrue(exit.location.lat > o.lat + north(200.0))
        assertEquals(ManeuverType.TURN_RIGHT, turn.type)
        assertEquals("2nd Street", turn.road)
    }

    // Google's exits (Route.exitSigns) on the same junctions, driven south.
    private val back = path(400.0 to 900.0, 400.0 to 0.0, -100.0 to 0.0)
    private fun signed(line: List<LatLng>, lines: List<NamedLine>, vararg signs: app.vela.core.model.ExitSign) =
        LineNamer.name(route(line).copy(exitSigns = signs.toList()), lines, TravelMode.DRIVE)!!.maneuvers
            .filter { it.type != ManeuverType.DEPART && it.type != ManeuverType.ARRIVE }

    @Test fun googlesExitGivesTheTilesExitItsNumberSignsAndSide() {
        // The tiles see a straight link and cannot tell the side; Google's icon says left.
        val (exit, turn) = signed(back, listOf(second, link, highway(250.0)), app.vela.core.model.ExitSign(pt(400.0, 240.0), "75", "Mace Blvd", left = true))
        assertEquals("Take exit 75 toward Mace Blvd", exit.instruction)
        assertEquals(ManeuverType.RAMP_LEFT, exit.type)
        assertEquals("Take exit 75 toward Mace Blvd", exit.instructionNoRoad)
        assertEquals("2nd Street", exit.road)
        assertEquals(ManeuverType.TURN_RIGHT, turn.type)
    }

    @Test fun aTilesExitFoundLateMovesBackToGooglesPoint() {
        // Google's exit 300 m before the link the tiles have: the same exit, its lane hugging the highway.
        val steps = signed(back, listOf(second, link, highway(250.0)), app.vela.core.model.ExitSign(pt(400.0, 550.0), "75", "Mace Blvd"))
        val exit = steps.single { it.type == ManeuverType.RAMP_RIGHT || it.type == ManeuverType.RAMP_LEFT }
        assertEquals("Take exit 75 toward Mace Blvd", exit.instruction)
        assertTrue("${exit.location.lat}", kotlin.math.abs(exit.location.lat - (o.lat + north(550.0))) < north(20.0))
        assertEquals(2, steps.size)
    }

    @Test fun anExitTheTilesMissIsSaidWhereGoogleHasIt() {
        val straight = path(400.0 to 900.0, 400.0 to 0.0)
        assertTrue(signed(straight, listOf(highway(-100.0))).isEmpty())
        val exit = signed(straight, listOf(highway(-100.0)), app.vela.core.model.ExitSign(pt(400.0, 500.0), "75", "Mace Blvd", left = false)).single()
        assertEquals(ManeuverType.RAMP_RIGHT, exit.type)
        assertEquals("Take exit 75 toward Mace Blvd", exit.instruction)
        // Off the line it is another road's exit.
        assertTrue(signed(straight, listOf(highway(-100.0)), app.vela.core.model.ExitSign(pt(440.0, 500.0), "75", "Mace Blvd")).isEmpty())
    }

    @Test fun googlesExitNextToAnotherStepLeavesTheStepAlone() {
        // An at-grade turn off the highway, and Google calling the same spot an exit: the turn stands.
        val m = signed(back, listOf(second, highway(0.0)), app.vela.core.model.ExitSign(pt(400.0, 60.0), "75", "Mace Blvd")).single()
        assertEquals(ManeuverType.TURN_RIGHT, m.type)
        assertEquals("2nd Street", m.road)
    }

    @Test fun aCurveAlongARampSaysNothing() {
        // The link runs north 120 m, bends east and merges onto the highway: one step, at its start.
        val bent = NamedLine("", null, "motorway", listOf(pt(400.0, 0.0), pt(400.0, 120.0), pt(600.0, 120.0)), link = true)
        val east = NamedLine("Interstate 80", "I 80", "motorway", listOf(pt(600.0, 120.0), pt(1400.0, 120.0)))
        val m = drive(path(0.0 to 0.0, 400.0 to 0.0, 400.0 to 120.0, 1400.0 to 120.0), listOf(second, bent, east)).single()
        assertEquals(ManeuverType.RAMP_LEFT, m.type)
        assertEquals("Interstate 80", m.road)
    }

    @Test fun aLinkBackOntoTheSameHighwayIsAKeep() {
        // Express to local lanes: off the highway at x 400 and onto its other lanes at x 440.
        val express = NamedLine("Interstate 80", "I 80", "motorway", listOf(pt(400.0, -500.0), pt(400.0, 1000.0)))
        val local = NamedLine("Interstate 80", "I 80", "motorway", listOf(pt(440.0, 400.0), pt(440.0, 1000.0)))
        val lanes = NamedLine("", null, "motorway", listOf(pt(400.0, 0.0), pt(440.0, 100.0), pt(440.0, 400.0)), link = true)
        val m = drive(path(400.0 to -500.0, 400.0 to 0.0, 440.0 to 100.0, 440.0 to 1000.0), listOf(express, local, lanes)).single()
        assertEquals(ManeuverType.KEEP_RIGHT, m.type)
        assertEquals("Interstate 80", m.road)
    }

    // North on the highway; an exit lane peels off right at y 500, runs on 10 m to its side and
    // drifts 2 m back before it bears away to its street. The heading change across the link's
    // start is a fraction of a degree to the left.
    private val peelPts = listOf(400.0 to 500.0, 410.0 to 540.0, 410.0 to 560.0, 408.0 to 640.0, 440.0 to 700.0)
    private val peel = path(*(listOf(400.0 to 0.0) + peelPts).toTypedArray())
    private val longHighway = NamedLine("Interstate 80", "I 80", "motorway", listOf(pt(400.0, -500.0), pt(400.0, 1500.0)))

    @Test fun anExitLaneThatRunsBesideTheHighwayLeavesOnTheSideItMovesTo() {
        val lane = NamedLine("", null, "motorway", peelPts.map { pt(it.first, it.second) }, link = true)
        val mace = NamedLine("Mace Boulevard", null, "secondary", listOf(pt(-100.0, 700.0), pt(900.0, 700.0)))
        val (exit, turn) = drive(peel + path(440.0 to 700.0, 900.0 to 700.0).drop(1), listOf(longHighway, lane, mace))
        assertEquals(ManeuverType.RAMP_RIGHT, exit.type)
        assertTrue(exit.instruction, exit.instruction.startsWith("Take the exit"))
        assertEquals(ManeuverType.TURN_RIGHT, turn.type)
        assertEquals("Mace Boulevard", turn.road)
    }

    @Test fun googlesExitWithNoSideTakesTheSideTheLineMovesTo() {
        // The tiles have no link here; Google's exit has a number but no side icon.
        val exit = signed(peel + path(440.0 to 700.0, 440.0 to 1000.0).drop(1), listOf(longHighway),
            app.vela.core.model.ExitSign(pt(400.0, 500.0), "75", "Mace Blvd")).single()
        assertEquals(ManeuverType.RAMP_RIGHT, exit.type)
        assertEquals("Take exit 75 toward Mace Blvd", exit.instruction)
    }

    @Test fun aLoopExitIsOnTheSideItLeavesNotTheWayTheLoopEnds() {
        // A cloverleaf loop: off the highway to the right, round 270 degrees to the right, and west
        // under the highway onto Mace Boulevard. Across a turn window the loop's heading change is
        // over 180 degrees and wraps to a left.
        val loop = listOf(400.0 to 500.0, 406.0 to 512.0, 418.0 to 518.0, 426.0 to 510.0, 424.0 to 498.0, 414.0 to 490.0, 300.0 to 490.0)
        val ramp = NamedLine("", null, "motorway", loop.map { pt(it.first, it.second) }, link = true)
        val mace = NamedLine("Mace Boulevard", null, "secondary", listOf(pt(300.0, 490.0), pt(-300.0, 490.0)))
        val m = drive(path(*(listOf(400.0 to 0.0) + loop + listOf(-300.0 to 490.0)).toTypedArray()), listOf(longHighway, ramp, mace))
        val exit = m.first()
        assertEquals(m.toString(), ManeuverType.RAMP_RIGHT, exit.type)
        assertTrue(exit.instruction, exit.instruction.startsWith("Take the exit"))
    }

    @Test fun aLinkThatLeavesStraightOnKeepsTheHeadingRule() {
        // The tiles see a straight link and the line never moves off the road's path: the side is
        // the heading change, as before (googlesExitGivesTheTilesExitItsNumberSignsAndSide).
        val (exit, _) = drive(back, listOf(second, link, highway(250.0)))
        assertEquals(ManeuverType.RAMP_RIGHT, exit.type)
    }

    @Test fun aTurnOntoAStreetJustBeforeARampIsItsOwnStep() {
        // Right onto the frontage road, whose on-ramp peels off 20 m later.
        val frontage = NamedLine("Frontage Road", null, "minor", listOf(pt(400.0, 0.0), pt(400.0, -1000.0)))
        val ramp = NamedLine("", null, "motorway", listOf(pt(400.0, -20.0), pt(440.0, -200.0)), link = true)
        val south = NamedLine("Interstate 80", "I 80", "motorway", listOf(pt(440.0, -200.0), pt(440.0, -1000.0)))
        val m = drive(path(0.0 to 0.0, 400.0 to 0.0, 400.0 to -20.0, 440.0 to -200.0, 440.0 to -1000.0), listOf(second, frontage, ramp, south))
        assertEquals(listOf(ManeuverType.TURN_RIGHT, ManeuverType.RAMP_RIGHT), m.map { it.type })
        assertEquals(listOf("Frontage Road", "Interstate 80"), m.map { it.road })
    }

    @Test fun twoTurnsOntoTheSameStreetWithinFiftyMetersAreOne() {
        // Oak Street turns a corner 40 m after the line joins it: right, right is one U-turn.
        val oak = NamedLine("Oak Street", null, "minor", listOf(pt(400.0, 0.0), pt(400.0, -40.0), pt(-100.0, -40.0)))
        val m = drive(path(0.0 to 0.0, 400.0 to 0.0, 400.0 to -40.0, 0.0 to -40.0), listOf(second, oak)).single()
        assertEquals(ManeuverType.UTURN, m.type)
        assertEquals("Oak Street", m.road)
    }

    @Test fun aHairpinOnOneRoadIsNotAUTurn() {
        // Two right bends 40 m apart, both on Oak Street: a switchback, said as the bends it is.
        val oak = NamedLine("Oak Street", null, "minor", listOf(pt(0.0, 0.0), pt(400.0, 0.0), pt(400.0, -40.0), pt(-100.0, -40.0)))
        val m = drive(path(0.0 to 0.0, 400.0 to 0.0, 400.0 to -40.0, 0.0 to -40.0), listOf(oak))
        assertTrue(m.none { it.type == ManeuverType.UTURN })
    }

    // A grid jog: east on Main, left onto Short Ave for 70 m, right onto Oak St for 70 m, left
    // onto Long Road. Strict naming wants 92 m of a street after a turn, so the middle two are bare.
    private val jog = path(0.0 to 0.0, 400.0 to 0.0, 400.0 to 70.0, 470.0 to 70.0, 470.0 to 600.0)
    private val jogLines = listOf(
        NamedLine("Main Street", null, "minor", listOf(pt(-100.0, 0.0), pt(400.0, 0.0))),
        NamedLine("Short Avenue", null, "minor", listOf(pt(400.0, -200.0), pt(400.0, 70.0))),
        NamedLine("Oak Street", null, "minor", listOf(pt(300.0, 70.0), pt(600.0, 70.0))),
        NamedLine("Long Road", null, "minor", listOf(pt(470.0, 70.0), pt(470.0, 800.0))),
    )
    private fun strict(line: List<LatLng>, lines: List<NamedLine>, vararg steps: app.vela.core.model.StepName) =
        LineNamer.name(route(line).copy(stepNames = steps.toList()), lines, TravelMode.DRIVE, strict = true)!!.maneuvers
            .filter { it.type != ManeuverType.DEPART && it.type != ManeuverType.ARRIVE }

    @Test fun aJogsShortStreetsAreBareInStrictNaming() {
        assertEquals(
            listOf(ManeuverType.TURN_LEFT to null, ManeuverType.TURN_RIGHT to null, ManeuverType.TURN_LEFT to "Long Road"),
            strict(jog, jogLines).map { it.type to it.road },
        )
    }

    @Test fun aBareTurnTakesTheStreetOfGooglesStepAtItsCorner() {
        val m = strict(
            jog, jogLines,
            app.vela.core.model.StepName(pt(402.0, 3.0), "Short Ave", left = true),
            app.vela.core.model.StepName(pt(398.0, 72.0), "Oak St", left = false),
            app.vela.core.model.StepName(pt(470.0, 70.0), "Long Rd", left = true),
        )
        // The tiles' own name stays where they have one.
        assertEquals(listOf("Short Ave", "Oak St", "Long Road"), m.map { it.road })
        assertEquals("Turn left onto Short Ave", m[0].instruction)
    }

    @Test fun googlesStepTurningTheOtherWayOrFarOffNamesNothing() {
        val m = strict(
            jog, jogLines,
            app.vela.core.model.StepName(pt(400.0, 0.0), "Short Ave", left = false),
            app.vela.core.model.StepName(pt(430.0, 110.0), "Oak St", left = false),
        )
        assertEquals(listOf(null, null, "Long Road"), m.map { it.road })
    }

    // North on Main Street, then the line bends 40 degrees right, the tiles' street going on for
    // only 60 m past the bend: too short for strict naming, so the bend comes out bare.
    private val bend = path(0.0 to 0.0, 0.0 to 400.0, 257.0 to 706.0)
    private fun bendLines(after: String) = listOf(
        NamedLine("Main Street", null, "minor", listOf(pt(0.0, -100.0), pt(0.0, 400.0))),
        NamedLine(after, null, "minor", listOf(pt(0.0, 400.0), pt(38.6, 446.0))),
    )
    private val googleFarOff = app.vela.core.model.StepName(pt(0.0, 20.0), "Main St", null)

    @Test fun aBareSlightBendOnTheSameStreetWithNoGoogleStepIsACurve() {
        assertEquals(listOf(ManeuverType.SLIGHT_RIGHT to null), strict(bend, bendLines("Main Street")).map { it.type to it.road })
        // Google has steps on this line, none at the bend: the road curves.
        assertTrue(strict(bend, bendLines("Main Street"), googleFarOff).isEmpty())
        // Google has a step at it: kept, bare (a keep with no street).
        assertEquals(1, strict(bend, bendLines("Main Street"), app.vela.core.model.StepName(pt(2.0, 395.0), null, left = false)).size)
    }

    @Test fun aBareSlightBendOntoAnotherStreetStaysThoughGoogleIsSilent() {
        // Google's keyless list can skip a real junction, so its silence alone drops nothing.
        assertEquals(listOf(ManeuverType.SLIGHT_RIGHT), strict(bend, bendLines("Pall Mall"), googleFarOff).map { it.type })
    }

    @Test fun anglesClassify() {
        assertEquals(ManeuverType.SLIGHT_LEFT, LineNamer.classify(-40.0).first)
        assertEquals(ManeuverType.TURN_RIGHT, LineNamer.classify(90.0).first)
        assertEquals(ManeuverType.SHARP_LEFT, LineNamer.classify(-150.0).first)
        assertEquals(ManeuverType.UTURN, LineNamer.classify(175.0).first)
    }
}
