package app.vela.core.data.naming

import app.vela.core.model.LatLng
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.model.RouteSource
import app.vela.core.model.TravelMode
import app.vela.core.model.distanceTo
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

    @Test fun aCornerOfOneStreetSaysToStayOnIt() {
        // A Street turns the corner east and keeps its name: Google's "Turn right to stay on".
        val bent = NamedLine("A Street", null, "minor", listOf(o, LatLng(o.lat + north(400.0), o.lng), LatLng(o.lat + north(400.0), o.lng + east(700.0))))
        val m = LineNamer.name(route(lShape(offset = 0.0)), listOf(bent), TravelMode.DRIVE)!!.maneuvers.single { it.type == ManeuverType.TURN_RIGHT }
        assertEquals("Turn right to stay on A Street", m.instruction)
        assertEquals("Turn right", m.instructionNoRoad)
        assertEquals("A Street", m.road)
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
        // The car is on that highway already: it stays on it.
        assertEquals("Keep right to stay on I 80", m.instruction)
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

    @Test fun anExitTakesTheNumberOfTheRoadItLeadsToNotTheHighwayItLeaves() {
        // A turn window into the exit lane the samples are still beside I 80: its number is not the exit's.
        val lane = NamedLine("", null, "motorway", peelPts.map { pt(it.first, it.second) }, link = true)
        val mace = NamedLine("Mace Boulevard", null, "secondary", listOf(pt(-100.0, 700.0), pt(900.0, 700.0)))
        val line = peel + path(440.0 to 700.0, 900.0 to 700.0).drop(1)
        val exit = drive(line, listOf(longHighway, lane, mace)).first()
        assertEquals(ManeuverType.RAMP_RIGHT, exit.type)
        assertNull(exit.ref)
        assertEquals("Mace Boulevard", exit.road)
        // With road numbers first it still names the road it leads to.
        app.vela.core.nav.RoadNumbers.preferred = true
        try {
            assertEquals("Take the exit onto Mace Boulevard", drive(line, listOf(longHighway, lane, mace)).first().instruction)
        } finally {
            app.vela.core.nav.RoadNumbers.preferred = false
        }
        // A numbered road it leads to gives its number.
        val numbered = mace.copy(ref = "CR 104")
        assertEquals("CR 104", drive(line, listOf(longHighway, lane, numbered)).first().ref)
        // So does a lane that carries a number of its own, with no named road at its end.
        val spur = NamedLine("I 80 Business", "I 80 Business", "motorway", lane.points)
        val toNowhere = peel + path(440.0 to 700.0, 440.0 to 1000.0).drop(1)
        assertEquals("I 80 Business", drive(toNowhere, listOf(longHighway, lane, spur)).first().ref)
        // With neither, the highway beside the lane gives it nothing.
        assertNull(drive(toNowhere, listOf(longHighway, lane)).first().ref)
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

    // A path walked from (e0, n0) heading h0: each leg is (meters, degrees turned over it, right
    // positive), with a vertex every 4 m, the way a tile draws a curve.
    private class Walk(e0: Double, n0: Double, var h: Double) {
        val pts = arrayListOf(e0 to n0)
        fun go(len: Double, turn: Double = 0.0): Walk {
            val steps = (len / 4.0).toInt().coerceAtLeast(1)
            var (e, n) = pts.last()
            repeat(steps) {
                val mid = Math.toRadians(h + turn / steps / 2)
                e += Math.sin(mid) * len / steps; n += Math.cos(mid) * len / steps
                h += turn / steps
                pts += e to n
            }
            return this
        }
    }
    private fun line(name: String, w: Walk) = NamedLine(name, null, "secondary", w.pts.map { pt(it.first, it.second) })
    // A straight street through [at] running [heading], 200 m either side.
    private fun across(name: String, at: Pair<Double, Double>, heading: Double): NamedLine {
        val dx = 200.0 * Math.sin(Math.toRadians(heading)); val dy = 200.0 * Math.cos(Math.toRadians(heading))
        return NamedLine(name, null, "secondary", listOf(pt(at.first - dx, at.second - dy), pt(at.first + dx, at.second + dy)))
    }

    /** North on A Street, which curves [turn] degrees left over 40 m on its own line and is named
     *  B Street from the far side of Cross Street, crossed straight on 20 m past the curve's peak
     *  (a left there would be onto Cross Street). 300 m on, a right onto D Street. With
     *  [keepName] the road is A Street throughout. */
    private fun curveThenCrossing(turn: Double, keepName: Boolean = false): Pair<List<LatLng>, List<NamedLine>> {
        val a = Walk(0.0, -100.0, 0.0).go(500.0).go(40.0, -turn)
        val c = a.pts.last()
        val b = Walk(c.first, c.second, -turn).go(300.0)
        val corner = b.pts.last()
        val beyond = Walk(corner.first, corner.second, -turn).go(100.0)
        val drive = Walk(0.0, 0.0, 0.0).go(400.0).go(40.0, -turn).go(296.0).go(8.0, 90.0).go(300.0)
        val lines = if (keepName) listOf(line("A Street", Walk(0.0, -100.0, 0.0).go(500.0).go(40.0, -turn).go(400.0)))
            else listOf(line("A Street", a), line("B Street", b), line("B Street", beyond))
        return drive.pts.map { pt(it.first, it.second) } to lines + across("Cross Street", c, 90.0 - turn) + across("D Street", corner, 90.0 - turn)
    }

    @Test fun aCurveOnTheRoadThenAStraightCrossingIntoANewNameIsARename() {
        for (turn in listOf(60.0, 68.0)) {
            val (drive, lines) = curveThenCrossing(turn)
            for (strict in listOf(false, true)) {
                val m = LineNamer.name(route(drive), lines, TravelMode.DRIVE, strict)!!.maneuvers
                val label = "$turn deg strict=$strict: ${m.map { it.type to it.road }}"
                // No turn on the curve: the next step is the real right onto D Street.
                assertEquals(label, listOf(ManeuverType.DEPART, ManeuverType.TURN_RIGHT, ManeuverType.ARRIVE), m.map { it.type })
                assertEquals(label, "A Street", m[0].road)
                assertEquals(label, listOf("B Street"), m[0].renames.map { it.road })
                assertEquals(label, "D Street", m[1].road)
            }
        }
    }

    @Test fun aCurveThatKeepsTheNameIsStillQuiet() {
        val (drive, lines) = curveThenCrossing(60.0, keepName = true)
        for (strict in listOf(false, true)) {
            val m = LineNamer.name(route(drive), lines, TravelMode.DRIVE, strict)!!.maneuvers
            assertEquals("strict=$strict", listOf(ManeuverType.DEPART, ManeuverType.TURN_RIGHT, ManeuverType.ARRIVE), m.map { it.type })
            assertTrue(m[0].renames.isEmpty())
        }
    }

    @Test fun aRightAngleTurnOntoAStreetDrawnFromPastTheCornerIsATurn() {
        // A Street runs on through the corner; B Street's tile line starts 15 m past it.
        val a = NamedLine("A Street", null, "secondary", listOf(pt(0.0, -200.0), pt(0.0, 700.0)))
        val b = NamedLine("B Street", null, "secondary", listOf(pt(-15.0, 400.0), pt(-700.0, 400.0)))
        for (strict in listOf(false, true)) {
            val m = LineNamer.name(route(path(0.0 to 0.0, 0.0 to 400.0, -500.0 to 400.0)), listOf(a, b), TravelMode.DRIVE, strict)!!.maneuvers
                .filter { it.type != ManeuverType.DEPART && it.type != ManeuverType.ARRIVE }
            assertEquals("strict=$strict", listOf(ManeuverType.TURN_LEFT to "B Street"), m.map { it.type to it.road })
        }
    }

    @Test fun aSlightLeftForkOffAStraightRoadIsStillASlightLeft() {
        // A Street goes straight on; the line bears off onto B Street at the junction.
        val a = NamedLine("A Street", null, "secondary", listOf(pt(0.0, -100.0), pt(0.0, 1000.0)))
        for (fork in listOf(37.0, 40.0)) {
            val end = Walk(0.0, 400.0, -fork).go(500.0).pts.last()
            val b = NamedLine("B Street", null, "secondary", listOf(pt(0.0, 400.0), pt(end.first, end.second)))
            for (strict in listOf(false, true)) {
                val m = LineNamer.name(route(path(0.0 to 0.0, 0.0 to 400.0, end)), listOf(a, b), TravelMode.DRIVE, strict)!!.maneuvers
                    .filter { it.type != ManeuverType.DEPART && it.type != ManeuverType.ARRIVE }
                assertEquals("$fork deg strict=$strict", listOf(ManeuverType.SLIGHT_LEFT to "B Street"), m.map { it.type to it.road })
            }
        }
    }

    @Test fun aCurveThatEndsAtAForkIsStillATurn() {
        // A Street curves 50 degrees left and goes on; the line bears 15 degrees more onto B
        // Street where it leaves. The bend is mostly A Street's own, and the fork is still said.
        val a = Walk(0.0, -100.0, 0.0).go(500.0).go(40.0, -50.0)
        val fork = a.pts.last()
        a.go(400.0)
        val b = Walk(fork.first, fork.second, -65.0).go(400.0)
        val onB = Walk(0.0, 0.0, 0.0).go(400.0).go(40.0, -50.0).also { it.h = -65.0 }.go(300.0)
        val m = LineNamer.name(route(onB.pts.map { pt(it.first, it.second) }), listOf(line("A Street", a), line("B Street", b)), TravelMode.DRIVE)!!.maneuvers
            .filter { it.type != ManeuverType.DEPART && it.type != ManeuverType.ARRIVE }
        assertEquals(listOf(ManeuverType.TURN_LEFT to "B Street"), m.map { it.type to it.road })
    }

    @Test fun aCurveWhoseRoadGoesOnPastTheCornerIsStillATurn() {
        // A Street curves 45 degrees left and at its end turns away right; the line goes straight
        // on onto B Street, leaving the road it was on at a fork.
        val a = Walk(0.0, -100.0, 0.0).go(500.0).go(40.0, -45.0)
        val corner = a.pts.last()
        val away = Walk(corner.first, corner.second, 30.0).go(300.0)
        val b = Walk(corner.first, corner.second, -45.0).go(400.0)
        val drive = Walk(0.0, 0.0, 0.0).go(400.0).go(40.0, -45.0).go(300.0)
        val m = LineNamer.name(route(drive.pts.map { pt(it.first, it.second) }), listOf(line("A Street", a), line("A Street", away), line("B Street", b)), TravelMode.DRIVE)!!.maneuvers
            .filter { it.type != ManeuverType.DEPART && it.type != ManeuverType.ARRIVE }
        assertEquals(listOf(ManeuverType.SLIGHT_LEFT to "B Street"), m.map { it.type to it.road })
    }

    @Test fun aCurveOntoARoadThatComesFromElsewhereIsStillATurn() {
        // A Street curves 50 degrees left into a roundabout: the ring comes up from the south
        // through the entry and goes on the way the line does.
        val a = Walk(0.0, -100.0, 0.0).go(500.0).go(40.0, -50.0)
        val entry = a.pts.last()
        val ring = Walk(entry.first, entry.second, 200.0).go(40.0).pts.reversed() + Walk(entry.first, entry.second, -40.0).go(300.0).pts.drop(1)
        val drive = Walk(0.0, 0.0, 0.0).go(400.0).go(40.0, -50.0).also { it.h = -40.0 }.go(300.0)
        val m = LineNamer.name(route(drive.pts.map { pt(it.first, it.second) }), listOf(line("A Street", a), NamedLine("Ring Road", null, "secondary", ring.map { pt(it.first, it.second) })), TravelMode.DRIVE)!!.maneuvers
            .filter { it.type != ManeuverType.DEPART && it.type != ManeuverType.ARRIVE }
        assertEquals(listOf(ManeuverType.SLIGHT_LEFT to "Ring Road"), m.map { it.type to it.road })
    }

    // The bend is said, as it is without the curve rule: a step onto B Street, no rename to it.
    private fun saidAsTurn(label: String, m: List<app.vela.core.model.Maneuver>) {
        assertTrue("$label: ${m.map { it.type to it.road }}", m.any { (it.road == "B Street" || it.road == null) && it.type in setOf(ManeuverType.SLIGHT_LEFT, ManeuverType.TURN_LEFT) })
        assertTrue("$label: renames ${m.first().renames.map { it.road }}", m.first().renames.none { it.road == "B Street" })
    }

    @Test fun aCurveWithAStreetMeetingItIsStillATurn() {
        // As the rename case, with Side Street leaving the curve's peak to the right, or crossing
        // there: a junction on the curve is a choice.
        val (drive, lines) = curveThenCrossing(60.0)
        val peak = Walk(0.0, -100.0, 0.0).go(500.0).go(20.0, -30.0).pts.last()
        for (side in listOf(line("Side Street", Walk(peak.first, peak.second, 90.0).go(200.0)), across("Side Street", peak, 90.0)))
            for (strict in listOf(false, true))
                saidAsTurn("strict=$strict", LineNamer.name(route(drive), lines + side, TravelMode.DRIVE, strict)!!.maneuvers)
    }

    @Test fun aCurveWhereGoogleHasATurnIsStillATurn() {
        val (drive, lines) = curveThenCrossing(60.0)
        val peak = Walk(0.0, -100.0, 0.0).go(500.0).go(20.0, -30.0).pts.last()
        val r = route(drive).copy(stepNames = listOf(app.vela.core.model.StepName(pt(peak.first, peak.second), "B Street", true)))
        for (strict in listOf(false, true)) saidAsTurn("strict=$strict", LineNamer.name(r, lines, TravelMode.DRIVE, strict)!!.maneuvers)
    }

    @Test fun aCurveThenASecondBendPastTheRenameIsStillATurn() {
        // A Street curves 60 degrees left into B Street, which bends 40 degrees more 40 m on: a left
        // in all. Without the turn at the curve nothing would be said, as B Street keeps its name.
        val a = Walk(0.0, -100.0, 0.0).go(500.0).go(40.0, -60.0)
        val c = a.pts.last()
        val b = Walk(c.first, c.second, -60.0).go(40.0).go(16.0, -40.0).go(300.0)
        val drive = Walk(0.0, 0.0, 0.0).go(400.0).go(40.0, -60.0).go(40.0).go(16.0, -40.0).go(300.0)
        val lines = listOf(line("A Street", a), line("B Street", b), across("Cross Street", c, 30.0))
        for (strict in listOf(false, true))
            saidAsTurn("strict=$strict", LineNamer.name(route(drive.pts.map { pt(it.first, it.second) }), lines, TravelMode.DRIVE, strict)!!.maneuvers)
    }

    @Test fun aCurveWhoseRoadTurnsAwaySharplyAtTheRenameIsStillATurn() {
        // A Street curves 60 degrees left and at its end turns 105 degrees right; the line goes
        // straight on onto B Street.
        val (drive, lines) = curveThenCrossing(60.0)
        val c = Walk(0.0, -100.0, 0.0).go(500.0).go(40.0, -60.0).pts.last()
        val away = Walk(c.first, c.second, 45.0).go(300.0)
        for (strict in listOf(false, true))
            saidAsTurn("strict=$strict", LineNamer.name(route(drive), lines + line("A Street", away), TravelMode.DRIVE, strict)!!.maneuvers)
    }

    @Test fun aHighwayCurveIntoANewNameIsLeftToTheHighwayRules() {
        val (drive, lines) = curveThenCrossing(60.0)
        val trunk = lines.map { if (it.name == "A Street" || it.name == "B Street") it.copy(cls = "trunk") else it }
        for (strict in listOf(false, true)) {
            val m = LineNamer.name(route(drive), trunk, TravelMode.DRIVE, strict)!!.maneuvers
            assertTrue("strict=$strict: ${m.map { it.type to it.road }}", m.first().renames.none { it.road == "B Street" })
        }
    }

    // A split with no link road: north on I 80, and at y 500 the line bears 12 degrees right onto
    // another freeway that the map draws from the gore on. The bend is too slight for a turn.
    private val splitI80 = NamedLine("Interstate 80", "I 80", "motorway", listOf(pt(400.0, -500.0), pt(400.0, 1500.0)))
    private val splitUs50 = NamedLine("Capital City Freeway", "US 50", "motorway", listOf(pt(400.0, 500.0), pt(608.0, 1478.0)))
    private val splitLine = path(400.0 to -500.0, 400.0 to 500.0, 608.0 to 1478.0)
    private val googleSlight = app.vela.core.model.StepName(pt(400.0, 500.0), "US-50 E", left = false, kind = app.vela.core.model.StepKind.SLIGHT)

    @Test fun googlesKeepWhereOneHighwayHandsOverToAnotherIsSaid() {
        assertTrue("no link and no bend: nothing from the tiles alone", strict(splitLine, listOf(splitI80, splitUs50)).isEmpty())
        val m = strict(splitLine, listOf(splitI80, splitUs50), googleSlight).single()
        assertEquals(ManeuverType.KEEP_RIGHT, m.type)
        assertEquals("Capital City Freeway", m.road)
        assertEquals("US 50", m.ref)
        assertTrue("at the gore, was ${m.location}", m.location.distanceTo(pt(400.0, 500.0)) <= 20.0)
        // The keep has said the new road: no rename to it just past the gore.
        assertTrue(m.renames.isEmpty())
    }

    @Test fun googlesKeepThatStaysOnTheRoadOrWithTheSwitchOffIsNotSaid() {
        assertTrue(strict(splitLine, listOf(splitI80, splitUs50), googleSlight.copy(stays = true)).isEmpty())
        // Onto the same highway (its other carriageway): nothing changes across it.
        val same = splitUs50.copy(name = "Interstate 80", ref = "I 80")
        assertTrue(strict(splitLine, listOf(splitI80, same), googleSlight).isEmpty())
        app.vela.core.config.TuneOverride.reader = { key -> if (key == "tileGoogleKeeps") 0.0 else null }
        try {
            assertTrue(strict(splitLine, listOf(splitI80, splitUs50), googleSlight).isEmpty())
        } finally {
            app.vela.core.config.TuneOverride.reader = null
        }
    }

    @Test fun anglesClassify() {
        assertEquals(ManeuverType.SLIGHT_LEFT, LineNamer.classify(-40.0).first)
        assertEquals(ManeuverType.TURN_RIGHT, LineNamer.classify(90.0).first)
        assertEquals(ManeuverType.SHARP_LEFT, LineNamer.classify(-150.0).first)
        assertEquals(ManeuverType.UTURN, LineNamer.classify(175.0).first)
    }
}
