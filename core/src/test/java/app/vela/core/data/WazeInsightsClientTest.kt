package app.vela.core.data

import app.vela.core.util.S2Cell
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class WazeInsightsClientTest {
    private fun varint(v: Long): ByteArray {
        val out = ByteArrayOutputStream()
        var x = v
        while (true) {
            if ((x and 0x7FL.inv()) == 0L) {
                out.write(x.toInt())
                return out.toByteArray()
            }
            out.write((x.toInt() and 0x7F) or 0x80)
            x = x ushr 7
        }
    }

    private fun tag(field: Int, wire: Int, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(varint(((field shl 3) or wire).toLong()))
        if (wire == 2) out.write(varint(payload.size.toLong()))
        out.write(payload)
        return out.toByteArray()
    }

    private fun strField(field: Int, s: String) = tag(field, 2, s.toByteArray(Charsets.UTF_8))
    private fun varintField(field: Int, v: Long) = tag(field, 0, varint(v))

    @Test fun `grpc frame roundtrip`() {
        val payload = byteArrayOf(10, 4, 1, 2, 3, 4)
        val framed = WazeInsightsClient.frameGrpcMessage(payload)
        assertEquals(5 + payload.size, framed.size)
        assertEquals(0, framed[0].toInt())
        val unframed = WazeInsightsClient.unframeGrpcMessage(framed)
        assertNotNull(unframed)
        assertArrayEquals(payload, unframed)
    }

    @Test fun `parseGetTokenResponse reads token and expiration`() {
        val bytes = strField(1, "tok_abc123") + varintField(2, 1798199999000L)
        val parsed = WazeInsightsClient.parseGetTokenResponse(bytes)
        assertEquals("tok_abc123", parsed.token)
        assertEquals(1798199999000L, parsed.expireTimeMs)
    }

    @Test fun `parseGetInsightsTileResponse decodes negative coords and alert categories`() {
        val nowSec = System.currentTimeMillis() / 1000L
        // Point near Davis, CA (38.5449, -121.7405 -> negative lon_times_1000000)
        val coord = varintField(101, (-121_740_500).toLong()) + varintField(102, 38_544_900L)
        val pointGeo = tag(1, 2, coord)
        val pointInfo = tag(1, 2, pointGeo)
        val reportingInfo = tag(2, 2, varintField(1, nowSec))
        val policeAlert = strField(1, "uuid-pol-1") +
            varintField(2, 5L) +
            strField(3, "POLICE_HIDING") +
            tag(5, 2, reportingInfo)
        val insight1 = tag(1, 2, pointInfo) + tag(3, 2, policeAlert)

        // Crash alert using S2Cell fallback location
        val crashAlert = strField(1, "uuid-crash-1") +
            varintField(2, 2L) +
            strField(3, "CRASH_MAJOR") +
            tag(5, 2, reportingInfo)
        val s2Info = strField(1, S2Cell.toToken(S2Cell.cellId(38.5449, -121.7405, 16)))
        val insight2 = tag(5, 2, s2Info) + tag(3, 2, crashAlert)

        // Road closure
        val closure = strField(1, "uuid-close-1") +
            varintField(2, 1L) +
            varintField(3, 3L) +
            tag(6, 2, reportingInfo)
        val insight3 = tag(1, 2, pointInfo) + tag(4, 2, closure)

        // Traffic jam alert
        val jamAlert = strField(1, "uuid-jam-1") +
            varintField(2, 0L) +
            strField(3, "TRAFFIC_STANDSTILL") +
            tag(5, 2, reportingInfo)
        val insight4 = tag(1, 2, pointInfo) + tag(3, 2, jamAlert)

        val tile = tag(2, 2, insight1) + tag(2, 2, insight2) + tag(2, 2, insight3) + tag(2, 2, insight4)
        val resp = tag(1, 2, tile)

        val alerts = WazeInsightsClient.parseGetInsightsTileResponse(resp)
        assertEquals(4, alerts.size)

        assertEquals("uuid-pol-1", alerts[0].id)
        assertEquals(WazeAlertCategory.POLICE, alerts[0].category())
        assertEquals("POLICE_HIDING", alerts[0].subtype)
        assertEquals(5, alerts[0].nThumbsUp)
        assertEquals(38.5449, alerts[0].loc.lat, 1e-4)
        assertEquals(-121.7405, alerts[0].loc.lng, 1e-4)

        assertEquals("uuid-crash-1", alerts[1].id)
        assertEquals(WazeAlertCategory.ACCIDENT, alerts[1].category())
        assertEquals(38.5449, alerts[1].loc.lat, 0.01)
        assertEquals(-121.7405, alerts[1].loc.lng, 0.01)

        assertEquals("uuid-close-1", alerts[2].id)
        assertEquals(WazeAlertCategory.ROAD_CLOSED, alerts[2].category())
        assertEquals("ROAD_CLOSED_CONSTRUCTION", alerts[2].subtype)

        assertEquals("uuid-jam-1", alerts[3].id)
        assertEquals(WazeAlertCategory.JAM, alerts[3].category())
        assertEquals("TRAFFIC_STANDSTILL", alerts[3].subtype)
    }

    @Test fun `parseEnvironmentDiscovery extracts host or env fallback`() {
        assertEquals("wig-am.waze.com", WazeInsightsClient.parseEnvironmentDiscovery(strField(1, "wig-am.waze.com") + varintField(2, 2L)))
        assertEquals("wig-il.waze.com", WazeInsightsClient.parseEnvironmentDiscovery(varintField(2, 1L)))
        assertEquals("wig-row.waze.com", WazeInsightsClient.parseEnvironmentDiscovery(varintField(2, 3L)))
    }

    @Test fun `parseRegisterResponse extracts guest credentials`() {
        val regOk = strField(1, "world_abc") + strField(2, "pw123") + strField(3, "CN+tok")
        val batch = tag(1001, 2, tag(2220, 2, regOk))
        val parsed = WazeInsightsClient.parseRegisterResponse(batch)
        assertEquals("world_abc", parsed.username)
        assertEquals("pw123", parsed.password)
        assertEquals("CN+tok", parsed.token)
    }

    @Test fun `parseVerifyEmailResponse and RegisterConnect decode tokens`() {
        val okStatus = varintField(1, 0L)
        val ve = tag(1, 2, okStatus) + strField(6, "ver-tok-1") + varintField(8, 6L)
        val veParsed = WazeInsightsClient.parseVerifyEmailResponse(tag(1001, 2, tag(2453, 2, ve)))
        assertEquals("ver-tok-1", veParsed.verificationToken)
        assertEquals(6, veParsed.pinDigits)
        assertEquals(null, veParsed.failureType)

        val cve = tag(1, 2, okStatus) + strField(4, "u@example.com") + strField(7, "reg-tok-9")
        val cveParsed = WazeInsightsClient.parseCompleteVerifyEmailResponse(tag(1001, 2, tag(2470, 2, cve)))
        assertEquals("u@example.com", cveParsed.email)
        assertEquals("reg-tok-9", cveParsed.registrationToken)

        val rcs = strField(1, "wazer_real") + strField(2, "secret") + strField(7, "u@example.com") + strField(10, "CN+real")
        val rcParsed = WazeInsightsClient.parseRegisterConnectResponse(tag(1001, 2, tag(2448, 2, rcs)))
        assertEquals("wazer_real", rcParsed.userName)
        assertEquals("CN+real", rcParsed.token)
    }

    @Test fun `encodeCompleteVerifyEmailRequest omits field 2 email_token`() {
        val bytes = WazeInsightsClient.encodeCompleteVerifyEmailRequest("ver-tok-1", "123456")
        val expected = strField(1, "ver-tok-1") + strField(3, "123456") + varintField(4, 1L)
        assertArrayEquals(expected, bytes)

        val veBytes = WazeInsightsClient.encodeVerifyEmailRequest("user@example.com")
        val expectedVe = strField(3, "user@example.com") +
            strField(6, "WAZE_UID") +
            varintField(9, 0L) +
            varintField(10, 1L) +
            varintField(11, 1L)
        assertArrayEquals(expectedVe, veBytes)
    }

    @Test fun `parseCompleteVerifyEmailResponse accepts status OK even when failure_type 0 is serialized`() {
        val okStatus = varintField(1, 0L)
        val cve = tag(1, 2, okStatus) + varintField(2, 0L) + strField(4, "u@example.com") + strField(7, "reg-tok-9")
        val parsed = WazeInsightsClient.parseCompleteVerifyEmailResponse(tag(1001, 2, tag(2470, 2, cve)))
        assertEquals(false, parsed.hasStatusError)
        assertEquals("reg-tok-9", parsed.registrationToken)
    }
}
