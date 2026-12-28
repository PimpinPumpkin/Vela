package app.vela.core.hazard

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class HazardCacheCodecTest {

    @Test fun roundTripsSnapshotAndZones() {
        val ring = listOf(
            LatLng(38.50, -121.80),
            LatLng(38.50, -121.70),
            LatLng(38.60, -121.70),
            LatLng(38.50, -121.80),
        )
        val h = Hazard(
            id = "test-1",
            source = HazardSource.NWS,
            kind = HazardKind.FLOOD,
            severity = HazardSeverity.SEVERE,
            title = "Flash Flood Warning",
            headline = "Flood warning until 6 PM",
            description = "Heavy rain.",
            instruction = "Move to higher ground.",
            areaDesc = "Yolo, CA",
            issuedMs = 1_700_000_000_000L,
            startsMs = 1_700_000_000_000L,
            expiresMs = 1_700_003_600_000L,
            polygons = listOf(listOf(ring)),
            point = LatLng(38.55, -121.75),
            zoneIds = listOf("CAC113"),
            certainty = "Observed",
            urgency = "Immediate",
            issuer = "NWS Sacramento CA",
        )
        val snap = HazardSnapshot(
            hazards = listOf(h),
            fetchedAtMs = mapOf(HazardSource.NWS to 1_700_000_000_000L),
            stale = false,
        )
        val encoded = HazardCacheCodec.encode(snap)
        val decoded = HazardCacheCodec.decode(encoded)
        assertNotNull(decoded)
        assertEquals(1, decoded!!.snapshot.hazards.size)
        assertEquals("Flash Flood Warning", decoded.snapshot.hazards[0].title)
        assertEquals(4, decoded.snapshot.hazards[0].polygons[0][0].size)

        val zones = listOf(HazardCacheCodec.DecodedZone("CAC113", listOf(listOf(ring)), 1_700_000_000_000L))
        val zText = HazardCacheCodec.encodeZones(zones)
        val zDecoded = HazardCacheCodec.decodeZones(zText)
        assertNotNull(zDecoded)
        assertEquals(1, zDecoded!!.size)
        assertEquals("CAC113", zDecoded[0].id)
    }

    @Test fun rejectsBadJsonAndWrongVersion() {
        assertNull(HazardCacheCodec.decode("{not valid json"))
        assertNull(HazardCacheCodec.decode("""{"version": 999, "hazards": []}"""))
        assertNull(HazardCacheCodec.decodeZones("""{"version": 999, "zones": []}"""))
    }
}
