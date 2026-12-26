package app.vela.data

import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import org.junit.Assert.assertEquals
import org.junit.Test

class CameraStreamProxyTest {
    @Test fun playlistUrisAreRewrittenThroughTheProxy() {
        val text = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\",IV=0x1\n#EXTINF:2.0,\nseg1.ts?x=1\n\n#EXTINF:2.0,\nseg2.ts\n"
        val out = CameraStreamProxy.rewritePlaylist(text) { "P(" + it + ")" }
        assertEquals("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-KEY:METHOD=AES-128,URI=\"P(key.bin)\",IV=0x1\n#EXTINF:2.0,\nP(seg1.ts?x=1)\n\n#EXTINF:2.0,\nP(seg2.ts)\n", out)
    }

    @Test fun hintKeepsTheExtensionSoThePlayerCanSniffTheType() {
        assertEquals("index.m3u8", CameraStreamProxy.hintOf("https://h/live/index.m3u8?token=a/b"))
        assertEquals("seg1.ts", CameraStreamProxy.hintOf("https://h/a/seg1.ts"))
        assertEquals("s", CameraStreamProxy.hintOf("https://h/"))
    }

    @Test fun failuresAreClassified() {
        assertEquals(StreamFailure.Kind.HTTP_GONE, StreamFailure.fromStatus("h", 404, null, emptyList()).kind)
        assertEquals(StreamFailure.Kind.HTTP_DENIED, StreamFailure.fromStatus("h", 403, null, emptyList()).kind)
        assertEquals(StreamFailure.Kind.HTTP_OTHER, StreamFailure.fromStatus("h", 503, null, emptyList()).kind)
        assertEquals(StreamFailure.Kind.TIMEOUT, StreamFailure.fromException("h", SocketTimeoutException("t")).kind)
        assertEquals(StreamFailure.Kind.DNS, StreamFailure.fromException("h", UnknownHostException("h")).kind)
        val chain = SSLHandshakeException("java.security.cert.CertPathValidatorException: Trust anchor for certification path not found.")
        assertEquals(StreamFailure.Kind.TLS_CHAIN, StreamFailure.fromException("h", chain).kind)
        val expired = SSLHandshakeException("x").apply { initCause(java.security.cert.CertificateExpiredException("expired")) }
        assertEquals(StreamFailure.Kind.TLS_EXPIRED, StreamFailure.fromException("h", expired).kind)
        assertEquals(app.vela.R.string.camera_fail_offline, StreamFailure.fromStatus("h", 404, null, emptyList()).words)
    }

    @Test fun aFragmentedMp4PlaylistIsAskedForInTheFormEveryPlayerReads() {
        assertEquals("https://h/a/playlist.m3u8", CameraStreamClient.playable("https://h/a/playlist_sfm4s.m3u8"))
        assertEquals("https://h/a/index.m3u8", CameraStreamClient.playable("https://h/a/index.m3u8"))
    }
}
