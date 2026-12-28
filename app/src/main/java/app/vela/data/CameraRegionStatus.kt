package app.vela.data

import app.vela.core.data.camera.CameraRegion
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The hosts this session found region-limited (SPEC 4.9c): requests to two cameras of a listed host that failed by timeout or
 * connection failure mark the host for every camera; one answer from it clears the mark. Held in memory only, so a new app session tries every camera
 * once again. The only input is the outcome of a request; the device's location, SIM and locale are never read.
 */
object CameraRegionStatus {
    private val ledger = CameraRegion.Ledger()
    private val _blocked = MutableStateFlow<Map<String, String>>(emptyMap())

    /** Listed host to the ISO country it is served in (read a camera's through [CameraRegion.ccIn]). */
    val blocked: StateFlow<Map<String, String>> = _blocked

    fun isBlocked(url: String): Boolean = ledger.ccFor(url) != null

    fun report(url: String, outcome: CameraRegion.Outcome) {
        if (ledger.report(url, outcome, ::internetUp)) _blocked.value = ledger.snapshot()
    }

    private const val PROBE = "https://tiles.openfreemap.org/"
    private val probeClient by lazy { CameraCollector.http.newBuilder().callTimeout(4, java.util.concurrent.TimeUnit.SECONDS).build() }
    @Volatile private var probeAtMs = 0L
    @Volatile private var probeOk = false

    /**
     * Whether the phone reaches hosts other than the silent camera host: Vela's own traffic answered lately, else one small request
     * to the basemap host (any HTTP status counts), remembered 30 s. A phone with no connection fails both and is not told "only inside".
     */
    private fun internetUp(): Boolean {
        val now = System.currentTimeMillis()
        if (app.vela.core.net.NetHealth.recentlyOnline(now)) return true
        if (now - probeAtMs < 30_000L) return probeOk
        val ok = runCatching { probeClient.newCall(okhttp3.Request.Builder().url(PROBE).head().build()).execute().use { true } }.getOrDefault(false)
        probeOk = ok; probeAtMs = now
        return ok
    }

    fun reportError(url: String, e: Throwable) = report(url, CameraRegion.outcomeOf(e))
}
