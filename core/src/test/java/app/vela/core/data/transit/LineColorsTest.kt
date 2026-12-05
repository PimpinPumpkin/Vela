package app.vela.core.data.transit

import app.vela.core.config.Calibration
import app.vela.core.config.CalibrationStore
import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Colors for lines whose feed has none (#1025): London's Underground, DLR, trams, cable car. */
class LineColorsTest {

    // The fields a Transitous stoptimes reply carries for a London Underground departure.
    private fun st(
        line: String?, agency: String?, color: String? = null, text: String? = null,
        mode: String = "SUBWAY", headsign: String = "Brixton Underground Station",
    ) = Transitous.StopTime(
        place = Transitous.StPlace(departure = "2026-01-01T10:00:00Z", scheduledDeparture = "2026-01-01T10:00:00Z", tz = "Europe/London"),
        mode = mode, headsign = headsign, routeShortName = line, routeLongName = "", agencyName = agency,
        routeColor = color, routeTextColor = text,
    )

    private fun boardLine(t: Transitous.StopTime) = Transitous.buildBoard(listOf(t), stationName = null)!!.lines.single()

    @Test
    fun `an Underground line with no feed color gets TfL's color`() {
        val victoria = boardLine(st("Victoria", "London Underground (TfL)"))
        assertEquals("#039be5", victoria.colorHex)
        assertEquals("#000000", victoria.textColorHex)
        val northern = boardLine(st("Northern", "London Underground (TfL)"))
        assertEquals("#000000", northern.colorHex)
        assertEquals("#ffffff", northern.textColorHex)
        assertEquals("#f589a6", boardLine(st("Hammersmith & City", "London Underground (TfL)")).colorHex)
    }

    @Test
    fun `a line of the same name elsewhere keeps no color`() {
        assertNull(boardLine(st("Central", "Some Other Transit")).colorHex)
        assertNull(boardLine(st("Circle", null)).colorHex)
        assertNull(boardLine(st("Victoria", "")).colorHex)
        // A line London's Underground does not run has no wildcard to fall back on.
        assertNull(boardLine(st("Crossrail 2", "London Underground (TfL)")).colorHex)
    }

    @Test
    fun `the feed's own color is kept`() {
        val line = boardLine(st("Victoria", "London Underground (TfL)", color = "123456", text = "FFFFFF"))
        assertEquals("#123456", line.colorHex)
        assertEquals("#FFFFFF", line.textColorHex)
        // The national rail feed's Overground color, which differs from the standard's.
        val mildmay = boardLine(st("Mildmay", "London Overground", color = "006fe6", text = "ffffff", mode = "REGIONAL_RAIL"))
        assertEquals("#006fe6", mildmay.colorHex)
        assertEquals("#ffffff", mildmay.textColorHex)
        // Without a fill, a feed's text color is passed on as before.
        assertEquals(null to "#000000", LineColors.pick(null, "000000", "Elsewhere Transit", listOf("1")))
    }

    @Test
    fun `single-line networks match on the agency alone`() {
        assertEquals("#00afad", boardLine(st("DLR", "London Docklands Light Railway - TfL", mode = "REGIONAL_RAIL")).colorHex)
        assertEquals("#5fb526", boardLine(st("Tram", "London Tramlink", mode = "TRAM")).colorHex)
        assertEquals("#dc241f", boardLine(st("London Cable Car", "IFS Cloud Cable Car", mode = "AREAL_LIFT")).colorHex)
        // The Elizabeth line's short name in the rail feed is a train number.
        assertEquals("#60399e", boardLine(st("XR286400", "Elizabeth line", mode = "REGIONAL_RAIL")).colorHex)
        // An Overground line by its name, and one the table does not name in the mode color.
        assertEquals("#ed1b00", boardLine(st("Windrush", "London Overground", mode = "REGIONAL_RAIL")).colorHex)
        assertEquals("#fa7b05", boardLine(st("Romford", "London Overground", mode = "REGIONAL_RAIL")).colorHex)
    }

    @Test
    fun `case, spacing and a trailing line do not count`() {
        assertEquals("#039be5", LineColors.lookup("london underground (tfl)", listOf("victoria"))?.fill)
        assertEquals("#039be5", LineColors.lookup("  London  Underground (TfL) ", listOf("Victoria line"))?.fill)
        assertEquals("#ffc80a", LineColors.lookup("London Underground (TfL)", listOf(null, "", "Circle"))?.fill)
    }

    @Test
    fun `a run's stop list and a planned leg take the same colors`() {
        val stop = Transitous.TripStop(name = "Oxford Circus", lat = 51.515, lon = -0.141, departure = "2026-01-01T10:00:00Z", tz = "Europe/London")
        val next = Transitous.TripStop(name = "Green Park", lat = 51.507, lon = -0.142, departure = "2026-01-01T10:02:00Z", tz = "Europe/London")
        val leg = Transitous.TripLeg(
            from = stop, to = next, mode = "SUBWAY", routeShortName = "Victoria", displayName = "Victoria",
            agencyName = "London Underground (TfL)",
        )
        val step = Transitous.buildTripStep(leg, atLat = 51.515, atLng = -0.141)!!
        assertEquals("#039be5", step.line?.colorHex)
        assertEquals("#000000", step.line?.textColorHex)

        val plan = """{"itineraries":[{"startTime":"2026-01-01T10:00:00Z","endTime":"2026-01-01T10:20:00Z","duration":1200,
            "legs":[{"mode":"SUBWAY","startTime":"2026-01-01T10:00:00Z","endTime":"2026-01-01T10:20:00Z","duration":1200,
            "routeShortName":"Jubilee","routeLongName":"","agencyName":"London Underground (TfL)","headsign":"Stanmore",
            "from":{"name":"Stratford","lat":51.541,"lon":-0.003,"departure":"2026-01-01T10:00:00Z","tz":"Europe/London"},
            "to":{"name":"Canary Wharf","lat":51.503,"lon":-0.018,"arrival":"2026-01-01T10:20:00Z","tz":"Europe/London"}}]}]}"""
        val ride = Transitous.parsePlan(plan, LatLng(51.541, -0.003), LatLng(51.503, -0.018)).single().steps.single()
        assertEquals("#838d93", ride.line?.colorHex)
        assertEquals("#000000", ride.line?.textColorHex)
    }

    @Test
    fun `the compiled table is the standard's RGB values`() {
        // TfL's color standard, Issue 11 (August 2026): line and mode colors as R, G, B.
        val standard = mapOf(
            "London Underground (TfL)" to mapOf(
                "Bakerloo" to Triple(178, 99, 0), "Central" to Triple(220, 36, 31), "Circle" to Triple(255, 200, 10),
                "District" to Triple(0, 125, 50), "Hammersmith & City" to Triple(245, 137, 166), "Jubilee" to Triple(131, 141, 147),
                "Metropolitan" to Triple(155, 0, 88), "Northern" to Triple(0, 0, 0), "Piccadilly" to Triple(0, 25, 168),
                "Victoria" to Triple(3, 155, 229), "Waterloo & City" to Triple(118, 208, 189),
            ),
            "London Overground" to mapOf(
                "Liberty" to Triple(93, 96, 97), "Lioness" to Triple(250, 166, 26), "Mildmay" to Triple(0, 119, 173),
                "Suffragette" to Triple(91, 189, 114), "Weaver" to Triple(130, 58, 98), "Windrush" to Triple(237, 27, 0),
                "*" to Triple(250, 123, 5),
            ),
            "Elizabeth line" to mapOf("*" to Triple(96, 57, 158)),
            "London Docklands Light Railway - TfL" to mapOf("*" to Triple(0, 175, 173)),
            "London Tramlink" to mapOf("*" to Triple(95, 181, 38)),
            "IFS Cloud Cable Car" to mapOf("*" to Triple(220, 36, 31)),
        )
        val table = Calibration.DEFAULT_TRANSIT_LINE_COLORS
        assertEquals(standard.keys, table.keys)
        for ((agency, lines) in standard) {
            assertEquals(agency, lines.keys, table.getValue(agency).keys)
            for ((line, rgb) in lines) {
                val v = table.getValue(agency).getValue(line).substringBefore('/').toInt(16)
                assertEquals("$agency $line", rgb, Triple(v shr 16 and 0xff, v shr 8 and 0xff, v and 0xff))
            }
        }
    }

    @Test
    fun `text is black or white by contrast`() {
        assertEquals("#000000", LineColors.textOn("#039be5")) // Victoria: 6.8 against 3.1
        assertEquals("#ffffff", LineColors.textOn("#dc241f")) // Central: 4.9 against 4.3
        assertEquals("#ffffff", LineColors.textOn("#000000"))
        assertEquals("#000000", LineColors.textOn("#ffc80a"))
        assertEquals(LineColors.Colors("#112233", "#eeeeee"), LineColors.parse("#112233/EEEEEE"))
        assertNull(LineColors.parse("12345"))
        assertNull(LineColors.parse("123456/zz0000"))
        assertNull(LineColors.parse("123456/000000/ffffff"))
    }

    @Test
    fun `the remote settings replace an agency and keep the others`() {
        val c = CalibrationStore.parseBundle(
            """{"version": 99, "transitLineColors": {
                "London Underground (TfL)": {"Victoria": "112233/ffffff", "Bad": "zz"},
                "Elsewhere Metro": {"1": "ff0000", "": "00ff00"},
                "Empty Agency": {"X": "nope"}
            }}""",
        )!!
        assertEquals(mapOf("Victoria" to "112233/ffffff"), c.transitLineColors["London Underground (TfL)"])
        assertEquals(mapOf("1" to "ff0000"), c.transitLineColors["Elsewhere Metro"])
        assertNull(c.transitLineColors["Empty Agency"])
        assertEquals(Calibration.DEFAULT_TRANSIT_LINE_COLORS["London Tramlink"], c.transitLineColors["London Tramlink"])
        val pushed = c.transitLineColors
        assertEquals("#112233" to "#ffffff", LineColors.pick(null, null, "London Underground (TfL)", listOf("Victoria"), pushed))
        assertEquals(null to null, LineColors.pick(null, null, "London Underground (TfL)", listOf("Central"), pushed))
        assertEquals("#ff0000" to "#000000", LineColors.pick("", null, "Elsewhere Metro", listOf("1"), pushed))
        // A bundle without the field keeps the compiled table.
        assertEquals(Calibration.DEFAULT_TRANSIT_LINE_COLORS, CalibrationStore.parseBundle("""{"version": 99}""")!!.transitLineColors)
    }
}
