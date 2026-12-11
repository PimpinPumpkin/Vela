package app.vela.update

import app.vela.car.PlayServices
import app.vela.update.KeepUpdating.Prompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeepUpdatingTest {
    @Test fun `Android's own answer decides from 16 QPR2 on`() {
        assertTrue(KeepUpdating.applicable(platform = true, verifierInstalled = false, play = PlayServices.NONE))
        assertFalse(KeepUpdating.applicable(platform = false, verifierInstalled = true, play = PlayServices.SYSTEM))
    }

    @Test fun `before it, the verifier and Play services in the system`() {
        assertTrue(KeepUpdating.applicable(null, verifierInstalled = true, play = PlayServices.SYSTEM))
        assertFalse(KeepUpdating.applicable(null, verifierInstalled = false, play = PlayServices.SYSTEM))
        // GrapheneOS's sandboxed Play and a phone without Play have no verifier that acts.
        assertFalse(KeepUpdating.applicable(null, verifierInstalled = true, play = PlayServices.SANDBOXED))
        assertFalse(KeepUpdating.applicable(null, verifierInstalled = true, play = PlayServices.NONE))
    }

    @Test fun `only a phone without Play in its system is counted out`() {
        assertTrue(KeepUpdating.neverChecks(null, PlayServices.SANDBOXED))
        assertTrue(KeepUpdating.neverChecks(null, PlayServices.NONE))
        assertTrue(KeepUpdating.neverChecks(false, PlayServices.SANDBOXED))
        // A stock phone can get the verifier with a Play update, so it is never counted out.
        assertFalse(KeepUpdating.neverChecks(null, PlayServices.SYSTEM))
        assertFalse(KeepUpdating.neverChecks(false, PlayServices.SYSTEM))
        // Android names a verification service: it checks, whatever Play is.
        assertFalse(KeepUpdating.neverChecks(true, PlayServices.NONE))
    }

    @Test fun `an update handed off and not running did not install`() {
        assertTrue(KeepUpdating.didNotInstall(handedOff = 5236, running = 5222))
        assertFalse(KeepUpdating.didNotInstall(handedOff = 5236, running = 5236))
        // A newer build from somewhere else (Obtainium, F-Droid) counts as installed.
        assertFalse(KeepUpdating.didNotInstall(handedOff = 5236, running = 5240))
        assertFalse(KeepUpdating.didNotInstall(handedOff = 0, running = 5222))
    }

    @Test fun `the running build is compared on the legacy scale`() {
        // A chip build's code (2000 + run) * 10 + digit folds back to the scale the file name uses.
        assertTrue(KeepUpdating.didNotInstall(apkCode("vela-5236.apk")!!, legacyCode(52222)))
        assertFalse(KeepUpdating.didNotInstall(apkCode("vela-5236.apk")!!, legacyCode(52362)))
    }

    @Test fun `the code comes from the downloaded file's name`() {
        assertEquals(5236, apkCode("vela-5236.apk"))
        assertNull(apkCode("vela-5236.apk.part"))
        assertNull(apkCode("other.apk"))
    }

    @Test fun `the notice comes back a week after it was closed without a choice`() {
        val day = 24L * 60 * 60 * 1000
        val now = 1_800_000_000_000L
        assertTrue(KeepUpdating.noticeDue(done = false, lastShownMs = 0L, nowMs = now))
        assertFalse(KeepUpdating.noticeDue(done = false, lastShownMs = now - 6 * day, nowMs = now))
        assertTrue(KeepUpdating.noticeDue(done = false, lastShownMs = now - 7 * day, nowMs = now))
        assertFalse(KeepUpdating.noticeDue(done = true, lastShownMs = 0L, nowMs = now))
        // A stamp from the future: the clock moved back.
        assertTrue(KeepUpdating.noticeDue(done = false, lastShownMs = now + day, nowMs = now))
    }

    private fun prompt(
        force: Int = 0,
        applicable: Boolean = true,
        switchOn: Boolean = true,
        failed: Boolean = false,
        due: Boolean = true,
        otherPrompt: Boolean = false,
        busy: Boolean = false,
    ) = KeepUpdating.prompt(force, applicable, switchOn, failed, due, otherPrompt, busy)

    @Test fun `the notice shows on an applicable phone on a quiet launch`() {
        assertEquals(Prompt.NOTICE, prompt())
        assertNull(prompt(applicable = false))
        assertNull(prompt(switchOn = false))
        assertNull(prompt(due = false))
        assertNull(prompt(otherPrompt = true))
        assertNull(prompt(busy = true))
        assertNull(KeepUpdating.prompt(0, true, true, failed = false, due = true, otherPrompt = false, busy = false, noticeOn = false))
        assertEquals(Prompt.NOT_INSTALLED, KeepUpdating.prompt(0, true, true, failed = true, due = true, otherPrompt = false, busy = false, noticeOn = false))
    }

    @Test fun `the notice turns itself on from its date`() {
        val from = KeepUpdating.NOTICE_FROM_DAY
        assertEquals(java.time.LocalDate.of(2027, 1, 4).toEpochDay(), from)
        assertFalse(KeepUpdating.noticeOn(dial = null, today = from - 1, fromDay = from))
        assertTrue(KeepUpdating.noticeOn(dial = null, today = from, fromDay = from))
        assertTrue(KeepUpdating.noticeOn(dial = null, today = from + 90, fromDay = from))
        // Below 0 is the same as unset.
        assertFalse(KeepUpdating.noticeOn(dial = -1.0, today = from - 1, fromDay = from))
        assertTrue(KeepUpdating.noticeOn(dial = -1.0, today = from, fromDay = from))
    }

    @Test fun `a set switch decides whatever the date`() {
        val from = KeepUpdating.NOTICE_FROM_DAY
        assertTrue(KeepUpdating.noticeOn(dial = 1.0, today = from - 365, fromDay = from))
        assertFalse(KeepUpdating.noticeOn(dial = 0.0, today = from + 365, fromDay = from))
        assertFalse(KeepUpdating.noticeOn(dial = 0.4, today = from + 365, fromDay = from))
    }

    @Test fun `the date is clamped`() {
        assertEquals(KeepUpdating.NOTICE_FROM_DAY, KeepUpdating.noticeFrom(KeepUpdating.NOTICE_FROM_DAY.toDouble()))
        assertEquals(java.time.LocalDate.of(2026, 1, 1).toEpochDay(), KeepUpdating.noticeFrom(0.0))
        assertEquals(java.time.LocalDate.of(2030, 12, 31).toEpochDay(), KeepUpdating.noticeFrom(1e9))
        assertEquals(20_900L, KeepUpdating.noticeFrom(20_900.7))
    }

    @Test fun `a failed update says so first, but only where Android checks`() {
        assertEquals(Prompt.NOT_INSTALLED, prompt(failed = true))
        assertEquals(Prompt.NOT_INSTALLED, prompt(failed = true, due = false, otherPrompt = true))
        assertNull(prompt(failed = true, applicable = false))
        assertNull(prompt(failed = true, switchOn = false))
    }

    @Test fun `the adb dial forces either one`() {
        assertEquals(Prompt.NOTICE, prompt(force = 1, applicable = false, switchOn = false, due = false, otherPrompt = true))
        assertEquals(Prompt.NOT_INSTALLED, prompt(force = 2, applicable = false, switchOn = false))
    }
}
