package app.vela.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import app.vela.core.voice.CarVoice
import app.vela.core.voice.NeuralSynth
import app.vela.core.voice.SpeechLeadIn
import app.vela.core.voice.VelaVoicevox
import app.vela.core.voice.WavPcm
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.concurrent.Executors
import java.util.zip.ZipFile
import javax.inject.Inject
import javax.inject.Singleton
import jp.hiroshiba.voicevoxcore.blocking.Onnxruntime
import jp.hiroshiba.voicevoxcore.blocking.OpenJtalk
import jp.hiroshiba.voicevoxcore.blocking.Synthesizer
import jp.hiroshiba.voicevoxcore.blocking.VoiceModelFile

/**
 * ボイボナビ's voice: VOICEVOX （ナースロボ_タイプＴ, style ids 47-50) via voicevox_core
 * 0.17.1's Java API, in-process. Same skeleton as [PiperSynth], simplified: one worker
 * renders (spoken lines and lines prepared ahead), one thread plays ([sayer]), a generation
 * counter for interrupts, and [onDone] fired exactly once per [speak] from the player's
 * `finally` — including lines aborted before they ever sounded.
 *
 * The model (11.vvm) and Open JTalk dictionary ship as APK assets (CI-placed, not in git;
 * see [VelaVoicevox]) and are extracted to `filesDir/voicevox/` on first load, because the
 * native side opens them by path. The ONNX Runtime library is likewise opened by path:
 * from `nativeLibraryDir` when the installer extracted it, else unpacked from the APK.
 *
 * Guidance text passes through [NurseSerifu] first (character phrasing + information
 * lines), is split at 。/、, and each fragment is synthesized with the user's
 * 話速/音高/抑揚/音量 (the `voicevox_*` prefs) as an AudioQuery, with a short silence
 * spliced between fragments so playback can start on the first one.
 */
