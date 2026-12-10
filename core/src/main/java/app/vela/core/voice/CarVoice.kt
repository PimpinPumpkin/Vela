package app.vela.core.voice

/**
 * One spoken line on the car's directions channel, when the car app takes Vela's own voice
 * (SPEC 10.6, Voice through the car app). Write the line's audio as it should play, then [finish].
 * A [write] that answers false means the car app stopped taking it: the rest of the line plays on
 * the phone.
 */
interface GuidanceSink {
    /** Mono float samples at [rate], paced to play time. False when the car app stopped taking them. */
    fun write(samples: FloatArray, off: Int, n: Int, rate: Int): Boolean

    /** The line ended: pads it, waits until it has played, and closes it. */
    fun finish()

    /** Cuts the line off now. */
    fun abort()
}

/**
 * Where a spoken line goes when a car app takes Vela's voice. `:app` sets [open] while the car
 * screen is up and its host offers the hand-over (`car/CarVoiceHandoff`); every voice and chime
 * asks [sink] once per sound and plays on the phone when it answers null. One sound goes to the
 * car at a time: the car app cuts a sound off when the next arrives, so a chime and the line after
 * it would cut each other. [sink] waits for the sound before it, up to [WAIT_MS].
 */
object CarVoice {
    @Volatile var open: (() -> GuidanceSink?)? = null

    /** Whether the car app would take a sound now, without opening one; set with [open]. A voice
     *  that must prepare its audio differently for the car (the system voice renders to a file)
     *  asks this first. */
    @Volatile var takes: (() -> Boolean)? = null

    fun takesNow(): Boolean = runCatching { takes?.invoke() == true }.getOrDefault(false)

    /** The longest a sound waits for the one before it; past it, it plays on the phone. */
    const val WAIT_MS = 8_000L

    private val turn = java.util.concurrent.locks.ReentrantLock(true)

    fun sink(): GuidanceSink? {
        val opener = open ?: return null
        if (!runCatching { turn.tryLock(WAIT_MS, java.util.concurrent.TimeUnit.MILLISECONDS) }.getOrDefault(false)) return null
        val inner = runCatching { opener() }.getOrNull()
        if (inner == null) {
            turn.unlock()
            return null
        }
        return Held(inner)
    }

    /** The sink, with the turn handed on when the sound finishes, is cut off, or stops being taken. */
    private class Held(private val inner: GuidanceSink) : GuidanceSink {
        private var done = false

        override fun write(samples: FloatArray, off: Int, n: Int, rate: Int): Boolean {
            if (done) return false
            val ok = runCatching { inner.write(samples, off, n, rate) }.getOrDefault(false)
            if (!ok) end()
            return ok
        }

        override fun finish() {
            if (done) return
            runCatching { inner.finish() }
            end()
        }

        override fun abort() {
            if (done) return
            runCatching { inner.abort() }
            end()
        }

        private fun end() {
            done = true
            if (turn.isHeldByCurrentThread) turn.unlock()
        }
    }
}

/** A WAV file's audio as mono float samples and its rate: 16-bit PCM, mono or stereo. */
object WavPcm {
    fun read(bytes: ByteArray): Pair<FloatArray, Int>? {
        if (bytes.size < 44) return null
        if (String(bytes, 0, 4, Charsets.US_ASCII) != "RIFF" || String(bytes, 8, 4, Charsets.US_ASCII) != "WAVE") return null
        var format = 0
        var channels = 0
        var rate = 0
        var bits = 0
        var p = 12
        while (p + 8 <= bytes.size) {
            val id = String(bytes, p, 4, Charsets.US_ASCII)
            val len = le32(bytes, p + 4)
            val body = p + 8
            if (id == "fmt " && body + 16 <= bytes.size) {
                format = le16(bytes, body)
                channels = le16(bytes, body + 2)
                rate = le32(bytes, body + 4)
                bits = le16(bytes, body + 14)
            } else if (id == "data") {
                if ((format != 1 && format != 0xFFFE) || bits != 16 || channels !in 1..2 || rate <= 0) return null
                // An engine that streams its file may leave the length 0 or unset: read to the end.
                val end = if (len <= 0 || body + len > bytes.size) bytes.size else body + len
                val frames = (end - body) / (2 * channels)
                val out = FloatArray(frames) { i ->
                    var sum = 0
                    for (c in 0 until channels) {
                        val at = body + (i * channels + c) * 2
                        sum += ((bytes[at].toInt() and 0xFF) or (bytes[at + 1].toInt() shl 8)).toShort().toInt()
                    }
                    sum / (32768f * channels)
                }
                return out to rate
            }
            if (len < 0) return null
            p = body + len + (len and 1)
        }
        return null
    }

    private fun le16(b: ByteArray, at: Int) = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)
    private fun le32(b: ByteArray, at: Int) =
        (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8) or ((b[at + 2].toInt() and 0xFF) shl 16) or (b[at + 3].toInt() shl 24)
}

/**
 * Mono float audio to 16-bit little-endian PCM at another rate and channel count, a chunk at a
 * time. Linear interpolation, with the read position and the last sample carried from one chunk
 * to the next, so chunk joins add no clicks.
 */
class PcmResampler(private val from: Int, private val to: Int, private val channels: Int) {
    init {
        require(from > 0 && to > 0 && channels in 1..2)
    }

    private val step = from.toDouble() / to
    /** Where the next output sample sits, in input samples from the start of the next chunk. */
    private var at = 0.0
    private var last = 0f
    private var primed = false

    fun convert(samples: FloatArray, off: Int, n: Int): ByteArray {
        if (n <= 0) return ByteArray(0)
        val out = java.io.ByteArrayOutputStream(((n / step) + 2).toInt() * 2 * channels)
        if (!primed) {
            last = samples[off]
            primed = true
        }
        while (at <= n - 1) {
            val i = kotlin.math.floor(at).toInt()
            val frac = (at - i).toFloat()
            val a = if (i < 0) last else samples[off + i]
            val b = if (i + 1 <= n - 1) samples[off + i + 1] else a
            val v = (a + (b - a) * frac).coerceIn(-1f, 1f)
            val s = (v * Short.MAX_VALUE).toInt()
            repeat(channels) {
                out.write(s and 0xFF)
                out.write((s shr 8) and 0xFF)
            }
            at += step
        }
        at -= n
        last = samples[off + n - 1]
        return out.toByteArray()
    }
}
