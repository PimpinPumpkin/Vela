package app.vela.core.data.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraEmbedTest {
    private val live = """{"playabilityStatus":{"status":"OK"},"streamingData":{"expiresInSeconds":"21540","adaptiveFormats":[],
        "hlsManifestUrl":"https://manifest.example/api/manifest/hls_variant/expire/1796193730/id/AAAAAAAAAAA.20/source/yt_live_broadcast"}}"""

    @Test fun directoryPagesNameTheirStreamRequest() {
        assertEquals("Ab12Cd34", CameraEmbed.directoryId("https://worldwatcher.live/Ab12Cd34"))
        assertEquals("Ab12Cd34", CameraEmbed.directoryId("https://worldwatcher.live/cam/Ab12Cd34/"))
        assertEquals("https://worldwatcher.live/api/cameras/Ab12Cd34/stream", CameraEmbed.directoryStreamUrl("https://worldwatcher.live/Ab12Cd34?x=1"))
        assertNull(CameraEmbed.directoryId("https://example.com/Ab12Cd34"))
        assertNull(CameraEmbed.directoryId("https://worldwatcher.live/api/cameras/x/stream"))
        assertNull(CameraEmbed.directoryStreamUrl("http://worldwatcher.live/Ab12Cd34"))
    }

    @Test fun streamReplyGivesTheYoutubeAddress() {
        assertEquals("https://www.youtube.com/watch?v=AAAAAAAAAAA", CameraEmbed.youtubeOf("""{"youtube":"https://www.youtube.com/watch?v=AAAAAAAAAAA"}"""))
        assertNull(CameraEmbed.youtubeOf("""{"youtube":""}"""))
        assertNull(CameraEmbed.youtubeOf("""{"other":"x"}"""))
        assertNull(CameraEmbed.youtubeOf("not json"))
        assertNull(CameraEmbed.youtubeOf("[1,2]"))
    }

    @Test fun videoIdFromEveryAddressShape() {
        assertEquals("AAAAAAAAAAA", CameraEmbed.videoId("https://www.youtube.com/watch?v=AAAAAAAAAAA"))
        assertEquals("AAAAAAAAAAA", CameraEmbed.videoId("https://www.youtube.com/watch?feature=share&v=AAAAAAAAAAA&t=3"))
        assertEquals("AAAAAAAAAAA", CameraEmbed.videoId("https://youtu.be/AAAAAAAAAAA?si=x"))
        assertEquals("a-_Z0123456", CameraEmbed.videoId("https://www.youtube.com/embed/a-_Z0123456"))
        assertEquals("AAAAAAAAAAA", CameraEmbed.videoId("https://www.youtube.com/live/AAAAAAAAAAA"))
        assertEquals("AAAAAAAAAAA", CameraEmbed.videoId(" AAAAAAAAAAA "))
        assertNull(CameraEmbed.videoId("https://www.youtube.com/channel/UCxxxxxxxxxxxxxxxxxxxxxx"))
        assertNull(CameraEmbed.videoId("https://example.com/"))
    }

    @Test fun playerBodyCarriesTheClientAndTheId() {
        val b = CameraEmbed.playerBody("AAAAAAAAAAA")
        assertTrue(b.contains("\"clientName\":\"ANDROID\""))
        assertTrue(b.contains("\"videoId\":\"AAAAAAAAAAA\""))
        assertTrue(b.contains("\"clientVersion\":\"${CameraEmbed.CLIENT_VERSION}\""))
        assertTrue(!b.contains("apiKey"))
    }

    @Test fun liveReplyGivesManifestAndValidityWithAMargin() {
        val r = CameraEmbed.parsePlayer(live) as CameraEmbed.PlayerReply.Hls
        assertTrue(r.url.startsWith("https://manifest.example/"))
        assertEquals(21_540_000L - 60_000L, r.ttlMs)
    }

    @Test fun validityFallsBackToTheManifestsOwnExpiry() {
        val far = System.currentTimeMillis() / 1000 + 3600
        val body = """{"playabilityStatus":{"status":"OK"},"streamingData":{"hlsManifestUrl":"https://m.example/expire/$far/id/x"}}"""
        val r = CameraEmbed.parsePlayer(body) as CameraEmbed.PlayerReply.Hls
        assertTrue(r.ttlMs in 3_400_000L..3_540_000L)
    }

    @Test fun repliesWithoutAManifestSayWhy() {
        val gone = CameraEmbed.parsePlayer("""{"playabilityStatus":{"status":"UNPLAYABLE","reason":"Video unavailable"}}""")
        assertEquals("UNPLAYABLE: Video unavailable", (gone as CameraEmbed.PlayerReply.NoManifest).reason)
        val ended = CameraEmbed.parsePlayer("""{"playabilityStatus":{"status":"OK"},"streamingData":{"adaptiveFormats":[]}}""")
        assertEquals("no manifest", (ended as CameraEmbed.PlayerReply.NoManifest).reason)
        assertTrue(CameraEmbed.parsePlayer("") is CameraEmbed.PlayerReply.NoManifest)
        assertTrue(CameraEmbed.parsePlayer("""{"playabilityStatus":{"status":"OK"}}""") is CameraEmbed.PlayerReply.NoManifest)
        // A manifest that is not https is never played.
        assertTrue(CameraEmbed.parsePlayer("""{"playabilityStatus":{"status":"OK"},"streamingData":{"hlsManifestUrl":"http://m.example/x"}}""") is CameraEmbed.PlayerReply.NoManifest)
    }

    @Test fun botCheckReplyIsRecognizedAsSignInRequired() {
        // The reply a datacenter or VPN address gets (saved shape, no personal data).
        val bot = """{"responseContext":{},"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"Sign in to confirm you’re not a bot","errorScreen":{}}}"""
        val r = CameraEmbed.parsePlayer(bot)
        assertTrue(r is CameraEmbed.PlayerReply.SignInRequired)
        assertTrue((r as CameraEmbed.PlayerReply.SignInRequired).reason.contains("not a bot"))
        // The same words under another status are still the bot check; an ordinary unavailable video is not.
        assertTrue(CameraEmbed.parsePlayer("""{"playabilityStatus":{"status":"UNPLAYABLE","reason":"Please confirm you are not a bot"}}""") is CameraEmbed.PlayerReply.SignInRequired)
        assertTrue(CameraEmbed.parsePlayer("""{"playabilityStatus":{"status":"ERROR","reason":"This video is unavailable"}}""") is CameraEmbed.PlayerReply.NoManifest)
    }

    @Test fun cacheKeepsAManifestForItsValidityOnly() {
        var now = 1_000L
        val c = CameraEmbed.Cache({ now })
        assertNull(c.get("AAAAAAAAAAA"))
        c.put("AAAAAAAAAAA", CameraEmbed.PlayerReply.Hls("https://m.example/1", 5_000))
        now = 5_999L; assertEquals("https://m.example/1", c.get("AAAAAAAAAAA"))
        now = 6_000L; assertNull(c.get("AAAAAAAAAAA"))
        c.put("BBBBBBBBBBB", CameraEmbed.PlayerReply.Hls("https://m.example/2", 0))
        assertNull(c.get("BBBBBBBBBBB"))
    }

    @Test fun cacheEvictsTheOldestPastItsLimit() {
        val c = CameraEmbed.Cache({ 0L }, max = 2)
        for (i in 1..3) c.put("id$i", CameraEmbed.PlayerReply.Hls("https://m.example/$i", 1000))
        assertNull(c.get("id1")); assertNotNull(c.get("id2")); assertNotNull(c.get("id3"))
    }

    @Test fun embedPageMutesAndAutoplays() {
        val h = CameraEmbed.embedHtml("AAAAAAAAAAA")
        assertTrue(h.contains("youtube.com/embed/AAAAAAAAAAA?autoplay=1&mute=1"))
    }
}