@Singleton
class VoicevoxSynth @Inject constructor(
    @ApplicationContext private val context: Context,
) : NeuralSynth {

    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "voicevox-tts").apply { isDaemon = true }
    }
    private val sayer = Executors.newSingleThreadExecutor { r ->
        Thread({ runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO) }; r.run() }, "voicevox-say")
            .apply { isDaemon = true }
    }

    @Volatile private var synthesizer: Synthesizer? = null
    @Volatile private var loadedModelId: java.util.UUID? = null
    @Volatile private var track: AudioTrack? = null
    @Volatile private var loadFailed = false
    @Volatile private var generation = 0

    init {
        // The model + dictionary are the app's largest native holding; drop them only when the
        // device is about to start killing things (same trigger as PiperSynth). release() posts
        // to the worker, so it is serialized against an in-flight synthesis.
        app.vela.ui.MemoryPressure.register { level ->
            if (app.vela.ui.MemoryPressure.isCritical(level)) release()
        }
    }

    override val ready: Boolean get() = synthesizer != null

    /** VOICEVOX speaks Japanese only; VoiceGuide routes other languages to the system TTS. */
    override val voiceLanguage: String get() = "ja"

    override fun voiceFor(lang: String): Boolean = lang == "ja"

    // ---- settings (vela_settings, written by the settings UI; see VelaVoicevox) ----

    private data class Settings(
        val styleId: Int,
        val speed: Float,
        val pitch: Float,
        val intonation: Float,
        val volumeScale: Float, // voicevox_volume x the guidance volume (voice_volume)
        val serif: Boolean,
        val infoFreq: Int,
    ) {
        /** What the rendered audio depends on; prepared lines are keyed by this + the text. */
        fun fingerprint(): String = "$styleId|$speed|$pitch|$intonation|$volumeScale"
    }

    private fun readSettings(): Settings {
        val prefs = context.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
        val style = prefs.getInt(VelaVoicevox.PREF_STYLE, VelaVoicevox.DEFAULT_STYLE_ID)
        val volume = prefs.getFloat(VelaVoicevox.PREF_VOLUME, 1.0f).coerceIn(0f, 2f)
        val guidanceVolume = prefs.getFloat("voice_volume", 1.0f).coerceIn(0.2f, 3.0f)
        return Settings(
            styleId = if (style in VelaVoicevox.STYLE_IDS) style else VelaVoicevox.DEFAULT_STYLE_ID,
            speed = prefs.getFloat(VelaVoicevox.PREF_SPEED, 1.0f).coerceIn(0.5f, 2.0f),
            pitch = prefs.getFloat(VelaVoicevox.PREF_PITCH, 0.0f).coerceIn(-0.15f, 0.15f),
            intonation = prefs.getFloat(VelaVoicevox.PREF_INTONATION, 1.0f).coerceIn(0f, 2f),
            volumeScale = (volume * guidanceVolume).coerceIn(0f, 2f),
            serif = prefs.getBoolean(VelaVoicevox.PREF_SERIF, true),
            infoFreq = prefs.getInt(VelaVoicevox.PREF_INFO_FREQ, 2).coerceIn(0, 3),
        )
    }

    // ---- information-line state （起動挨拶 / 休憩提案） ----

    @Volatile private var lastGreetingAt = 0L
    @Volatile private var speakingSince = 0L
    @Volatile private var lastSpokeAt = 0L
    @Volatile private var lastRestAt = 0L

    /** The spoken form of [text], consuming the one-shot information triggers when [forSpeak]. */
    private fun spokenText(text: String, settings: Settings, forSpeak: Boolean): String {
        val now = android.os.SystemClock.elapsedRealtime()
        var greetingDue = false
        var restDue = false
        if (forSpeak) {
            if (lastSpokeAt == 0L || now - lastSpokeAt > DRIVE_GAP_MS) speakingSince = now
            lastSpokeAt = now
            greetingDue = text.startsWith("ナビを開始します") &&
                (lastGreetingAt == 0L || now - lastGreetingAt > GREETING_INTERVAL_MS)
            if (greetingDue && settings.serif && settings.infoFreq >= 2) lastGreetingAt = now
            restDue = settings.serif && settings.infoFreq >= 3 &&
                now - speakingSince > REST_INTERVAL_MS &&
                (lastRestAt == 0L || now - lastRestAt > REST_INTERVAL_MS) &&
                NurseSerifu.restFits(text)
            if (restDue) lastRestAt = now
        }
        val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        return NurseSerifu.transform(text, settings.serif, settings.infoFreq, hour, greetingDue, restDue)
    }

    // ---- loading ----

    override fun warmUp() {
        if (loadFailed || synthesizer != null || !VelaVoicevox.isReady(context)) return
        // Background priority while warming (asset extraction + model load); a prompt queued
        // behind it raises the worker back ([speak] calls [boostBackground]).
        worker.execute {
            backgroundTid = android.os.Process.myTid()
            runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
            try { ensureLoaded() } finally {
                backgroundTid = 0
                runCatching { android.os.Process.setThreadPriority(SPEAK_PRIORITY) }
            }
        }
    }

    @Volatile private var backgroundTid = 0

    private fun boostBackground(urgent: Boolean = false) {
        val tid = backgroundTid
        if (tid != 0) {
            runCatching {
                android.os.Process.setThreadPriority(
                    tid,
                    if (urgent) android.os.Process.THREAD_PRIORITY_DEFAULT else SPEAK_PRIORITY,
                )
            }
        }
    }

    /** Loads the engine on [worker] (the only thread that touches it). Null when this build
     *  carries no VOICEVOX assets or the load failed; the failure sticks until [release] so a
     *  broken install does not retry the extraction on every prompt. */
    private fun ensureLoaded(): Synthesizer? {
        synthesizer?.let { return it }
        if (loadFailed) return null
        if (!VelaVoicevox.isReady(context)) {
            Log.w(TAG, "VOICEVOX assets not bundled in this build")
            loadFailed = true
            return null
        }
        val t0 = android.os.SystemClock.elapsedRealtime()
        return try {
            val base = File(context.filesDir, "voicevox")
            extractAssetsIfNeeded(base)
            val ortPath = resolveOrtPath(base)
            val ort = Onnxruntime.loadOnce().filename(ortPath).perform()
            val openJtalk = OpenJtalk(File(base, "dict").absolutePath)
            val synth = Synthesizer.builder(ort, openJtalk).cpuNumThreads(SYNTH_THREADS).build()
            val model = VoiceModelFile(File(base, "11.vvm").absolutePath)
            try {
                synth.loadVoiceModel(model).perform()
                loadedModelId = model.id
            } finally {
                runCatching { model.close() }
            }
            synthesizer = synth
            Log.i(TAG, "loaded 11.vvm in ${android.os.SystemClock.elapsedRealtime() - t0} ms")
            synth
        } catch (t: Throwable) {
            Log.e(TAG, "VOICEVOX load failed: ${t.message}", t)
            loadFailed = true
            null
        }
    }

    /** Copies the voicevox assets (11.vvm + dict) to [base] once (the native side needs real
     *  paths). The marker is written last, so an interrupted extraction simply re-runs. */
    private fun extractAssetsIfNeeded(base: File) {
        val marker = File(base, ".assets-v1")
        if (marker.exists() && File(base, "11.vvm").exists() && File(base, "dict/sys.dic").exists()) return
        val t0 = android.os.SystemClock.elapsedRealtime()
        val assets = context.assets
        val dictDir = File(base, "dict").apply { mkdirs() }
        for (name in assets.list(VelaVoicevox.DICT_ASSET_DIR).orEmpty()) {
            assets.open("${VelaVoicevox.DICT_ASSET_DIR}/$name").use { input ->
                File(dictDir, name).outputStream().use { input.copyTo(it) }
            }
        }
        assets.open(VelaVoicevox.MODEL_ASSET).use { input ->
            File(base, "11.vvm").outputStream().use { input.copyTo(it) }
        }
        marker.writeText("1")
        Log.i(TAG, "extracted VOICEVOX assets in ${android.os.SystemClock.elapsedRealtime() - t0} ms")
    }

    /** libvoicevox_onnxruntime.so by path: the installer's extracted copy when there is one,
     *  else unpacked from the APK (installs that load .so straight from the APK leave
     *  nativeLibraryDir empty, and voicevox_core dlopens this library by filename). */
    private fun resolveOrtPath(base: File): String {
        val inLibDir = File(context.applicationInfo.nativeLibraryDir, ORT_LIB)
        if (inLibDir.exists()) return inLibDir.absolutePath
        val dest = File(base, ORT_LIB)
        ZipFile(context.applicationInfo.sourceDir).use { zip ->
            val entry = android.os.Build.SUPPORTED_ABIS.firstNotNullOfOrNull { abi ->
                zip.getEntry("lib/$abi/$ORT_LIB")
            } ?: throw IllegalStateException("$ORT_LIB not in APK")
            if (!dest.exists() || dest.length() != entry.size) {
                val tmp = File(base, "$ORT_LIB.tmp")
                zip.getInputStream(entry).use { input -> tmp.outputStream().use { input.copyTo(it) } }
                check(tmp.renameTo(dest)) { "could not unpack $ORT_LIB" }
            }
        }
        return dest.absolutePath
    }

    // ---- speaking ----

    /** One line asked to be spoken: rendered fragment by fragment into [queue] on [worker]
     *  (or taken whole from the prepared cache) and played by [sayLine] on [sayer]. */
    private inner class Line(val gen: Int) {
        val queue = java.util.concurrent.LinkedBlockingQueue<FloatArray>()
        val canStart = java.util.concurrent.CountDownLatch(1)
        @Volatile var sampleRate = SAMPLE_RATE
        @Volatile var made = 0
        @Volatile var ready: Pair<FloatArray, Int>? = null
        fun aborted() = gen != generation
        fun feed(chunk: FloatArray, rate: Int) {
            if (chunk.isEmpty()) return
            if (made == 0) sampleRate = rate
            made += chunk.size
            queue.put(chunk)
        }
        fun start() = canStart.countDown()
        fun end() {
            queue.put(END)
            canStart.countDown()
        }
    }

    @Volatile private var speaksAsked = 0
    @Volatile private var lastSpeakText: String? = null
    @Volatile private var prepareRound = 0

    override fun speak(text: String, interrupt: Boolean, onDone: () -> Unit) {
        lastSpeakText = text
        speaksAsked++
        boostBackground(interrupt)
        val settings = readSettings()
        val spoken = spokenText(text, settings, forSpeak = true)
        val myGen = if (interrupt) ++generation else generation
        val line = Line(myGen)
        line.ready = synchronized(prepared) { prepared[cacheKey(spoken, settings)] }
        if (line.ready == null) worker.execute { renderLine(line, spoken, settings) }
        // Always enqueued, even when already aborted: sayLine's finally is the one onDone.
        sayer.execute { sayLine(line, onDone) }
    }

    private fun renderLine(line: Line, spoken: String, settings: Settings) {
        try {
            if (line.aborted()) return
            val synth = ensureLoaded() ?: return
            runCatching { android.os.Process.setThreadPriority(SPEAK_PRIORITY) }
            var first = true
            for ((frag, gapAfter) in NurseSerifu.splitFragments(spoken)) {
                if (line.aborted()) return
                val (pcm, rate) = renderFragment(synth, frag, settings) ?: continue
                line.feed(pcm, rate)
                if (first) {
                    line.start() // playback begins on the first fragment; the rest renders behind it
                    first = false
                }
                if (gapAfter > 0f) line.feed(FloatArray(gapFrames(rate, gapAfter, settings.speed)), rate)
            }
        } catch (t: Throwable) {
            Log.e(TAG, "render failed: ${t.message}", t)
        } finally {
            line.end()
        }
    }

    /** One fragment's audio: AudioQuery with the user's 話速/音高/抑揚/音量 applied, then
     *  synthesis. Null (logged) when the fragment cannot be rendered — the rest of the line
     *  still plays rather than the whole prompt going silent. */
    private fun renderFragment(synth: Synthesizer, frag: String, settings: Settings): Pair<FloatArray, Int>? =
        try {
            val query = synth.createAudioQuery(frag, settings.styleId)
            query.speedScale = settings.speed.toDouble()
            query.pitchScale = settings.pitch.toDouble()
            query.intonationScale = settings.intonation.toDouble()
            query.volumeScale = settings.volumeScale.toDouble()
            query.prePhonemeLength = 0.05
            query.postPhonemeLength = 0.05
            query.outputSamplingRate = SAMPLE_RATE
            query.outputStereo = false
            WavPcm.read(synth.synthesis(query, settings.styleId).perform())
        } catch (t: Throwable) {
            Log.w(TAG, "fragment render failed (${frag.length} chars): ${t.message}")
            null
        }

    private fun gapFrames(sampleRate: Int, gapSec: Float, speed: Float): Int =
        (sampleRate * gapSec / speed.coerceAtLeast(0.1f)).toInt()

    /** Plays [line] once the line before it is done, on [sayer]. [onDone] fires exactly once,
     *  whatever happened — played, aborted, or never rendered. */
    private fun sayLine(line: Line, onDone: () -> Unit) {
        try {
            line.ready?.let { (audio, rate) ->
                line.feed(audio, rate)
                line.end()
            }
            while (!line.aborted() && !line.canStart.await(30, java.util.concurrent.TimeUnit.MILLISECONDS)) Unit
            if (line.aborted() || line.made == 0) return
            val rate = line.sampleRate
            // A car app that takes Vela's voice plays the line on the car's directions channel
            // (CarVoiceHandoff); what it stops taking plays here. Same contract as PiperSynth.
            val sink = CarVoice.sink()
            val left = if (sink != null) playTo(sink, rate, line.queue) { line.aborted() } else NONE
            if (left == null) {
                if (!line.aborted()) Thread.sleep(INTER_PROMPT_GAP_MS)
            } else {
                val at = ensureTrack(rate)
                val written = play(at, rate, line.queue, left) { line.aborted() }
                // Drain before finishing, so the next line's pause+flush cannot chop the tail.
                val deadline = android.os.SystemClock.elapsedRealtime() + 2000L
                while (!line.aborted() &&
                    runCatching { at.playbackHeadPosition.toLong() }.getOrDefault(written) < written &&
                    android.os.SystemClock.elapsedRealtime() < deadline
                ) {
                    Thread.sleep(30)
                }
                if (!line.aborted()) Thread.sleep(INTER_PROMPT_GAP_MS)
                if (!line.aborted()) runCatching { at.pause() }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "speak failed: ${t.message}", t)
        } finally {
            onDone()
        }
    }

    /** Plays queued audio until [END], on [sayer]; returns frames written. Writes in ~200 ms
     *  pieces with an abort check between them; silence while the next fragment renders, so
     *  the stream never underruns. Mirrors PiperSynth.play. */
    private fun play(
        at: AudioTrack,
        sampleRate: Int,
        queue: java.util.concurrent.BlockingQueue<FloatArray>,
        first: FloatArray,
        aborted: () -> Boolean,
    ): Long {
        runCatching { at.pause(); at.flush(); at.play() }
        val writeChunk = sampleRate / 5
        val silence = FloatArray(sampleRate * STARVE_MS / 1000)
        var written = 0L
        // Lead-in silence while a standby output (Bluetooth head unit above all) wakes.
        val lead = FloatArray((sampleRate * SpeechLeadIn.ms(context) / 1000).toInt())
        at.write(lead, 0, lead.size, AudioTrack.WRITE_BLOCKING); written += lead.size
        if (first.isNotEmpty()) { at.write(first, 0, first.size, AudioTrack.WRITE_BLOCKING); written += first.size }
        while (true) {
            if (aborted()) { runCatching { at.pause(); at.flush() }; return written }
            val chunk = queue.poll(STARVE_MS.toLong(), java.util.concurrent.TimeUnit.MILLISECONDS)
            if (chunk === END) return written
            if (chunk == null) {
                at.write(silence, 0, silence.size, AudioTrack.WRITE_BLOCKING); written += silence.size
                continue
            }
            var off = 0
            while (off < chunk.size) {
                if (aborted()) { runCatching { at.pause(); at.flush() }; return written }
                val n = minOf(writeChunk, chunk.size - off)
                at.write(chunk, off, n, AudioTrack.WRITE_BLOCKING)
                off += n; written += n
            }
        }
    }

    /** [play] through the car app; null when the line is done there or cut off, otherwise the
     *  audio it stopped taking, for [play] to continue with. Mirrors PiperSynth.playTo. */
    private fun playTo(
        sink: app.vela.core.voice.GuidanceSink,
        sampleRate: Int,
        queue: java.util.concurrent.BlockingQueue<FloatArray>,
        aborted: () -> Boolean,
    ): FloatArray? {
        val writeChunk = sampleRate / 5
        val silence = FloatArray(sampleRate * STARVE_MS / 1000)
        while (true) {
            if (aborted()) { sink.abort(); return null }
            val chunk = queue.poll(STARVE_MS.toLong(), java.util.concurrent.TimeUnit.MILLISECONDS)
            if (chunk === END) { sink.finish(); return null }
            if (chunk == null) {
                if (!sink.write(silence, 0, silence.size, sampleRate)) return EMPTY_LEFT
                continue
            }
            var off = 0
            while (off < chunk.size) {
                if (aborted()) { sink.abort(); return null }
                val n = minOf(writeChunk, chunk.size - off)
                if (!sink.write(chunk, off, n, sampleRate)) return chunk.copyOfRange(off, chunk.size)
                off += n
            }
        }
    }

    private val END = FloatArray(0)
    private val NONE = FloatArray(0)
    private val EMPTY_LEFT = FloatArray(0)

    private fun ensureTrack(sampleRate: Int): AudioTrack {
        track?.let {
            if (it.sampleRate == sampleRate) return it
            it.release(); track = null
        }
        val min = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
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
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(maxOf(min, sampleRate * 4))
            .build()
        track = t
        return t
    }

    // ---- prepare-ahead cache ----

    /** Whole rendered lines by settings fingerprint + spoken text, least recently used first. */
    private val prepared = LinkedHashMap<String, Pair<FloatArray, Int>>(16, 0.75f, true)

    private fun cacheKey(spoken: String, settings: Settings): String = "${settings.fingerprint()}|$spoken"

    override fun prepare(text: String, onDone: () -> Unit) = enqueuePrepare(text, prepareRound, onDone)

    override fun prepareAll(texts: List<String>, keep: List<String>) {
        val round = ++prepareRound
        (texts + keep).forEach { enqueuePrepare(it, round) {} }
    }

    private fun enqueuePrepare(text: String, round: Int, onDone: () -> Unit) {
        val asked = speaksAsked
        // A line asked to be spoken since ends this one, unless it is this very line.
        fun overtaken() = (asked != speaksAsked && lastSpeakText != text) || round != prepareRound
        worker.execute {
            try {
                if (overtaken()) return@execute
                val settings = readSettings()
                val spoken = spokenText(text, settings, forSpeak = false)
                val key = cacheKey(spoken, settings)
                if (synchronized(prepared) { prepared.containsKey(key) }) return@execute
                backgroundTid = android.os.Process.myTid()
                runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
                try {
                    if (overtaken()) return@execute
                    val synth = ensureLoaded() ?: return@execute
                    val chunks = ArrayList<FloatArray>()
                    var rate = SAMPLE_RATE
                    for ((frag, gapAfter) in NurseSerifu.splitFragments(spoken)) {
                        if (overtaken()) return@execute
                        val (pcm, r) = renderFragment(synth, frag, settings) ?: continue
                        rate = r
                        chunks.add(pcm)
                        if (gapAfter > 0f) chunks.add(FloatArray(gapFrames(rate, gapAfter, settings.speed)))
                    }
                    if (chunks.isEmpty()) return@execute
                    val audio = FloatArray(chunks.sumOf { it.size })
                    var pos = 0
                    for (c in chunks) { c.copyInto(audio, pos); pos += c.size }
                    synchronized(prepared) {
                        prepared[key] = audio to rate
                        var total = prepared.values.sumOf { it.first.size }
                        val it = prepared.entries.iterator()
                        while (total > PREPARED_BUDGET_SAMPLES && it.hasNext()) {
                            val e = it.next()
                            if (e.key == key) continue
                            total -= e.value.first.size
                            it.remove()
                        }
                    }
                } finally {
                    backgroundTid = 0
                    runCatching { android.os.Process.setThreadPriority(SPEAK_PRIORITY) }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "prepare failed: ${t.message}")
            } finally {
                onDone()
            }
        }
    }

    override fun stop() {
        generation++
        sayer.execute { runCatching { track?.pause(); track?.flush() } }
    }

    override fun release() {
        generation++
        sayer.execute { runCatching { track?.release() }; track = null }
        worker.execute {
            val synth = synthesizer
            synthesizer = null
            loadFailed = false
            synchronized(prepared) { prepared.clear() }
            // Synthesizer/OpenJtalk expose no close() in the 0.17.1 Java API; unloading the
            // model frees its weights, and dropping the references is the rest of it.
            runCatching { loadedModelId?.let { synth?.unloadVoiceModel(it) } }
            loadedModelId = null
        }
    }

    private companion object {
        const val TAG = "VoicevoxSynth"
        const val ORT_LIB = "libvoicevox_onnxruntime.so"
        const val SAMPLE_RATE = 24000 // VOICEVOX's native rate
        const val SYNTH_THREADS = 4 // as in the on-device prototype
        const val SPEAK_PRIORITY = android.os.Process.THREAD_PRIORITY_DEFAULT + 8
        const val INTER_PROMPT_GAP_MS = 350L
        const val STARVE_MS = 60
        /** Prepared audio kept: about 90 s at 24 kHz (~8.6 MB of float PCM). */
        const val PREPARED_BUDGET_SAMPLES = 90 * SAMPLE_RATE
        const val GREETING_INTERVAL_MS = 3 * 60 * 60 * 1000L
        const val DRIVE_GAP_MS = 10 * 60 * 1000L
        const val REST_INTERVAL_MS = 45 * 60 * 1000L
    }
}

