package app.vela.data

import app.vela.core.model.LatLng
import app.vela.core.util.MvtLines
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.IOException

class StreamedSpeedLimitTest {
    private val here = LatLng(38.54, -121.75)
    private fun road(meters: Double, speed: String): MvtLines.Line {
        val lat = here.lat + meters / 111_320.0
        return MvtLines.Line(mapOf("maxspeed" to speed), listOf(LatLng(lat, here.lng - .01), LatLng(lat, here.lng + .01)))
    }

    @Test fun `a crossing segment counts even with both ends far away and an unknown limit closer`() {
        val roads = listOf(road(15.0, "40"), road(0.0, "signals"), road(4.0, "60"), road(4.0, "80"))
        assertEquals(60.0, StreamedSpeedLimit.nearest(roads, here.lat, here.lng))
        assertNull(StreamedSpeedLimit.nearest(listOf(road(21.0, "50")), here.lat, here.lng))
    }

    @Test fun `a failed header waits one badge poll per archive instead of retrying every sample`() {
        val saved = StreamedSpeedLimit.http
        val attempts = mutableListOf<String>()
        val uris = listOf("pmtiles://https://example.invalid/a", "pmtiles://https://example.invalid/b")
        var now = 0L
        StreamedSpeedLimit.http = OkHttpClient.Builder().addInterceptor {
            attempts.add(it.request().url.encodedPath)
            now += 500L
            throw IOException("No signal")
        }.build()
        try {
            repeat(81) { StreamedSpeedLimit.limitAt(uris, here.lat, here.lng) { now } }
            assertEquals(listOf("/a", "/b"), attempts)
            now = 2_999L
            StreamedSpeedLimit.limitAt(uris, here.lat, here.lng) { now }
            assertEquals(2, attempts.size)
            now++
            StreamedSpeedLimit.limitAt(uris.take(1), here.lat, here.lng) { now }
            assertEquals(listOf("/a", "/b", "/a"), attempts)
        } finally {
            StreamedSpeedLimit.http = saved
        }
    }
}
