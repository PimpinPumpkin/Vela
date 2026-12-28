package app.vela.data

import android.content.Context
import app.vela.core.data.LowDataMode
import app.vela.core.data.camera.CameraStoreCap
import app.vela.core.data.camera.FrameFileName
import app.vela.core.data.camera.PublishTracker
import app.vela.core.data.camera.CameraFrame
import app.vela.core.data.camera.CameraRegion
import app.vela.core.data.camera.CameraHistory
import app.vela.core.data.camera.CameraPicture
import app.vela.core.data.camera.CameraResolver
import app.vela.core.data.camera.FrameLedger
import app.vela.core.data.camera.TrafficCamera
import app.vela.ui.AppVisibility
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Collects the real frames of still traffic cameras (SPEC 4.9c, tag `VelaCameras`): one [CameraSession] per
 * camera, polling the agency's own server directly (nothing in between), phase-locked to the source's publishes
 * (`CameraSchedule`: period and phase learned from the changes it has seen), with conditional requests and a
 * content hash so only NEW pictures are kept. Frames live in `cacheDir/cameras/<key>/` as `<capture ms>_<hash>.jpg`;
 * a camera's buffer holds 60 frames or 25 MB and all cameras together 100 MB (oldest first). Sessions run for
 * an open viewer or a pinned camera, only while the app is on screen, never under Low data or offline.
 */
object CameraCollector {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sessions = HashMap<String, CameraSession>()
    private val viewers = HashMap<String, Int>()

