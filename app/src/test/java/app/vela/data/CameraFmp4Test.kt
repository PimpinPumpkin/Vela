package app.vela.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraFmp4Test {
    /** The first 0x74 bytes of a real Colorado CMAF segment: styp, a sidx whose earliest presentation time is 0xFFFFD89B7362F5B9, then moof. */
    private val head = ("00000034737479 70636d6663 00000000 69736f36 6461736 8 6d736468 6d736978 61766331 636d6663 636d6673 636d666c 636d6666" +
        "0000003473696478 01000000 00000001 00015f90 ffffd89b7362f5b9 00000000 00000000 00000001 00003a41 000752e2 80000000 00000568" +
        "6d6f6f66 00000010 6d666864").replace(" ", "")

    private fun bytes(hex: String) = ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    @Test fun sidxBecomesFreeAndNothingElseChanges() {
        val b = bytes(head)
        val before = b.copyOf()
        assertEquals(1, Fmp4.neutralizeSidx(b, b.size))
        val at = String(before, Charsets.ISO_8859_1).indexOf("sidx")
        assertEquals("free", String(b, at, 4, Charsets.ISO_8859_1))
        for (i in b.indices) if (i !in at until at + 4) assertEquals("byte $i", before[i], b[i])
        // A second pass finds nothing left to rename.
        assertEquals(0, Fmp4.neutralizeSidx(b, b.size))
    }

    @Test fun aSegmentWithoutSidxIsUntouchedAndAShortBufferIsSafe() {
        val b = bytes("0000000c66747970636d6663" + "0000001c6d6f6f760000000c6d766864" + "00000000")
        val before = b.copyOf()
        assertEquals(0, Fmp4.neutralizeSidx(b, b.size))
        assertTrue(before.contentEquals(b))
        assertEquals(0, Fmp4.neutralizeSidx(ByteArray(5), 5))
        assertEquals(0, Fmp4.neutralizeSidx(ByteArray(0), 0))
    }

    @Test fun onlySegmentExtensionsAreFixed() {
        assertTrue(Fmp4.isSegmentPath("/rtplive/x/media_w1_299353723_m3u8.cmfv"))
        assertTrue(Fmp4.isSegmentPath("/a/seg1.M4S"))
        assertFalse(Fmp4.isSegmentPath("/a/video1.mp4"))
        assertFalse(Fmp4.isSegmentPath("/a/playlist.m3u8"))
    }
}