/**
 * セリフ化: standard Japanese guidance (JaNavStrings' です/ます register) rephrased in
 * ナースロボ_タイプＴ's voice — polite, gentle, a little caring (character bible:
 * 一人称「私」、二人称「あなた」、丁寧語基調、体調を気遣う案内； no medical claims, just
 * general kindness like suggesting a rest). Pure text in/out so it is unit-tested.
 *
 * [infoFreq] gates the information lines: 0=なし (phrasing only), 1=少なめ (arrival and
 * reroute one-liners), 2=標準 (+ start greeting, congestion), 3=多め (+ rest suggestions
 * and the longer greeting/arrival). With [serif] off the text is only normalized for the
 * synthesizer (spacing around numbers, stray symbols).
 */
internal object NurseSerifu {

    fun transform(
        text: String,
        serif: Boolean,
        infoFreq: Int,
        hour: Int,
        greetingDue: Boolean,
        restDue: Boolean,
    ): String {
        var t = normalize(text)
        if (!serif || t.isEmpty()) return t

        // Information lines first: whole-line patterns from JaNavStrings.
        when {
            t.startsWith("ナビを開始します") -> {
                val rest = t.removePrefix("ナビを開始します").trimStart('。', ' ')
                val opener = if (infoFreq >= 2 && greetingDue) greeting(hour, infoFreq) + "。" else ""
                t = opener + "ナビを開始しますね" + if (rest.isNotEmpty()) "。$rest" else ""
            }
            t.contains("目的地に到着しました") -> {
                t = t.replace(
                    "目的地に到着しました",
                    when {
                        infoFreq >= 2 -> "目的地に到着しました。お疲れさまです。温かいミルクでも飲んで、少し休んでくださいね"
                        infoFreq == 1 -> "目的地に到着しました。お疲れさまです"
                        else -> "目的地に到着しました"
                    },
                )
            }
            t == "ルートを再検索しています" -> {
                if (infoFreq >= 1) t = "別の経路をご案内しますね。少しだけお待ちください"
            }
            t.startsWith("より速いルートに切り替えます") -> {
                if (infoFreq >= 1) {
                    val rest = t.removePrefix("より速いルートに切り替えます").trimStart('。', ' ')
                    t = "より速いルートが見つかりました。そちらでご案内しますね" +
                        if (rest.isNotEmpty()) "。$rest" else ""
                }
            }
            t.contains("に到着しました") && infoFreq >= 2 -> {
                t = t.replace("に到着しました", "に到着しました。お疲れさまです")
            }
        }
        if (infoFreq >= 2 && t.contains("渋滞") && !t.contains("肩の力")) {
            t += "。焦らず、肩の力を抜いて待ちましょうね"
        }
        if (restDue) {
            t += "。そろそろ休憩しませんか。無理は禁物ですよ"
        }
        return soften(t)
    }

