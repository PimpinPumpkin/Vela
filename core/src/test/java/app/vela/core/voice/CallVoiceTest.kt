package app.vela.core.voice

import android.media.AudioManager
import app.vela.core.voice.CallVoice.Route
import org.junit.Assert.assertEquals
import org.junit.Test

class CallVoiceTest {
    @Test fun `outside a call guidance plays as navigation audio whatever the switch says`() {
        for (mode in listOf(AudioManager.MODE_NORMAL, AudioManager.MODE_RINGTONE)) {
            assertEquals(Route.GUIDANCE, CallVoice.route(mode, speakInCalls = true, asCallAudio = true))
            assertEquals(Route.GUIDANCE, CallVoice.route(mode, speakInCalls = false, asCallAudio = true))
        }
    }

    @Test fun `a phone call and an internet call both play guidance as call audio`() {
        assertEquals(Route.CALL, CallVoice.route(AudioManager.MODE_IN_CALL, speakInCalls = true, asCallAudio = true))
        assertEquals(Route.CALL, CallVoice.route(AudioManager.MODE_IN_COMMUNICATION, speakInCalls = true, asCallAudio = true))
    }

    @Test fun `the switch off silences guidance in a call`() {
        assertEquals(Route.SILENT, CallVoice.route(AudioManager.MODE_IN_CALL, speakInCalls = false, asCallAudio = true))
        assertEquals(Route.SILENT, CallVoice.route(AudioManager.MODE_IN_COMMUNICATION, speakInCalls = false, asCallAudio = false))
    }

    @Test fun `the dial off keeps the navigation attributes in a call`() {
        assertEquals(Route.GUIDANCE, CallVoice.route(AudioManager.MODE_IN_CALL, speakInCalls = true, asCallAudio = false))
    }
}
