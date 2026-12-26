package app.vela.core.data.footprint

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * An ocean cut that leaves a sea-reaching boundary untouched is a failed cut (Helsinki on a cold start, 712 km2 with the sea kept):
 * the tiles are read once more, and when the second cut fails too there is no outline, never the unclipped polygon.
 */
class LandCutRetryTest {
    private fun res(p: String): ByteArray? = LandCutRetryTest::class.java.classLoader!!.getResourceAsStream(p)?.readBytes()

    private fun helsinki(): List<RemoteArea> {
        val root = Json.parseToJsonElement(res("footprint/helsinki_admin_osm.json")!!.toString(Charsets.UTF_8)).jsonObject
        return root["polys"]!!.jsonArray.map { pl ->
            val rings = pl.jsonArray.map { r -> r.jsonArray.map { LatLng(it.jsonArray[1].jsonPrimitive.double, it.jsonArray[0].jsonPrimitive.double) } }
            RemoteArea(rings[0], rings.drop(1), "Helsinki", "city boundary administrative")
        }
    }

    private fun resolver(tile: suspend (Int, Int, Int) -> ByteArray?) = PlaceFootprint(FootprintSources(
        tile = { z, x, y -> tile(z, x, y) }, nominatim = { _, _ -> null }, overpass = { _, _ -> null },
        nominatimArea = { _, _, _ -> helsinki() }, overpassArea = { _, _, _ -> null },
    ))

    @Test fun theBoundaryHelsinkiIsMostlySeaByTheBundledLand() {
        val share = LandOutlines.seaShare(helsinki())
        println("helsinki seaShare=$share")
        assertTrue("share=$share", share > PlaceFootprint.LAND_FAILED_CUT_SEA_SHARE)
    }

    @Test fun aCutThatFoundNoSeaFirstIsRetriedAndThenCuts() {
        val calls = ConcurrentHashMap<String, AtomicInteger>()
        val r = resolver { z, x, y ->
            val n = calls.getOrPut("$z/$x/$y") { AtomicInteger() }.incrementAndGet()
            if (n == 1) ByteArray(0) else res("footprint/helsinki_z11/hel_${z}_${x}_$y.pbf")
        }
        val out = runBlocking { r.resolve("k1", "Helsinki", null, "locality", LatLng(60.1699, 24.9384)) }
        println("retry: ${out.reason}")
        assertNotNull(out.reason, out.footprint)
        assertTrue("land only: ${out.reason}", out.footprint!!.m2 < 400e6)
        assertEquals(40, calls.values.sumOf { it.get() })
    }

    @Test fun twoFailedCutsGiveNoOutlineNeverTheSeaBoundary() {
        val r = resolver { _, _, _ -> ByteArray(0) }
        val out = runBlocking { r.resolve("k2", "Helsinki", null, "locality", LatLng(60.1699, 24.9384)) }
        println("never: ${out.reason}")
        assertNull(out.reason, out.footprint)
    }
}