    internal val http: OkHttpClient by lazy {
        OkHttpClient.Builder().addInterceptor(app.vela.core.net.NetHealth.interceptor)
            .connectTimeout(8, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()
    }

    fun root(context: Context) = File(context.cacheDir, "cameras")

    @Synchronized
    fun sessionFor(context: Context, cam: TrafficCamera): CameraSession =
        sessions.getOrPut(cam.url) { CameraSession(context.applicationContext, cam, scope) }

    /** A viewer opened [cam]: start (or reuse) its session. */
    @Synchronized
    fun acquire(context: Context, cam: TrafficCamera, pinned: Boolean): CameraSession {
        viewers[cam.url] = (viewers[cam.url] ?: 0) + 1
        return sessionFor(context, cam).also { it.start(pinned) }
    }

    /** The viewer closed: an unpinned camera stops and its frames are deleted. */
    @Synchronized
    fun release(cam: TrafficCamera, pinned: Boolean) {
        val n = (viewers[cam.url] ?: 1) - 1
        if (n > 0) { viewers[cam.url] = n; return }
        viewers.remove(cam.url)
        if (!pinned) sessions.remove(cam.url)?.stopAndClear()
    }

    /** Start the collectors of every pinned camera (called when the pinned list changes or the app starts). */
    @Synchronized
    fun syncPinned(context: Context, pinned: List<TrafficCamera>) {
        val keep = pinned.map { it.url }.toSet()
        // Folders no pinned camera and no live session owns are orphans (an unpinned camera's leftovers): delete them.
        val owned = (keep + sessions.keys).map { dirName(it) }.toSet()
        root(context).listFiles()?.forEach { d -> if (d.isDirectory && d.name !in owned) runCatching { d.deleteRecursively() } }
        for (c in pinned) sessionFor(context, c).start(true)
        sessions.forEach { (k, v) -> if (k !in keep) v.pinned = false } // an open but unpinned camera stops collecting
        for (k in sessions.keys.toList()) if (k !in keep && (viewers[k] ?: 0) == 0) sessions.remove(k)?.stopAndClear()
    }

    /** Keep every camera's pictures together under [CameraStoreCap.TOTAL_MAX_BYTES], the oldest of any camera first. */
    fun enforceTotalCap(context: Context) {
        val entries = ArrayList<CameraStoreCap.Entry>()
        root(context).listFiles()?.forEach { d ->
            d.listFiles()?.forEach { f -> FrameFileName.parse(f.name)?.let { entries.add(CameraStoreCap.Entry(d.name, f.name, it.first, f.length())) } }
        }
        val gone = CameraStoreCap.evict(entries)
        if (gone.isEmpty()) return
        for (e in gone) runCatching { File(File(root(context), e.owner), e.name).delete() }
        val hit = gone.map { it.owner }.toSet()
        val live = synchronized(this) { sessions.entries.filter { dirName(it.key) in hit }.map { it.value } }
        live.forEach { it.reconcile() }
    }

    fun dirName(url: String): String = Integer.toHexString(url.hashCode()) + "_" + url.length
}

class CameraSession internal constructor(
    private val context: Context,
    val cam: TrafficCamera,
    private val scope: CoroutineScope,
) {
    private val ledger = FrameLedger()
    private val dir = File(CameraCollector.root(context), CameraCollector.dirName(cam.url))
    private var job: Job? = null
    private var etag: String? = null
    private var lastModified: String? = null
    @Volatile private var lastModifiedMs: Long? = null
    private val tracker = PublishTracker()

    private val _frames = MutableStateFlow<List<CameraFrame>>(emptyList())
    val frames: StateFlow<List<CameraFrame>> = _frames
    /** True after a failed request; cleared by the next picture. */
    val offline = MutableStateFlow(false)
    /** True when the session may not fetch at all (Low data). */
    val blocked = MutableStateFlow(false)
    @Volatile var pinned: Boolean = false
    /** True while a request is in flight (the viewer's refresh control). */
    val checking = MutableStateFlow(false)
    private val poke = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
    private var historyLoaded = false

    /** The viewer's refresh control: ask the agency for a picture now. */
    fun refresh() { poke.trySend(Unit) }

    fun file(f: CameraFrame) = File(dir, FrameFileName.format(f.atMs, f.hash))

    @Synchronized
    fun start(isPinned: Boolean) {
        val was = pinned
        pinned = pinned || isPinned
        if (job?.isActive == true) { if (pinned && !was) poke.trySend(Unit); return }
        dir.mkdirs()
        loadFromDisk()
        job = scope.launch {
            if (LowDataMode.enabled) { blocked.value = true; return@launch }
            blocked.value = false
            while (isActive) {
                if (!AppVisibility.foreground.value) tracker.markAway()
                AppVisibility.foreground.first { it }
                // The agency's earlier frames are only worth fetching for a time-lapse, that is for a pinned camera.
                if (pinned && !historyLoaded) { historyLoaded = true; if (_frames.value.size < 2) loadHistory() }
                checking.value = true
                val gotNew = try { fetchLive() } finally { checking.value = false }
                if (gotNew || pinned) CameraCollector.enforceTotalCap(context)
                if (!pinned) { poke.receive(); continue } // an unpinned camera shows one picture and refreshes on request
                val now = System.currentTimeMillis()
                val next = tracker.nextPollAt(now, cam.refreshS)
                // Wait for the schedule, or for a refresh request or a pin.
                kotlinx.coroutines.withTimeoutOrNull((next - now).coerceAtLeast(2_000L)) { poke.receive() }
            }
        }
    }

    @Synchronized
    fun stopAndClear() {
        job?.cancel(); job = null
        ledger.clear()
        _frames.value = emptyList()
        runCatching { dir.deleteRecursively() }
    }

    /** Re-read the folder after the total cap deleted files behind the ledger's back. */
    @Synchronized
    fun reconcile() {
        ledger.clear()
        loadFromDisk()
    }

    private fun loadFromDisk() {
        if (ledger.frames.isNotEmpty()) return
        val names = dir.list()?.sortedBy { FrameFileName.parse(it)?.first ?: Long.MAX_VALUE } ?: return
        for (n in names) {
            // FrameFileName parses the hash as UNSIGNED hex: a signed parse drops every hash with the top bit set.
            val p = FrameFileName.parse(n)
            if (p == null) { runCatching { File(dir, n).delete() }; continue } // not a frame file: an orphan
            val r = ledger.offer(p.second, File(dir, n).length().toInt(), p.first)
            if (r.kept == null) runCatching { File(dir, n).delete() } // a repeat or an empty file: no index entry owns it
            r.evicted.forEach { runCatching { file(it).delete() } }
        }
        _frames.value = ledger.frames.toList()
    }

    /** The agency's earlier frames (Caltrans keeps twelve), so playback is there at once. */
    private fun loadHistory() {
        for (u in CameraHistory.earlierFrames(cam.url)) {
            if (!scope.isActive) return
            val got = get(u, conditional = false) ?: continue
            keep(got.first, got.second)
        }
    }

    private fun fetchLive(): Boolean {
        if (CameraRegionStatus.isBlocked(cam.url)) return false // its operator answers only inside its own country: no pointless retries this session
        if (CameraResolver.of(cam) != CameraResolver.PLAIN) {
            // The picture is behind a JSON reply, a listing or a stream of pictures.
            val img = CameraPicture.resolve(CameraCollector.http, cam)
            offline.value = img == null
            val now = System.currentTimeMillis()
            val isNew = img != null && keep(img, now)
            if (isNew) tracker.observe(now, null)
            return isNew
        }
        val got = get(cam.url, conditional = true) ?: return false
        val isNew = keep(got.first, got.second)
        if (isNew) tracker.observe(System.currentTimeMillis(), lastModifiedMs)
        return isNew
    }

    /** Bytes and capture time, null on 304, an error or an oversized body. */
    private fun get(url: String, conditional: Boolean): Pair<ByteArray, Long>? {
        try {
            val rb = Request.Builder().url(url).header("User-Agent", CameraPicture.userAgent(url))
            if (conditional) { etag?.let { rb.header("If-None-Match", it) }; lastModified?.let { rb.header("If-Modified-Since", it) } }
            CameraCollector.http.newCall(rb.build()).execute().use { r ->
                if (r.code == 304) { offline.value = false; CameraRegionStatus.report(cam.url, CameraRegion.Outcome.OK); return null }
                if (!r.isSuccessful) { offline.value = true; CameraRegionStatus.report(cam.url, CameraRegion.Outcome.HTTP_ERROR); return null }
                val body = r.body ?: return null
                if (body.contentLength() > MAX_FRAME) return null
                val bytes = body.byteStream().readNBytesCapped(MAX_FRAME) ?: return null
                // An error page served with HTTP 200 is a failed request, not a frame (and its ETag must not be remembered).
                if (!CameraPicture.isPicture(bytes)) { offline.value = true; CameraRegionStatus.report(cam.url, CameraRegion.Outcome.NOT_IMAGE); return null }
                if (conditional) { etag = r.header("ETag"); lastModified = r.header("Last-Modified"); lastModifiedMs = r.headers.getDate("Last-Modified")?.time }
                offline.value = false
                CameraRegionStatus.report(cam.url, CameraRegion.Outcome.OK)
                val at = r.headers.getDate("Last-Modified")?.time?.takeIf { it in 1..System.currentTimeMillis() } ?: System.currentTimeMillis()
                return bytes to at
            }
        } catch (e: IOException) {
            offline.value = true
            CameraRegionStatus.reportError(cam.url, e)
            return null
        }
    }

    @Synchronized
    private fun keep(bytes: ByteArray, atMs: Long): Boolean {
        if (bytes.size < 200 || !CameraPicture.isPicture(bytes)) return false
        val h = FrameLedger.hashOf(bytes)
        val r = ledger.offer(h, bytes.size, atMs)
        val f = r.kept ?: return false
        runCatching { dir.mkdirs(); file(f).writeBytes(bytes) }
        r.evicted.forEach { runCatching { file(it).delete() } }
        _frames.value = ledger.frames.toList()
        return true
    }

    companion object {
        const val MAX_FRAME = 3 * 1024 * 1024
    }
}

private fun java.io.InputStream.readNBytesCapped(max: Int): ByteArray? {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(16 * 1024)
    var total = 0
    while (true) {
        val n = read(buf)
        if (n < 0) break
        total += n
        if (total > max) return null
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}
