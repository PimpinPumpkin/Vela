package app.vela.ui.place

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import app.vela.core.phototext.OfflineLine
import app.vela.core.phototext.OfflineOcrMath
import app.vela.core.phototext.OfflinePhotoPolicy
import app.vela.core.phototext.OfflineScript
import app.vela.core.phototext.OfflineScriptText
import app.vela.ui.MemoryPressure
import java.io.File
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.hypot
import kotlin.math.max
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/**
 * The offline text reader: PP-OCRv6 small detection + recognition through ONNX Runtime's CPU provider (its
 * other providers crashed or gained nothing). Sessions load on the first read, never at app start, and are freed on a severe
 * trim or after [OfflinePhotoPolicy.IDLE_RELEASE_MS] unused; a read in flight blocks the release, because closing a
 * session mid-run frees native memory the run is still using. One photo at a time ([lock]): two pipelines at once
 * would double a ~0.8 GB peak.
 */
internal object OfflineOcrEngine {
    /** The lines of a photo, and how many boxes of print were found on it. */
    class Read(val lines: List<OfflineLine>, val boxes: Int)

    private class Rec(val session: OrtSession, val dict: List<String>)
    private class Loaded(val det: OrtSession, val rec: Rec, val threads: Int) {
        /** The script readers of the installed language packs, opened when a photo first asks for one. */
        val scripts = HashMap<OfflineScript, Rec>()
    }

    private val lock = Mutex()
    private val inFlight = AtomicInteger(0)
    @Volatile private var loaded: Loaded? = null
    private var releaser: AutoCloseable? = null
    private val reapScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var reapJob: Job? = null

    /** Reads every line of [bitmap] (any size; scaled here). Cancellable between stages and between strip batches. */
    suspend fun read(context: Context, bitmap: Bitmap, local: Set<OfflineScript> = emptySet()): Read = lock.withLock {
        inFlight.incrementAndGet()
        reapJob?.cancel()
        try {
            withContext(Dispatchers.Default) { readLocked(context, bitmap, local) }
        } finally {
            inFlight.decrementAndGet()
            scheduleReap()
        }
    }

    private suspend fun readLocked(context: Context, src: Bitmap, local: Set<OfflineScript>): Read {
        val t0 = android.os.SystemClock.elapsedRealtime()
        val s = sessions(context)
        val tLoad = android.os.SystemClock.elapsedRealtime()
        val longSide = OfflinePhotoPolicy.longSide(MemoryPressure.lowRam, MemoryPressure.strong)
        val dims = OfflineOcrMath.detInputSize(src.width, src.height, longSide)
        val img = Bitmap.createScaledBitmap(src, dims[0], dims[1], true)
        try {
            val det = Bitmap.createScaledBitmap(img, dims[2], dims[3], true)
            // createScaledBitmap hands back its input when the size already matches: never recycle a shared bitmap.
            val prob = try { runDet(s.det, det) } finally { if (det !== img) det.recycle() }
            coroutineContext.ensureActive()
            val boxes = OfflineOcrMath.dbBoxes(prob, dims[2], dims[3], dims[0].toFloat() / dims[2], dims[1].toFloat() / dims[3])
            val tDet = android.os.SystemClock.elapsedRealtime()
            var lines = recognize(s.rec, img, boxes)
            // A pack with a reader of its own: each tries a few lines, and one that reads its own script there reads them all.
            val readers = OfflinePhotoAddon.scriptReaders(context)
            if (readers.isNotEmpty()) {
                val seen = lines.map { it.text to it.confidence }
                val tryOut = OfflineScriptText.sample(seen, boxes.map { hypot(it[0] - it[2], it[1] - it[3]) }).map { boxes[it] }
                val tried = readers.mapValues { (script, file) ->
                    recognize(scriptReader(s, script, file), img, tryOut).map { it.text to it.confidence }
                }
                OfflineScriptText.pickReader(tried, local)?.let { script ->
                    val own = recognize(scriptReader(s, script, readers.getValue(script)), img, boxes)
                    lines = lines.zip(own) { base, line ->
                        if (!OfflineScriptText.usesScriptLine(script, base.text, base.confidence, line.text)) base
                        else line.copy(text = OfflineScriptText.mend(script, line.text))
                    }
                }
            }
            lines = lines.filter { it.text.isNotBlank() && it.confidence >= OfflineOcrMath.MIN_LINE_CONFIDENCE }
            // Back to the caller's bitmap pixels, so the sampled colors and quads use one frame.
            val k = src.width.toFloat() / dims[0]
            val out = lines.map { l -> l.copy(corners = FloatArray(8) { l.corners[it] * k }) }
            android.util.Log.i(
                PHOTO_TRANSLATE_TAG,
                "offline read load_ms=${tLoad - t0} det_ms=${tDet - tLoad} rec_ms=${android.os.SystemClock.elapsedRealtime() - tDet} " +
                    "input=${dims[2]}x${dims[3]} boxes=${boxes.size} lines=${out.size} threads=${s.threads}",
            )
            return Read(out, boxes.size)
        } finally {
            // img can be the caller's bitmap itself (a 1280 px photo at a 1280 px long side): that one is the viewer's.
            if (img !== src) img.recycle()
        }
    }

