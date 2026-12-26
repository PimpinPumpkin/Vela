package app.vela.core.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class WavPcmTest {
    private fun wav(rate: Int, channels: Int, samples: ShortArray, dataLen: Int? = null, format: Int = 1, bits: Int = 16, extra: ByteArray = ByteArray(0)): ByteArray {
        val data = samples.size * 2
        val b = ByteBuffer.allocate(44 + extra.size + data).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + extra.size + data).put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()).putInt(16).putShort(format.toShort()).putShort(channels.toShort())
            .putInt(rate).putInt(rate * channels * 2).putShort((channels * 2).toShort()).putShort(bits.toShort())
        b.put(extra)
        b.put("data".toByteArray()).putInt(dataLen ?: data)
        samples.forEach { b.putShort(it) }
        return b.array()
    }

    @Test fun `a mono file reads as its samples and rate`() {
        val (pcm, rate) = WavPcm.read(wav(22050, 1, shortArrayOf(0, 16384, -16384)))!!
        assertEquals(22050, rate)
        assertEquals(3, pcm.size)
        assertEquals(0.5f, pcm[1], 1e-4f)
        assertEquals(-0.5f, pcm[2], 1e-4f)
    }

    @Test fun `stereo is mixed down to mono`() {
        val (pcm, _) = WavPcm.read(wav(16000, 2, shortArrayOf(16384, 0, -16384, -16384)))!!
        assertEquals(2, pcm.size)
        assertEquals(0.25f, pcm[0], 1e-4f)
        assertEquals(-0.5f, pcm[1], 1e-4f)
    }

    @Test fun `a data length left unset reads to the end`() {
        val (pcm, _) = WavPcm.read(wav(24000, 1, ShortArray(100) { 1000 }, dataLen = 0))!!
        assertEquals(100, pcm.size)
    }

    @Test fun `a chunk before the audio is skipped`() {
        val list = "LIST".toByteArray() + byteArrayOf(4, 0, 0, 0) + "INFO".toByteArray()
        val (pcm, _) = WavPcm.read(wav(16000, 1, shortArrayOf(1, 2, 3), extra = list))!!
        assertEquals(3, pcm.size)
    }

    @Test fun `float or 8-bit audio is refused`() {
        assertNull(WavPcm.read(wav(16000, 1, ShortArray(8), format = 3, bits = 32)))
        assertNull(WavPcm.read(wav(16000, 1, ShortArray(8), bits = 8)))
        assertNull(WavPcm.read(ByteArray(10)))
    }
}
