package app.vela.data

import app.vela.core.config.CalibrationStore
import app.vela.core.data.NoGoogle
import app.vela.core.data.camera.CameraEmbed
import app.vela.core.data.camera.CameraPicture
import app.vela.core.data.camera.TrafficCamera
import app.vela.core.net.GoogleUsage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Turns a "Web page" camera (SPEC 4.9c) into a stream the app's own player can play. The directory's stream request
 * names the YouTube broadcast, the player request returns its HLS manifest; both are single small requests and the
 * manifest is cached for its own validity ([CameraEmbed.Cache]). Nothing here keeps a page or a WebView alive.
 * The player request is counted as the usage kind `camera: youtube live`, once per sheet open that misses the cache.
 */
internal object CameraEmbedResolver {
    /** What the sheet shows: [hls] plays in the app's player; else [videoId] (when known) plays in the embedded web player. */
    class Outcome(val hls: String?, val videoId: String?, val note: String, val signIn: Boolean = false, val noGoogle: Boolean = false)

    private val cache = CameraEmbed.Cache()
    private const val MAX_BODY = 2L * 1024 * 1024
    const val USAGE_KIND = "camera: youtube live"

    suspend fun resolve(cam: TrafficCamera): Outcome = withContext(Dispatchers.IO) {
        // YouTube is Google: with "Use Vela without Google" on nothing is asked, and the window offers the page instead.
        if (NoGoogle.enabled) return@withContext Outcome(null, null, "Google is off", noGoogle = true)
        fun done(hls: String?, id: String?, note: String, signIn: Boolean = false) = Outcome(hls, id, note, signIn)
        val client = CameraCollector.http
        val version = CalibrationStore.latest.youtubeClientVersion ?: CameraEmbed.CLIENT_VERSION
        // The video id: the row itself for a YouTube row, else the directory's own stream answer.
        val id = if (cam.kind == 'y') CameraEmbed.videoId(cam.url) else runCatching {
            val u = CameraEmbed.directoryStreamUrl(cam.url) ?: return@runCatching null
            val req = Request.Builder().url(u).header("User-Agent", CameraPicture.userAgent(u)).build()
            client.newCall(req).execute().use { r ->
                if (!r.isSuccessful) return@use null
                val s = r.body?.source() ?: return@use null
                s.request(MAX_BODY + 1)
                if (s.buffer.size > MAX_BODY) null else CameraEmbed.youtubeOf(s.readUtf8())?.let { CameraEmbed.videoId(it) }
            }
        }.getOrNull()
        if (id == null) return@withContext done(null, null, "directory gave no video")
        cache.get(id)?.let { return@withContext done(it, id, "cached") }
        GoogleUsage.record(USAGE_KIND, url = "youtubei/v1/player")
        val reply = runCatching {
            val req = Request.Builder().url(CameraEmbed.PLAYER_URL)
                .header("User-Agent", CameraEmbed.userAgent(version))
                .post(CameraEmbed.playerBody(id, version).toRequestBody("application/json".toMediaType())).build()
            client.newCall(req).execute().use { r ->
                if (!r.isSuccessful) return@use CameraEmbed.PlayerReply.NoManifest("http ${r.code}")
                val s = r.body?.source() ?: return@use CameraEmbed.PlayerReply.NoManifest("empty")
                s.request(MAX_BODY + 1)
                if (s.buffer.size > MAX_BODY) CameraEmbed.PlayerReply.NoManifest("too large") else CameraEmbed.parsePlayer(s.readUtf8())
            }
        }.getOrElse { CameraEmbed.PlayerReply.NoManifest(it.javaClass.simpleName) }
        when (reply) {
            is CameraEmbed.PlayerReply.Hls -> { cache.put(id, reply); done(reply.url, id, "hls") }
            is CameraEmbed.PlayerReply.NoManifest -> done(null, id, reply.reason)
            is CameraEmbed.PlayerReply.SignInRequired -> done(null, id, "sign-in: ${reply.reason}", signIn = true)
        }
    }
}
