package app.vela.core.source

import app.vela.core.config.Calibration
import app.vela.core.model.LatLng
import app.vela.core.model.StreetViewPano
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Instant

/** Recorded replies of the national street picture sites (`source/live/`), each also damaged, refused, and for another place. */
class StreetSourcesTest {
    @get:Rule val tmp = TemporaryFolder()

    @Before fun fresh() = SourceHealth.reset()

    private fun res(name: String) = checkNotNull(javaClass.getResource("/source/$name")) { name }.readText()

    /** "part of the address>file ..." as one site; anything else answers 404. */
    private fun web(files: String) = files.split(' ').associate { it.substringBefore('>') to res("live/" + it.substringAfter('>')) }

    private fun sources(web: Map<String, String>, at: String): LiveSources {
        SourceHealth.reset()
        val now = Instant.parse("2026-12-22T${at}Z").toEpochMilli()
        return LiveSources({ url, _ -> web.entries.firstOrNull { it.key in url }.let { SourceAnswer.Page(if (it == null) 404 else 200, "", it?.value.orEmpty()) } }, tmp.newFolder(), { now }, { Calibration.DEFAULT })
    }

    @Test fun `a national picture goes first only when it is over two years newer and stands there`() {
        fun pano(year: Int?, month: Int?, lat: Double = 37.5) = StreetViewPano("p", lat, 127.0, captureYear = year, captureMonth = month)
        val at = LatLng(37.5, 127.0)
        assertTrue(StreetShot.goesFirst(pano(2026, 9), pano(2024, 8), at))
        for ((local, google) in listOf(pano(2026, 9) to pano(2024, 9), pano(2026, 9) to pano(2018, null), pano(null, null) to pano(2018, 5), pano(2026, 9, 37.5004) to pano(2018, 5), pano(2015, 9) to pano(2018, 5))) assertTrue(!StreetShot.goesFirst(local, google, at))
        assertTrue(StreetShot.isOld(pano(2024, 11), 2026 * 12 + 11) && !StreetShot.isOld(pano(2024, 12), 2026 * 12 + 11) && !StreetShot.isOld(pano(null, null), 2026 * 12 + 11))
    }

    // --- street pictures

    private fun street(files: Map<String, String>, lat: Double, lng: Double, id: String? = null) = runBlocking { sources(files, "23:20:00").street(LatLng(lat, lng), id) { true } }

    private val streets = listOf(
        Triple("nearby>street_naver.json metadataV3>street_naver_links.json", LatLng(37.5670, 126.9780), "Naver 270 2026-9 2048 6144x1024 strip"),
        Triple("rv.map.kakao>street_kakao.json", LatLng(37.5661, 126.9785), "KakaoMap 90 2015-9 1280 1 picture"),
        Triple("panoramas/1.x>street_yandex.json", LatLng(41.0369, 28.9850), "Yandex 232 2024-7 1792 21 pieces"),
        Triple("api/search>street_panoramax.json", LatLng(48.8572, 2.3522), "Panoramax, Lejun 102 2025-12 2048 1 picture"),
    )

    @Test fun `a street picture says where it looks, when it was taken and by whom`() {
        for ((files, at, want) in streets) {
            val s = checkNotNull(street(web(files), at.lat, at.lng)) { want }
            val kind = if (s.strip != null) "${s.tiles.maxOf { it.x + 512 }}x${s.tiles.maxOf { it.y + 512 }} strip" else if (s.tiles.size == 1) "1 picture" else "${s.tiles.size} pieces"
            assertEquals(want, "${s.pano.copyright} ${Math.round(s.pano.headingDeg)} ${s.pano.captureYear}-${s.pano.captureMonth} ${s.width} $kind")
            assertTrue(want, s.pano.neighbors.isNotEmpty() && s.tiles.all { it.url.startsWith("https://") && '{' !in it.url })
            val next = s.pano.neighbors.first()
            assertTrue(next.panoId.startsWith(StreetShot.PREFIX) && next.distanceM in 3.0..45.0)
            assertNull(want, street(web(files), at.lat + 0.01, at.lng)) // a kilometer away
            assertNull(want, street(web(files).mapValues { res("wall_cloudflare.html") }, at.lat, at.lng))
            for (i in 0..8) for ((part, body) in web(files)) if ("Links" !in part && "metadata" !in part) assertNull("$want cut $i", street(web(files) + (part to body.take(body.length * i / 10)), at.lat, at.lng))
        }
        assertNull(street(mapOf("panoramas/1.x" to "{\"status\":\"error\",\"code\":404}"), 41.0369, 28.9850))
    }

    @Test fun `Panoramax serves federated panoramas outside France`() {
        val zurichReply = """
            {"type":"FeatureCollection","features":[
              {"id":"2fd5c73d-450b-4f90-b7a7-b7052bf531e5","type":"Feature","geometry":{"type":"Point","coordinates":[8.54172,47.37691]},
               "assets":{"sd":{"href":"https://images.panoramax.basi.re/derivates/2f/d5/c7/3d/450b-4f90-b7a7-b7052bf531e5/sd.jpg"}},
               "properties":{"datetime":"2026-06-14T10:20:00+00:00","view:azimuth":280,"geovisio:producer":"OneOSMUser",
               "pers:interior_orientation":{"field_of_view":360}}},
              {"id":"3ab1c73d-450b-4f90-b7a7-b7052bf531e6","type":"Feature","geometry":{"type":"Point","coordinates":[8.54185,47.37695]},
               "assets":{"sd":{"href":"https://images.panoramax.basi.re/derivates/3a/b1/c7/3d/450b-4f90-b7a7-b7052bf531e6/sd.jpg"}},
               "properties":{"datetime":"2026-06-14T10:20:05+00:00","view:azimuth":280,"geovisio:producer":"OneOSMUser",
               "pers:interior_orientation":{"field_of_view":360}}}
            ]}
        """.trimIndent()
        val shot = checkNotNull(street(mapOf("api/search" to zurichReply), 47.3769, 8.5417))
        assertEquals("Panoramax, OneOSMUser", shot.pano.copyright)
        assertEquals(280L, Math.round(shot.pano.headingDeg))
        assertEquals(2026, shot.pano.captureYear)
        assertEquals(6, shot.pano.captureMonth)
        assertEquals("https://images.panoramax.basi.re/derivates/2f/d5/c7/3d/450b-4f90-b7a7-b7052bf531e5/sd.jpg", shot.tiles.single().url)
        assertTrue(shot.pano.neighbors.isNotEmpty())
    }
}