    private fun sessions(context: Context): Loaded {
        loaded?.let { return it }
        val reader = OfflinePhotoAddon.manifest.reader ?: error("no reader in manifest")
        val det = File(OfflinePhotoAddon.root(context), "reader/det.onnx")
        val rec = File(OfflinePhotoAddon.root(context), "reader/rec.onnx")
        check(OfflinePhotoAddon.isInstalled(context, reader)) { "reader not installed" }
        val threads = OfflinePhotoPolicy.threads(MemoryPressure.lowRam, Runtime.getRuntime().availableProcessors())
        val env = OrtEnvironment.getEnvironment()
        val d = env.createSession(det.path, opts(threads))
        val r = try { openReader(rec, threads) } catch (e: Exception) { d.close(); throw e }
        val l = Loaded(d, r, threads)
        loaded = l
        if (releaser == null) {
            releaser = MemoryPressure.register { level -> if (MemoryPressure.isSevere(level)) release() }
        }
        return l
    }

    private fun opts(threads: Int) = OrtSession.SessionOptions().apply {
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        setIntraOpNumThreads(threads)
    }

    private fun openReader(file: File, threads: Int): Rec {
        val r = OrtEnvironment.getEnvironment().createSession(file.path, opts(threads))
        // The character list rides in the model's own metadata, so the dictionary can never drift from the weights.
        val dict = r.metadata.customMetadata["character"]?.split("\n") ?: run { r.close(); error("no dictionary") }
        return Rec(r, dict)
    }

    private fun scriptReader(s: Loaded, script: OfflineScript, file: File): Rec =
        s.scripts.getOrPut(script) { openReader(file, s.threads) }

    /**
     * Frees the sessions unless a read is running. Safe from any thread: a read holds [lock] for its whole run, so taking
     * the lock here (never waiting for it) is what keeps a trim from closing a session between a read's start and its use.
     */
    fun release() {
        if (inFlight.get() > 0 || !lock.tryLock()) return
        try { releaseLocked() } finally { lock.unlock() }
    }

    private fun releaseLocked() {
        val l = synchronized(this) { loaded.also { loaded = null } } ?: return
        runCatching { l.det.close() }; runCatching { l.rec.session.close() }
        l.scripts.values.forEach { runCatching { it.session.close() } }
        android.util.Log.i(PHOTO_TRANSLATE_TAG, "offline reader released")
    }

    private fun scheduleReap() {
        reapJob?.cancel()
        reapJob = reapScope.launch {
            delay(OfflinePhotoPolicy.IDLE_RELEASE_MS)
            release()
        }
    }

    private fun runDet(det: OrtSession, bmp: Bitmap): FloatArray {
        val w = bmp.width; val h = bmp.height; val n = w * h
        val px = IntArray(n); bmp.getPixels(px, 0, w, 0, 0, w, h)
        val a = FloatArray(3 * n)
        for (i in 0 until n) { // BGR planes, (v / 255 - 0.5) / 0.5
            val p = px[i]
            a[i] = (p and 0xFF) / 127.5f - 1f
            a[n + i] = ((p shr 8) and 0xFF) / 127.5f - 1f
            a[2 * n + i] = ((p shr 16) and 0xFF) / 127.5f - 1f
        }
        val env = OrtEnvironment.getEnvironment()
        OnnxTensor.createTensor(env, FloatBuffer.wrap(a), longArrayOf(1, 3, h.toLong(), w.toLong())).use { t ->
            det.run(mapOf(det.inputNames.first() to t)).use { r ->
                val o = r[0] as OnnxTensor
                return FloatArray(n).also { o.floatBuffer.get(it) }
            }
        }
    }