    private fun greeting(hour: Int, infoFreq: Int): String {
        val hello = when (hour) {
            in 5..10 -> "おはようございます"
            in 11..17 -> "こんにちは"
            else -> "こんばんは"
        }
        return if (infoFreq >= 3) {
            "$hello。ナースロボ・タイプＴです。今日の体調はいかがですか。無理のない運転でいきましょうね"
        } else {
            "$hello。ナースロボ・タイプＴです。無理のない運転でいきましょうね"
        }
    }

    /** A rest suggestion only rides on a line with time to spare — never on an imminent
     *  turn, an arrival, or a reroute. */
    fun restFits(text: String): Boolean =
        !text.contains("到着") && !text.contains("再検索") &&
            (text.contains("先、") || text.contains("直進") || text.contains("目的地は"))

    /** Sentence-final softening of the LAST sentence only （です→ですね、ます→ますね、
     *  ください→くださいね): a ね on every sentence would cling, and the information
     *  lines' own endings （お疲れさまです, …ましょうね) stay as written. */
    private fun soften(text: String): String {
        val sentences = text.split("。").map { it.trim() }.filter { it.isNotEmpty() }
        if (sentences.isEmpty()) return text
        val last = sentences.last()
        val softened = when {
            last.endsWith("ね") || last.endsWith("よ") || last.endsWith("か") -> last
            last.endsWith("ください") || last.endsWith("です") || last.endsWith("ます") -> last + "ね"
            else -> last
        }
        return (sentences.dropLast(1) + softened).joinToString("。")
    }

