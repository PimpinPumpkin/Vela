package app.vela.data

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import java.util.concurrent.ConcurrentHashMap

/**
 * Which player draws a live camera. Media3 ExoPlayer is the default: on the same streams it showed the first picture in
 * about 0.8 s against 1.9 s for the platform MediaPlayer at the same memory, and it reads what the platform player cannot
 * (HLS cut into fragmented MP4, error -1007, and an endless MP4). If ExoPlayer fails on a stream
 * the proxy served without a network or HTTP failure, the platform MediaPlayer gets one try and the host is remembered for
 * the session. Both read the same loopback [CameraStreamProxy] URL, so the headers and the redirects are the
 * same.
 */
internal object CameraPlayers {
    enum class Engine { PLATFORM, EXO }

    /** Hosts whose stream ExoPlayer failed on this session and the platform player then took: the next open goes straight there. */
    private val platformHosts = ConcurrentHashMap.newKeySet<String>()

    fun rememberPlatformHost(host: String) { platformHosts.add(host.lowercase()) }
    fun forgetAll() = platformHosts.clear()

    /** The player a stream starts on. */
    fun firstEngine(host: String): Engine = if (host.lowercase() in platformHosts) Engine.PLATFORM else Engine.EXO

    /**
     * Whether an ExoPlayer error is worth one try on the platform player: still on ExoPlayer, and the
     * proxy saw no network or HTTP failure (the platform player would meet the same one). What is wrong is then the
     * stream's format. The platform player never hands back to ExoPlayer, so a stream cannot bounce between them.
     */
    fun retryOnPlatform(current: Engine, proxyFailure: StreamFailure?): Boolean = current == Engine.EXO && proxyFailure == null

    /** True for a decoder that runs on the CPU (the platform's `OMX.google.*` / `c2.android.*` and `*.sw.*` names). */
    fun isSoftwareDecoder(name: String): Boolean {
        val n = name.lowercase()
        return n.startsWith("omx.google.") || n.startsWith("c2.android.") || n.contains(".sw.") || n.contains("software")
    }

    /** True for a player error that means the device's decoder refused the stream (too many instances, no resources): worth one try on a software decoder. */
    fun isDecoderError(code: Int): Boolean = code == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
        code == PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED || code == PlaybackException.ERROR_CODE_DECODING_FAILED ||
        code == PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES

    /**
     * One ExoPlayer for one camera: a small buffer (live cameras need seconds, not the 50 s default), muted by the caller.
     * Decoder fallback is on, so a decoder that fails to initialise hands over to the next one the device lists; with
     * [softwareOnly] only CPU decoders are offered (the retry after a hardware decoder refused another instance).
     */
    @kotlin.OptIn(UnstableApi::class)
    fun createExo(ctx: Context, softwareOnly: Boolean = false): ExoPlayer {
        val load = DefaultLoadControl.Builder()
            .setBufferDurationsMs(1_500, 8_000, 500, 1_000)
            .setPrioritizeTimeOverSizeThresholds(true)
            .setTargetBufferBytes(C.LENGTH_UNSET)
            .build()
        val selector = if (!softwareOnly) MediaCodecSelector.DEFAULT else MediaCodecSelector { mime, secure, tunneling ->
            val all = MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling)
            all.filter { it.softwareOnly || isSoftwareDecoder(it.name) }.ifEmpty { all }
        }
        val renderers = DefaultRenderersFactory(ctx.applicationContext).setEnableDecoderFallback(true).setMediaCodecSelector(selector)
        return ExoPlayer.Builder(ctx.applicationContext, renderers).setLoadControl(load).build()
    }
}

/**
 * When a failed player asks a `jsonurl` camera for its address again: once per address. An address that played for [freshAfterMs] and then
 * failed has run out, so it earns a new ask; one that never played, or failed at once, does not loop.
 */
internal class AskAgain(private val freshAfterMs: Long = 60_000L) {
    private var since: Long? = null
    private var spent = false

    fun started(nowMs: Long) { since = nowMs }

    /** A player error: true = ask for a new address, false = show the failure. */
    fun ask(nowMs: Long): Boolean {
        val played = since
        if (played != null && nowMs - played >= freshAfterMs) spent = false
        since = null
        if (spent) return false
        spent = true
        return true
    }
}
