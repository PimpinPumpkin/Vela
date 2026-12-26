package app.vela.core.voice

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class PcmResamplerTest {
    private fun shorts(bytes: ByteArray): ShortArray =
        ShortArray(bytes.size / 2) { ((bytes[2 * it].toInt() and 0xFF) or (bytes[2 * it + 1].toInt() shl 8)).toShort() }

    private fun tone(rate: Int, seconds: Double, hz: Double = 440.0) =
        FloatArray((rate * seconds).toInt()) { (0.5 * sin(2 * PI * hz * it / rate)).toFloat() }

    @Test fun `the same rate passes samples through`() {
        val input = floatArrayOf(0f, 0.5f, -0.5f, 1f, -1f)
        val out = shorts(PcmResampler(16000, 16000, 1).convert(input, 0, input.size))
        assertArrayEquals(shortArrayOf(0, 16383, -16383, 32767, -32767), out)
    }

    @Test fun `Piper's rate to a car channel keeps the length`() {
        val input = tone(22050, 1.0)
        val out = shorts(PcmResampler(22050, 16000, 1).convert(input, 0, input.size))
        assertTrue("got ${out.size}", abs(out.size - 16000) <= 1)
    }

    @Test fun `chunks join into the same audio as one piece`() {
        val input = tone(22050, 0.5)
        val whole = PcmResampler(22050, 16000, 1).convert(input, 0, input.size)
        val chunked = PcmResampler(22050, 16000, 1)
        val parts = java.io.ByteArrayOutputStream()
        var off = 0
        for (size in generateSequence(37) { it * 3 % 997 + 11 }) {
            if (off >= input.size) break
            val n = minOf(size, input.size - off)
            parts.write(chunked.convert(input, off, n))
            off += n
        }
        assertArrayEquals(shorts(whole), shorts(parts.toByteArray()))
    }

    @Test fun `stereo writes each sample twice`() {
        val input = floatArrayOf(0.25f, -0.25f)
        val out = shorts(PcmResampler(48000, 48000, 2).convert(input, 0, input.size))
        assertEquals(4, out.size)
        assertEquals(out[0], out[1])
        assertEquals(out[2], out[3])
    }

    @Test fun `loud samples are clipped, not wrapped`() {
        val out = shorts(PcmResampler(16000, 16000, 1).convert(floatArrayOf(1.7f, -2f), 0, 2))
        assertArrayEquals(shortArrayOf(32767, -32767), out)
    }

    @Test fun `upsampling interpolates between samples`() {
        val out = shorts(PcmResampler(8000, 16000, 1).convert(floatArrayOf(0f, 0.5f), 0, 2))
        assertArrayEquals(shortArrayOf(0, 8191, 16383), out)
    }
}