    /** Spacing/symbol cleanup for Open JTalk: "500 メートル先" reads better joined, and
     *  emoji or pictographs in a place name would be read as unknown symbols. Latin names
     *  keep their internal spaces. */
    fun normalize(text: String): String {
        var t = text.trim()
        t = t.replace(Regex("[\\u2600-\\u27BF\\uFE0F]"), "")
        t = t.replace(Regex("[\\uD800-\\uDBFF][\\uDC00-\\uDFFF]"), "")
        // Join a digit to the Japanese around it ("出口 3 を" -> "出口3を", "500 メートル" -> "500メートル").
        t = t.replace(Regex("(?<=[0-9０-９])\\s+(?=[\\u3040-\\u30FF\\u4E00-\\u9FFF])"), "")
        t = t.replace(Regex("(?<=[\\u3040-\\u30FF\\u4E00-\\u9FFF])\\s+(?=[0-9０-９])"), "")
        t = t.replace(Regex("\\s+"), " ")
        return t.trim()
    }

    /**
     * Split [text] into synthesis fragments at 。！？, and at 、 inside long sentences, each
     * tagged with the silence (seconds) to splice after it. Fragments keep their punctuation
     * so the synthesizer phrases them as clauses; tiny fragments merge into their neighbour
     * so a two-character scrap is never synthesized on its own.
     */
    fun splitFragments(text: String): List<Pair<String, Float>> {
        val sentences = ArrayList<String>()
        var start = 0
        for (i in text.indices) {
            if (text[i] in "。！？") {
                sentences.add(text.substring(start, i + 1))
                start = i + 1
            }
        }
        if (start < text.length) sentences.add(text.substring(start))

        val out = ArrayList<Pair<String, Float>>()
        for (sentence in sentences) {
            val s = sentence.trim()
            if (s.isEmpty()) continue
            val clauses = if (s.length > CLAUSE_SPLIT_MIN) splitClauses(s) else listOf(s)
            for ((j, clause) in clauses.withIndex()) {
                val last = j == clauses.lastIndex
                out.add(clause to if (last) SENTENCE_GAP_SEC else CLAUSE_GAP_SEC)
            }
        }
        if (out.isEmpty()) return listOf(text.trim() to 0f)
        return out.mapIndexed { i, (frag, gap) -> frag to if (i == out.lastIndex) 0f else gap }
    }

    private fun splitClauses(sentence: String): List<String> {
        val parts = ArrayList<String>()
        var start = 0
        for (i in sentence.indices) {
            if (sentence[i] == '、' && i + 1 < sentence.length) {
                parts.add(sentence.substring(start, i + 1))
                start = i + 1
            }
        }
        if (start < sentence.length) parts.add(sentence.substring(start))
        // Merge scraps (< 5 chars, e.g. a lone "その先、") into the following clause.
        val merged = ArrayList<String>()
        for (part in parts) {
            if (merged.isNotEmpty() && merged.last().length < 5) {
                merged[merged.lastIndex] = merged.last() + part
            } else {
                merged.add(part)
            }
        }
        if (merged.size > 1 && merged.last().length < 5) {
            merged[merged.lastIndex - 1] = merged[merged.lastIndex - 1] + merged.last()
            merged.removeAt(merged.lastIndex)
        }
        return merged
    }

    private const val CLAUSE_SPLIT_MIN = 22
    private const val SENTENCE_GAP_SEC = 0.28f
    private const val CLAUSE_GAP_SEC = 0.14f
}
