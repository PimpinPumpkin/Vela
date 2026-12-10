package app.vela.car

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import app.seb3thehacker.gearslip.api.IMapVoice
import app.vela.core.voice.CarVoice
import app.vela.core.voice.GuidanceSink
import app.vela.core.voice.PcmResampler
import java.io.IOException

/**
 * Vela's own voice on the car's directions channel, through a car app that takes it (Gearslip's
 * `MAP_VOICE` service, SPEC 10.6). Such an app cannot record another app's navigation audio, so
 * without this it speaks the turns itself with the phone's text-to-speech, on its own timing.
 *
 * While the car screen is up and its host offers the service, each spoken line asks [CarVoice]
 * for a sink, and the line's audio goes down a pipe to the car app instead of the phone's speaker.
 * The first claim also quiets the car app's own spoken turns for the connection, so Vela's mute
 * and "Alerts only" hold in the car. Dial `carVoiceHandoff` (11.5) turns it off.
 */
object CarVoiceHandoff {
    const val ACTION = "app.seb3thehacker.gearslip.action.MAP_VOICE"
    private const val TAG = "VelaCar"

    /** How far ahead of play time the audio is written, as the car app asks. */
    private const val LEAD_MS = 100L
    /** Silence after each line, so the car does not clip the last word. */
    private const val TAIL_MS = 200

    @Volatile private var api: IMapVoice? = null
    private var connection: ServiceConnection? = null
    private var bound: Context? = null

    fun on(): Boolean = app.vela.ui.AppTune.value("carVoiceHandoff", 1.0) >= 0.5

    /** The car screen came up under [hostPackage]: bind its voice service when it has one. */
    @Synchronized fun attach(context: Context, hostPackage: String?) {
        detach()
        if (hostPackage == null || !on()) return
        val app = context.applicationContext
        val ask = Intent(ACTION).setPackage(hostPackage)
        val service = runCatching { app.packageManager.queryIntentServices(ask, 0) }.getOrNull()
            ?.firstOrNull()?.serviceInfo
        if (service == null) {
            Log.i(TAG, "voice: the car app takes no map voice, Vela speaks on the phone")
            return
        }
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                api = IMapVoice.Stub.asInterface(binder)
                Log.i(TAG, "voice: the car app takes Vela's voice")
                Thread { claim() }.start()
            }

            override fun onServiceDisconnected(name: ComponentName) {
                api = null
            }
        }
        val bindOk = runCatching {
            app.bindService(Intent(ACTION).setComponent(ComponentName(service.packageName, service.name)), conn, Context.BIND_AUTO_CREATE)
        }.getOrDefault(false)
        if (!bindOk) {
            Log.w(TAG, "voice: could not bind the car app's voice service")
            runCatching { app.unbindService(conn) }
            return
        }
        connection = conn
        bound = app
        CarVoice.open = ::open
        CarVoice.takes = { claim() != null }
    }

    /** The car screen went away: lines play on the phone again. */
    @Synchronized fun detach() {
        CarVoice.open = null
        CarVoice.takes = null
        api = null
        val conn = connection ?: return
        connection = null
        runCatching { bound?.unbindService(conn) }
        bound = null
    }

    /**
     * Tells the car app that Vela speaks for itself, so its own spoken turns stay quiet; at
     * connect and at each drive's start, before a line has been spoken. Returns the directions
     * channel's {rate, channels}, or null when the car app cannot take the voice now.
     */
    fun claim(): IntArray? {
        if (!on()) return null
        val voice = api ?: return null
        return runCatching { voice.claim() }.getOrNull()
            ?.takeIf { it.size >= 2 && it[0] in 8_000..48_000 && it[1] in 1..2 }
    }

    /** A sink for one line, or null to play it on the phone. */
    private fun open(): GuidanceSink? {
        val voice = api ?: return null
        val format = claim() ?: return null
        val pipe = runCatching { ParcelFileDescriptor.createPipe() }.getOrNull() ?: return null
        val taken = runCatching { voice.speak(pipe[0]) }.getOrDefault(false)
        runCatching { pipe[0].close() }
        if (!taken) {
            runCatching { pipe[1].close() }
            Log.i(TAG, "voice: the car app refused a line, it plays on the phone")
            return null
        }
        return PipeSink(pipe[1], format[0], format[1])
    }

    /** One line down the pipe as 16-bit PCM in the car's format, written [LEAD_MS] ahead of play. */
    private class PipeSink(fd: ParcelFileDescriptor, private val rate: Int, private val channels: Int) : GuidanceSink {
        private val out = ParcelFileDescriptor.AutoCloseOutputStream(fd)
        private var resampler: PcmResampler? = null
        private var from = 0
        private var began = 0L
        private var sentMs = 0.0
        private var closed = false

        override fun write(samples: FloatArray, off: Int, n: Int, rate: Int): Boolean {
            if (closed) return false
            if (resampler == null || from != rate) {
                resampler = PcmResampler(rate, this.rate, channels)
                from = rate
            }
            if (began == 0L) began = SystemClock.elapsedRealtime()
            val piece = (rate / 50).coerceAtLeast(1)
            var at = off
            val end = off + n
            while (at < end) {
                val m = minOf(piece, end - at)
                try {
                    out.write(resampler!!.convert(samples, at, m))
                } catch (e: IOException) {
                    Log.w(TAG, "voice: the car app stopped taking the line (${e.message})")
                    abort()
                    return false
                }
                sentMs += m * 1000.0 / rate
                at += m
                val ahead = sentMs - (SystemClock.elapsedRealtime() - began)
                if (ahead > LEAD_MS) Thread.sleep((ahead - LEAD_MS).toLong())
            }
            return true
        }

        override fun finish() {
            if (closed) return
            if (from > 0) write(FloatArray(from * TAIL_MS / 1000), 0, from * TAIL_MS / 1000, from)
            // Return when the car has the last of it to play, as a phone track's drain does.
            val ahead = sentMs - (SystemClock.elapsedRealtime() - began)
            if (!closed && ahead > 0) Thread.sleep(ahead.toLong())
            abort()
        }

        override fun abort() {
            if (closed) return
            closed = true
            runCatching { out.close() }
        }
    }
}
