package app.vela.voice

import app.vela.core.voice.VelaPiper
import app.vela.core.voice.VelaVoicevox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GuidanceVoiceSetupTest {
    @Test fun nothingSavedIsTheBundledVoicevoxVoiceFirst() {
        assertEquals(
            VelaVoicevox.ENGINE_ID,
            GuidanceVoiceSetup.engineFrom(null, piperReady = true, voicevoxReady = true),
        )
        assertEquals(
            VelaVoicevox.ENGINE_ID,
            GuidanceVoiceSetup.engineFrom(null, piperReady = false, voicevoxReady = true),
        )
        assertEquals(
            VelaPiper.ENGINE_ID,
            GuidanceVoiceSetup.engineFrom(null, piperReady = true, voicevoxReady = false),
        )
        assertNull(GuidanceVoiceSetup.engineFrom(null, piperReady = false, voicevoxReady = false))
    }

    @Test fun eachVelaEngineIsHonouredAsItself() {
        // A saved vela.voicevox must not be rounded to Piper, nor the reverse.
        assertEquals(
            VelaVoicevox.ENGINE_ID,
            GuidanceVoiceSetup.engineFrom(VelaVoicevox.ENGINE_ID, piperReady = true, voicevoxReady = true),
        )
        assertEquals(
            VelaPiper.ENGINE_ID,
            GuidanceVoiceSetup.engineFrom(VelaPiper.ENGINE_ID, piperReady = true, voicevoxReady = true),
        )
    }

    @Test fun aSavedEngineThatCannotSpeakFallsBack() {
        assertEquals(
            VelaPiper.ENGINE_ID,
            GuidanceVoiceSetup.engineFrom(VelaVoicevox.ENGINE_ID, piperReady = true, voicevoxReady = false),
        )
        assertEquals(
            VelaVoicevox.ENGINE_ID,
            GuidanceVoiceSetup.engineFrom(VelaPiper.ENGINE_ID, piperReady = false, voicevoxReady = true),
        )
        assertNull(
            GuidanceVoiceSetup.engineFrom(VelaVoicevox.ENGINE_ID, piperReady = false, voicevoxReady = false),
        )
        assertNull(
            GuidanceVoiceSetup.engineFrom(VelaPiper.ENGINE_ID, piperReady = false, voicevoxReady = false),
        )
    }

    @Test fun aRemovedNeuralVoiceIsReadAsNothingSaved() {
        assertEquals(
            VelaVoicevox.ENGINE_ID,
            GuidanceVoiceSetup.engineFrom("vela.kokoro", piperReady = true, voicevoxReady = true),
        )
        assertEquals(
            VelaPiper.ENGINE_ID,
            GuidanceVoiceSetup.engineFrom("vela.matcha", piperReady = true, voicevoxReady = false),
        )
        assertNull(GuidanceVoiceSetup.engineFrom("vela.kokoro", piperReady = false, voicevoxReady = false))
    }

    @Test fun aSystemEngineThatWasPickedStays() {
        assertEquals(
            "com.google.android.tts",
            GuidanceVoiceSetup.engineFrom("com.google.android.tts", piperReady = true, voicevoxReady = true),
        )
        assertEquals(
            "org.nobody.espeak",
            GuidanceVoiceSetup.engineFrom("org.nobody.espeak", piperReady = false, voicevoxReady = false),
        )
    }
}