    private suspend fun recognize(rec: Rec, img: Bitmap, boxes: List<FloatArray>): List<OfflineLine> {
        val crops = boxes.map { cropBox(img, it) }
        try {
            val res = arrayOfNulls<OfflineLine>(boxes.size)
            val env = OrtEnvironment.getEnvironment()
            // Width-sorted batches of 6: padding a strip to its batch's widest costs little when widths are close.
            for (g in boxes.indices.sortedBy { crops[it].width }.chunked(6)) {
                coroutineContext.ensureActive()
                val bw = g.maxOf { crops[it].width }; val n = OfflineOcrMath.REC_HEIGHT * bw
                val a = FloatArray(g.size * 3 * n)
                g.forEachIndexed { k, ci ->
                    val c = crops[ci]; val cw = c.width
                    val px = IntArray(cw * OfflineOcrMath.REC_HEIGHT); c.getPixels(px, 0, cw, 0, 0, cw, OfflineOcrMath.REC_HEIGHT)
                    for (y in 0 until OfflineOcrMath.REC_HEIGHT) for (x in 0 until cw) {
                        val p = px[y * cw + x]; val o = k * 3 * n + y * bw + x
                        a[o] = (p and 0xFF) / 127.5f - 1f
                        a[o + n] = ((p shr 8) and 0xFF) / 127.5f - 1f
                        a[o + 2 * n] = ((p shr 16) and 0xFF) / 127.5f - 1f
                    }
                }
                OnnxTensor.createTensor(env, FloatBuffer.wrap(a), longArrayOf(g.size.toLong(), 3, OfflineOcrMath.REC_HEIGHT.toLong(), bw.toLong())).use { t ->
                    rec.session.run(mapOf(rec.session.inputNames.first() to t)).use { r ->
                        val o = r[0] as OnnxTensor
                        val shape = o.info.shape
                        val logits = FloatArray(shape.fold(1L) { x, y -> x * y }.toInt()).also { o.floatBuffer.get(it) }
                        val steps = shape[1].toInt(); val cls = shape[2].toInt()
                        g.forEachIndexed { k, ci ->
                            val (text, conf) = OfflineOcrMath.ctcDecode(logits, k * steps * cls, steps, cls, rec.dict)
                            res[ci] = OfflineLine(text, boxes[ci], conf)
                        }
                    }
                }
            }
            return res.filterNotNull()
        } finally {
            crops.forEach { it.recycle() }
        }
    }

    /** Warps a box to an upright [OfflineOcrMath.REC_HEIGHT] px strip; a tall box is turned 90 degrees like PP-OCR. */
    private fun cropBox(img: Bitmap, c: FloatArray): Bitmap {
        val w = max(hypot(c[0] - c[2], c[1] - c[3]), hypot(c[6] - c[4], c[7] - c[5]))
        val h = max(hypot(c[0] - c[6], c[1] - c[7]), hypot(c[2] - c[4], c[3] - c[5]))
        val fw = OfflineOcrMath.stripWidth(w, h)
        val rot = h >= 1.5f * w
        val src = if (rot) floatArrayOf(c[2], c[3], c[4], c[5], c[0], c[1]) else floatArrayOf(c[0], c[1], c[2], c[3], c[6], c[7])
        val dst = floatArrayOf(0f, 0f, fw.toFloat(), 0f, 0f, OfflineOcrMath.REC_HEIGHT.toFloat())
        val mx = Matrix().apply { setPolyToPoly(src, 0, dst, 0, 3) }
        val bmp = Bitmap.createBitmap(fw, OfflineOcrMath.REC_HEIGHT, Bitmap.Config.ARGB_8888)
        Canvas(bmp).drawBitmap(img, mx, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        return bmp
    }
}
