package app.vela.core.airport

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Incheon accepts a 1440-minute wait the way the shared bound reads it (0..1440):
 * a 1440-minute open side stays an open 1440-minute checkpoint instead of closing the gate.
 */
class IcnParserMinutesBoundTest {
    // This is 14:00 KST on 2026-11-30, the same day as the row's ocrTm.
    private val now = 1_796_014_800_000L

    @Test fun `icn accepts a 1440 minute wait as open`() {
        val row = """{"gateId":"DG9_E","tmnlId":"1","wtngTm":"1440","gateStts":"OP","ocrTm":"20261130120000"}"""
        val list = IcnParser.parse(listOf("[$row]"), now)
        assertEquals(1, list.size)
        assertEquals(1440 to 1440, list[0].let { it.minMinutes to it.maxMinutes })
        assertEquals(CheckpointStatus.OPEN, list[0].status)
    }
}
