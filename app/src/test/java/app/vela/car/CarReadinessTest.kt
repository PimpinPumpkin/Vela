package app.vela.car

import app.vela.ui.settings.SettingsSection
import app.vela.ui.settings.settingsSearchIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Settings > Android Auto and the one-time card: which state a phone is in, when the card
 *  shows, and that the switch being off hides both (SPEC 10.6). */
class CarReadinessTest {
    private fun check(
        play: PlayServices = PlayServices.SYSTEM,
        auto: Boolean = true,
        recorded: Boolean = false,
    ) = CarCheck(play, autoInstalled = auto, recordedAsPlay = recorded)

    private fun card(
        c: CarCheck,
        switchOn: Boolean = true,
        done: Boolean = false,
        otherPrompt: Boolean = false,
        busy: Boolean = false,
    ) = CarReadiness.card(c, switchOn, done, otherPrompt, busy)

    private val everyPhone = listOf(
        check(recorded = false),
        check(recorded = true),
        check(auto = false),
        check(play = PlayServices.SANDBOXED),
        check(play = PlayServices.SANDBOXED, recorded = true),
        check(play = PlayServices.NONE),
    )

    @Test fun `play services kind from installed and system`() {
        assertEquals(PlayServices.SYSTEM, PlayServices.of(installed = true, system = true))
        assertEquals("GrapheneOS sandboxed Play: an ordinary app", PlayServices.SANDBOXED, PlayServices.of(installed = true, system = false))
        assertEquals(PlayServices.NONE, PlayServices.of(installed = false, system = false))
        assertEquals(PlayServices.NONE, PlayServices.of(installed = false, system = true))
    }

    @Test fun `a stock phone is ready, not recorded or without Android Auto`() {
        assertEquals(CarState.READY, check(recorded = true).state)
        assertEquals(CarState.NOT_RECORDED, check(recorded = false).state)
        assertEquals(CarState.NO_AUTO, check(auto = false).state)
        assertEquals("no Android Auto outranks the record", CarState.NO_AUTO, check(auto = false, recorded = true).state)
    }

    @Test fun `sandboxed Play is its own state whatever installed Vela`() {
        assertEquals(CarState.SANDBOXED, check(play = PlayServices.SANDBOXED, recorded = false).state)
        assertEquals("King Installer does not help there", CarState.SANDBOXED, check(play = PlayServices.SANDBOXED, recorded = true).state)
        assertEquals(CarState.SANDBOXED, check(play = PlayServices.SANDBOXED, auto = false).state)
    }

    @Test fun `no Play services means Android Auto cannot run`() {
        assertEquals(CarState.NO_PLAY, check(play = PlayServices.NONE, auto = false).state)
        assertEquals(CarState.NO_PLAY, check(play = PlayServices.NONE, auto = true, recorded = true).state)
    }

    @Test fun `the card shows where Android Auto is installed and would not list Vela`() {
        assertEquals(CarState.NOT_RECORDED, card(check(recorded = false)))
        assertEquals(CarState.SANDBOXED, card(check(play = PlayServices.SANDBOXED)))
        assertEquals("sandboxed, even when recorded as Play's", CarState.SANDBOXED, card(check(play = PlayServices.SANDBOXED, recorded = true)))
        assertEquals(CarState.NO_PLAY, card(check(play = PlayServices.NONE, auto = true)))
    }

    @Test fun `no card when the car would list Vela or there is no Android Auto`() {
        assertNull("ready: nothing to say", card(check(recorded = true)))
        assertNull(card(check(auto = false)))
        assertNull("sandboxed without Android Auto", card(check(play = PlayServices.SANDBOXED, auto = false)))
        assertNull("no Play and no Android Auto", card(check(play = PlayServices.NONE, auto = false)))
    }

    @Test fun `no card once answered, beside another prompt, or while busy`() {
        val c = check(recorded = false)
        assertNull("answered on this install", card(c, done = true))
        assertNull("another one-time prompt this launch", card(c, otherPrompt = true))
        assertNull("a drive, driving mode, a car session or an open sheet", card(c, busy = true))
        val sandboxed = check(play = PlayServices.SANDBOXED)
        assertNull(card(sandboxed, done = true))
        assertNull(card(sandboxed, otherPrompt = true))
        assertNull(card(sandboxed, busy = true))
    }

    @Test fun `with the switch off no phone gets the card`() {
        for (c in everyPhone) {
            assertNull("${c.state}", card(c, switchOn = false))
        }
        assertEquals("the same phone with the switch on", CarState.NOT_RECORDED, card(check(recorded = false), switchOn = true))
    }

    @Test fun `with the switch off Settings lists no Android Auto page and search cannot open it`() {
        assertFalse(SettingsSection.ANDROID_AUTO.offered(carReadiness = false))
        assertTrue(SettingsSection.ANDROID_AUTO.offered(carReadiness = true))
        for (section in SettingsSection.entries - SettingsSection.ANDROID_AUTO) {
            assertTrue("$section stays", section.offered(carReadiness = false))
        }
        assertTrue(settingsSearchIndex(carReadiness = false).none { it.second == SettingsSection.ANDROID_AUTO })
        assertTrue(settingsSearchIndex(carReadiness = true).any { it.second == SettingsSection.ANDROID_AUTO })
        assertEquals(
            "only the Android Auto entries go",
            settingsSearchIndex(carReadiness = true).filter { it.second != SettingsSection.ANDROID_AUTO },
            settingsSearchIndex(carReadiness = false),
        )
    }

    @Test fun `the card names only the first Android Auto replacement, Gearslip by default`() {
        val apps = listOf(
            app.vela.core.config.CarApp("A", "https://example.org/a"),
            app.vela.core.config.CarApp("B", "https://example.org/b"),
        )
        assertEquals("A", CarReadiness.cardName(apps))
        assertEquals("Gearslip", CarReadiness.cardName(app.vela.core.config.CarApp.DEFAULTS))
        assertEquals("an empty list still names one", "Gearslip", CarReadiness.cardName(emptyList()))
    }

    @Test fun `each known replacement keeps its own line wherever the list puts it`() {
        val lines = app.vela.core.config.CarApp.DEFAULTS.map { CarReadiness.noteRes(it.url) }
        assertTrue("every compiled app has a line", lines.all { it != null })
        assertEquals("no two share one", lines.size, lines.toSet().size)
        assertEquals(
            "matched on the link, not its case or a trailing slash",
            CarReadiness.noteRes("https://github.com/twinksoftware/Gearslip"),
            CarReadiness.noteRes("https://github.com/TwinkSoftware/gearslip/"),
        )
        assertEquals(null, CarReadiness.noteRes("https://example.org/a"))
    }
}
