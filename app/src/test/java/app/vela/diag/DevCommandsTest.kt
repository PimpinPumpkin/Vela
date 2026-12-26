package app.vela.diag

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The adb developer commands (SPEC 14.2): the gate, the parsing, the table. Fixture places are
 *  Davis and Sacramento, CA. */
class DevCommandsTest {
    /** A table over a list that records what ran, in place of the map. */
    private val ran = mutableListOf<String>()
    private val table = listOf(
        DevCommands.Command<MutableList<String>>("say", "say <text>", "speak it") { m, a -> m += "say:$a"; "ok" },
        DevCommands.Command<MutableList<String>>("state", "state", "one line") { m, _ -> m += "state"; "mode=browse" },
        DevCommands.Command<MutableList<String>>("boom", "boom", "throws") { _, a -> error("secret $a") },
    )

    private fun answer(cmd: String?, arg: String? = null, enabled: Boolean = true, map: MutableList<String>? = ran) =
        DevCommands.answer(enabled, cmd, arg, map, table)

    @Test fun withTheSwitchOffNothingAnswersAndNothingRuns() {
        assertNull(answer("say", "developer alert", enabled = false))
        assertNull(answer("help", enabled = false))
        assertNull(answer("nonsense", enabled = false))
        assertTrue(ran.isEmpty())
    }

    @Test fun theArgumentComesFromArgOrAfterTheName() {
        assertEquals("ok", answer("say", "  developer alert, the light is late "))
        assertEquals("ok", answer(" SAY  developer alert, two  spaces "))
        assertEquals(listOf("say:developer alert, the light is late", "say:developer alert, two  spaces"), ran)
        assertEquals("say" to "", DevCommands.parse("say", null))
        assertEquals("" to "", DevCommands.parse(null, null))
    }

    @Test fun aMissingArgumentAnUnknownNameAndNoMapAreSaidAndRunNothing() {
        assertEquals("error: usage: say <text>", answer("say"))
        assertEquals("error: usage: say <text>", answer("say", "   "))
        assertEquals("error: unknown command fly; try help", answer("fly"))
        assertEquals("error: the map is not open; open Vela first", answer("state", map = null))
        assertTrue(ran.isEmpty())
    }

    @Test fun helpAnswersWithoutTheMapAndListsEveryCommand() {
        for (h in listOf(answer("help", map = null), answer(null, map = null), answer("  ", map = null))) {
            assertEquals("help: list the commands\nsay <text>: speak it\nstate: one line\nboom: throws", h)
        }
        val real = DevCommands.help(DevCommands.COMMANDS)
        for (name in listOf("say", "state", "route", "start", "end", "notice", "sim", "trip")) {
            assertTrue("help lists $name", real.lines().any { it.startsWith("$name ") || it.startsWith("$name:") })
        }
    }

    @Test fun aCommandThatThrowsAnswersWithTheTypeOnly() {
        assertEquals("error: IllegalStateException", answer("boom", "developer alert"))
    }

    @Test fun commandsThatTakeAnArgumentSayItInTheirUsage() {
        val needs = DevCommands.COMMANDS.filter { it.needsArg }.map { it.name }
        assertEquals(listOf("say", "route", "notice", "sim"), needs)
    }

    @Test fun routeTakesACoordinateAPlaceOrALink() {
        val point = DevCommands.routeLink("38.5816,-121.4944")
        assertNotNull(point)
        assertTrue(point!!.directions)
        assertEquals(38.5816, point.lat!!, 1e-9)
        assertEquals(-121.4944, point.lng!!, 1e-9)

        val place = DevCommands.routeLink("1451 W Covell Blvd, Davis, CA 95616")
        assertTrue(place!!.directions)
        assertEquals("1451 W Covell Blvd, Davis, CA 95616", place.query)

        val link = DevCommands.routeLink("https://www.google.com/maps/dir/?api=1&origin=38.5449,-121.7405&destination=Sacramento")
        assertEquals("Sacramento", link!!.query)
        assertEquals(38.5449, link.origin!!.lat!!, 1e-9)

        // A place link opens directions too: the command is route.
        assertTrue(DevCommands.routeLink("geo:38.5449,-121.7405")!!.directions)
        assertNull(DevCommands.routeLink("  "))
    }

    @Test fun simTakesATypedCoordinateOnly() {
        assertEquals(app.vela.core.model.LatLng(38.5449, -121.7405), DevCommands.point(" 38.5449, -121.7405 "))
        assertNull(DevCommands.point("Davis"))
        assertNull(DevCommands.point("95.0,-121.7"))
    }

    /** The receiver is reachable from the adb shell only: exported behind DUMP. */
    @Test fun theReceiverNeedsTheDumpPermission() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        val receiver = Regex("""<receiver\s[^>]*android:name="\.diag\.DevCommandReceiver"[^>]*>""").find(manifest)?.value
        assertNotNull("DevCommandReceiver is declared", receiver)
        assertTrue(receiver!!.contains("""android:permission="android.permission.DUMP""""))
    }
}
