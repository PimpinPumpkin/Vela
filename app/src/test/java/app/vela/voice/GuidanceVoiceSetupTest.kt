package app.vela.voice

import app.vela.core.voice.VelaPiper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GuidanceVoiceSetupTest {
    @Test fun nothingSavedIsTheVelaVoiceWhenOneIsInstalled() {
        assertEquals(VelaPiper.ENGINE_ID, GuidanceVoiceSetup.engineFrom(null, piperReady = true))
        assertNull(GuidanceVoiceSetup.engineFrom(null, piperReady = false))
    }

    @Test fun theVelaVoiceSavedNeedsItInstalled() {
        assertEquals(VelaPiper.ENGINE_ID, GuidanceVoiceSetup.engineFrom(VelaPiper.ENGINE_ID, piperReady = true))
        assertNull(GuidanceVoiceSetup.engineFrom(VelaPiper.ENGINE_ID, piperReady = false))
    }

    @Test fun aRemovedNeuralVoiceIsReadAsTheVelaVoice() {
        assertEquals(VelaPiper.ENGINE_ID, GuidanceVoiceSetup.engineFrom("vela.kokoro", piperReady = true))
        assertEquals(VelaPiper.ENGINE_ID, GuidanceVoiceSetup.engineFrom("vela.matcha", piperReady = true))
        assertNull(GuidanceVoiceSetup.engineFrom("vela.kokoro", piperReady = false))
    }

    @Test fun aSystemEngineThatWasPickedStays() {
        assertEquals("com.google.android.tts", GuidanceVoiceSetup.engineFrom("com.google.android.tts", piperReady = true))
        assertEquals("org.nobody.espeak", GuidanceVoiceSetup.engineFrom("org.nobody.espeak", piperReady = false))
    }
}
