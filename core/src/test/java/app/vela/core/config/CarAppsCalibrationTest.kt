package app.vela.core.config

import org.junit.Assert.assertEquals
import org.junit.Test

/** The `carApps` list in the remote settings: the Android Auto replacements Settings > Android
 *  Auto names (SPEC 10.6, SPEC 11). */
class CarAppsCalibrationTest {
    private fun parse(carApps: String) = CalibrationStore.parseBundle("""{"version": 99, "carApps": $carApps}""")!!.carApps

    @Test fun `a good list is adopted in order`() {
        assertEquals(
            listOf(CarApp("One", "https://example.org/one"), CarApp("Two", "https://example.org/two")),
            parse("""[{"name": "One", "url": "https://example.org/one"}, {"name": " Two ", "url": "https://example.org/two"}]"""),
        )
    }

    @Test fun `an entry with a bad link or a blank name is dropped`() {
        val apps = parse(
            """[
                {"name": "Plain", "url": "http://example.org/plain"},
                {"name": "NoHost", "url": "https://"},
                {"name": "Space", "url": "https://example.org/a b"},
                {"name": "Script", "url": "javascript:alert(1)"},
                {"name": "NoUrl"},
                {"name": " ", "url": "https://example.org/blank"},
                {"url": "https://example.org/unnamed"},
                "not an object",
                {"name": "Good", "url": "https://example.org/good"}
            ]""",
        )
        assertEquals(listOf(CarApp("Good", "https://example.org/good")), apps)
    }

    @Test fun `at most six are kept`() {
        val list = (1..9).joinToString(",", "[", "]") { """{"name": "App $it", "url": "https://example.org/$it"}""" }
        assertEquals((1..6).map { "App $it" }, parse(list).map { it.name })
    }

    @Test fun `a missing field, a field that is not a list, or nothing usable keeps the compiled list`() {
        assertEquals(CarApp.DEFAULTS, CalibrationStore.parseBundle("""{"version": 99}""")!!.carApps)
        assertEquals(CarApp.DEFAULTS, parse("\"https://example.org\""))
        assertEquals(CarApp.DEFAULTS, parse("""{"name": "One", "url": "https://example.org/one"}"""))
        assertEquals(CarApp.DEFAULTS, parse("""[]"""))
        assertEquals(CarApp.DEFAULTS, parse("""[{"name": "Bad", "url": "ftp://example.org"}]"""))
        assertEquals(CarApp.DEFAULTS, Calibration.DEFAULT.carApps)
    }

    @Test fun `a note is kept when it is text and short, and left out otherwise`() {
        val long = "x".repeat(CarApp.NOTE_MAX + 1)
        val apps = parse(
            """[
                {"name": "Noted", "url": "https://example.org/a", "note": " A line. "},
                {"name": "Blank", "url": "https://example.org/b", "note": "  "},
                {"name": "Long", "url": "https://example.org/c", "note": "$long"},
                {"name": "Number", "url": "https://example.org/d", "note": 5},
                {"name": "None", "url": "https://example.org/e"}
            ]""",
        )
        assertEquals(
            listOf(
                CarApp("Noted", "https://example.org/a", "A line."),
                CarApp("Blank", "https://example.org/b"),
                CarApp("Long", "https://example.org/c"),
                CarApp("Number", "https://example.org/d"),
                CarApp("None", "https://example.org/e"),
            ),
            apps,
        )
    }

    @Test fun `the compiled list is Gearslip, AARE, Graphene Auto and myCar on their repositories`() {
        assertEquals(
            listOf(
                CarApp("Gearslip", "https://github.com/twinksoftware/Gearslip"),
                CarApp("AARE", "https://github.com/prototux/AARE"),
                CarApp("Graphene Auto", "https://github.com/psychobarge/graphene-auto"),
                CarApp("myCar", "https://github.com/SirioNero/MyCar"),
            ),
            CarApp.DEFAULTS,
        )
    }
}
