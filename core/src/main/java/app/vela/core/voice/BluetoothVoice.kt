package app.vela.core.voice

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack

/**
 * "Play voice over Bluetooth" (Settings > Voice, issue #1220), Google Maps' switch of the same
 * name. On by default: guidance plays where Android sends navigation audio, a Bluetooth car or
 * headset included. Off, while a Bluetooth output is connected, every spoken line and chime is
 * steered to the phone's own output with `AudioTrack.setPreferredDevice` ([phoneOutput]): wired
 * headphones when they are plugged in, else the built-in speaker. A call is left alone, and so is
 * a drive on Vela's car screen, whose voice belongs to the car.
 *
 * The switch and the car screen are mirrored from `:app`, which `:core` never reaches into.
 */
object BluetoothVoice {
    /** The Settings switch, mirrored from `:app`. */
    @Volatile var on = true

    /** Vela's car screen is up (`CarBridge.live`), mirrored from `:app`. */
    @Volatile var carUp = false

    /** A device-only test hook from `:app` (adb dial `voiceFakeBluetooth`): counts a Bluetooth
     *  output as connected, so the steering can be tried on a phone with none. */
    @Volatile var fakeBluetooth: () -> Boolean = { false }

    /** Bluetooth outputs: classic audio and hands-free, LE audio, hearing aids. */
    @SuppressLint("InlinedApi")
    val BLUETOOTH: Set<Int> = setOf(
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_HEARING_AID,
        AudioDeviceInfo.TYPE_BLE_HEADSET,
        AudioDeviceInfo.TYPE_BLE_SPEAKER,
        AudioDeviceInfo.TYPE_BLE_BROADCAST,
    )

    /** The phone's wired outputs, in the order one is taken over the speaker. */
    val WIRED: List<Int> = listOf(
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_USB_DEVICE,
        AudioDeviceInfo.TYPE_LINE_ANALOG,
        AudioDeviceInfo.TYPE_LINE_DIGITAL,
    )

    /**
     * The output type guidance is steered to, or null to leave it where Android sends it: with the
     * switch [on], with the car screen up, in a call (audio [mode] `MODE_IN_CALL` or
     * `MODE_IN_COMMUNICATION`), with no Bluetooth output among [outputs], or on a device with
     * neither a wired output nor a speaker.
     */
    fun phoneOutput(on: Boolean, carUp: Boolean, mode: Int, outputs: Collection<Int>): Int? {
        if (on || carUp) return null
        if (mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION) return null
        if (outputs.none { it in BLUETOOTH }) return null
        return WIRED.firstOrNull { it in outputs }
            ?: AudioDeviceInfo.TYPE_BUILTIN_SPEAKER.takeIf { it in outputs }
    }

    @Volatile private var lastType: Int? = null

    /** The device a sound starting now is steered to, or null. With the switch on it asks Android
     *  nothing. Logs each change of choice. */
    fun device(context: Context): AudioDeviceInfo? {
        if (on || carUp) return null
        val am = context.getSystemService(AudioManager::class.java) ?: return null
        val outs = runCatching { am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList() }.getOrNull() ?: return null
        val types = outs.map { it.type }.toMutableSet()
        if (runCatching { fakeBluetooth() }.getOrDefault(false)) types += AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
        val mode = runCatching { am.mode }.getOrDefault(AudioManager.MODE_NORMAL)
        val type = phoneOutput(on, carUp, mode, types)
        if (type != lastType) {
            lastType = type
            runCatching {
                android.util.Log.i("VelaSpeak", if (type == null) "voice output: as Android routes it" else "voice output: kept off Bluetooth, device type $type")
            }
        }
        return type?.let { t -> outs.firstOrNull { it.type == t } }
    }

    /** Points [track] at [device] (null hands it back to Android) when that differs from
     *  [applied], the id set on it before (0 for none). Returns the id now set. */
    fun steer(track: AudioTrack, device: AudioDeviceInfo?, applied: Int): Int {
        val id = device?.id ?: 0
        if (id == applied) return applied
        return if (runCatching { track.setPreferredDevice(device) }.getOrDefault(false)) id else applied
    }
}

/**
 * A system voice's rendered line on the phone's own output ([BluetoothVoice]), played the way the
 * car app's sink plays one in the car: [SpeechLeadIn.MS] of silence, then the line as it is
 * written, drained before the track closes.
 */
internal class SpeakerSink private constructor(private val track: AudioTrack, private val rate: Int) : GuidanceSink {
    private var written = 0L

    override fun write(samples: FloatArray, off: Int, n: Int, rate: Int): Boolean {
        if (rate != this.rate) return false
        val w = runCatching { track.write(samples, off, n, AudioTrack.WRITE_BLOCKING) }.getOrDefault(-1)
        if (w < 0) return false
        written += w
        return true
    }

    override fun finish() {
        // The last write returns with up to a buffer (1 s) still to play.
        val deadline = android.os.SystemClock.elapsedRealtime() + 2000L
        while (runCatching { track.playbackHeadPosition.toLong() }.getOrDefault(written) < written &&
            android.os.SystemClock.elapsedRealtime() < deadline
        ) {
            Thread.sleep(30)
        }
        runCatching { track.stop() }
        runCatching { track.release() }
    }

    override fun abort() {
        runCatching { track.pause(); track.flush() }
        runCatching { track.release() }
    }

    companion object {
        /** A sink at [rate] steered to [device] (null: where Android sends navigation audio), or
         *  null when the track cannot be made. */
        fun open(rate: Int, device: AudioDeviceInfo?): SpeakerSink? = runCatching {
            val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
            val t = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .setSampleRate(rate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(maxOf(min, rate * 4))
                .build()
            if (device != null) runCatching { t.setPreferredDevice(device) }
            t.play()
            SpeakerSink(t, rate).also { sink ->
                val lead = FloatArray((rate * SpeechLeadIn.MS / 1000).toInt())
                sink.write(lead, 0, lead.size, rate)
            }
        }.getOrNull()
    }
}
