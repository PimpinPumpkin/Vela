package app.vela.data

import app.vela.data.CameraPlayers.Engine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraPlayersTest {
    @Test fun aStreamAddressThatRanOutIsAskedForAgainOnce() {
        val again = AskAgain(freshAfterMs = 60_000L)
        again.started(0L)
        assertTrue(again.ask(600_000L)) // it played ten minutes, then ran out
        assertFalse(again.ask(601_000L)) // the new one never played
        again.started(700_000L)
        assertTrue(again.ask(1_300_000L)) // it played long enough to earn another
        again.started(1_300_500L)
        assertFalse(again.ask(1_302_000L)) // failed at once: no loop
    }

    @Test fun aStreamStartsOnExoPlayerUntilAHostFailsThere() {
        CameraPlayers.forgetAll()
        assertEquals(Engine.EXO, CameraPlayers.firstEngine("cotrip.example"))
        CameraPlayers.rememberPlatformHost("Cotrip.Example")
        assertEquals(Engine.PLATFORM, CameraPlayers.firstEngine("cotrip.example"))
        assertEquals(Engine.EXO, CameraPlayers.firstEngine("other.example"))
        CameraPlayers.forgetAll()
    }

    @Test fun retryRules() {
        assertTrue(CameraPlayers.retryOnPlatform(Engine.EXO, null))
        // The platform player never hands back, so a stream cannot bounce between the two.
        assertFalse(CameraPlayers.retryOnPlatform(Engine.PLATFORM, null))
        // A network or HTTP failure seen by the proxy would be met by the other player too.
        assertFalse(CameraPlayers.retryOnPlatform(Engine.EXO, StreamFailure(StreamFailure.Kind.HTTP_DENIED, "h", httpStatus = 403)))
    }
}
