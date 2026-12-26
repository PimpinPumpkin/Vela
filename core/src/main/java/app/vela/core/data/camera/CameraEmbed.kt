package app.vela.core.data.camera

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * How a "Web page" camera (dataset kind `p`, or `y` with a video id) becomes a stream the app's own player can play
 * (SPEC 4.9c). Pure: the app does the requests, this holds the shapes.
 *
 *  1. A directory page address names the camera (`https://worldwatcher.live/<id>`); the directory's own public
 *     `/api/cameras/<id>/stream` answers `{"youtube": "<watch url>"}`.
 *  2. The video id goes to YouTube's public player request as the Android app's client; a live broadcast answers with
 *     `streamingData.hlsManifestUrl`, an HLS master playlist bound to the requester's address and valid for
 *     `expiresInSeconds`.
 *
 * No key, no account, no sign-in. A reply that carries no manifest (an ended or scheduled broadcast, a client version
 * the service retired) is [PlayerReply.NoManifest] and the sheet shows the embedded player instead.
 */
object CameraEmbed {
    /** The client the player request names. A retired version answers HTTP 400, read here as "no manifest"; `youtubeClientVersion` in the
     *  remote settings replaces it without a release. */
    const val CLIENT_NAME = "ANDROID"
    const val CLIENT_VERSION = "20.10.38"
    fun userAgent(version: String) = "com.google.android.youtube/$version (Linux; U; Android 14) gzip"
    const val PLAYER_URL = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false"

    /** Smallest validity worth caching, and the margin kept off the stated one. */
    private const val MARGIN_MS = 60_000L
    private const val DEFAULT_TTL_MS = 5 * 60_000L

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** The directory's camera id of a page address (`https://worldwatcher.live/<id>` or `/cam/<id>`), else null. */
    fun directoryId(pageUrl: String): String? {
        val m = Regex("^https://(?:www\\.)?worldwatcher\\.live/(?:cam/)?([A-Za-z0-9]{6,16})/?(?:[?#].*)?$").find(pageUrl.trim()) ?: return null
        return m.groupValues[1]
    }

    /** The directory request that names the camera's stream, or null when [pageUrl] is not a directory page. */
    fun directoryStreamUrl(pageUrl: String): String? = directoryId(pageUrl)?.let { "https://worldwatcher.live/api/cameras/$it/stream" }

    /** The YouTube address inside the directory's stream reply, or null for any other shape. */
    fun youtubeOf(body: String): String? = runCatching {
        (json.parseToJsonElement(body) as? JsonObject)?.get("youtube")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
    }.getOrNull()

    /** The 11-character video id in a watch, short, embed or live address, or the bare id; null when there is none. */
    fun videoId(text: String): String? {
        val t = text.trim()
        if (Regex("^[A-Za-z0-9_-]{11}$").matches(t)) return t
        val m = Regex("(?:[?&]v=|youtu\\.be/|/embed/|/live/|/shorts/)([A-Za-z0-9_-]{11})(?![A-Za-z0-9_-])").find(t) ?: return null
        return m.groupValues[1]
    }

    /** The JSON body of the player request for [videoId]. */
    fun playerBody(videoId: String, version: String = CLIENT_VERSION): String =
        """{"context":{"client":{"clientName":"$CLIENT_NAME","clientVersion":"$version","androidSdkVersion":34,"osName":"Android","osVersion":"14","hl":"en","gl":"US"}},"videoId":"$videoId","contentCheckOk":true,"racyCheckOk":true}"""

    sealed class PlayerReply {
        /** A live manifest and how long it stays valid, in milliseconds from the reply. */
        data class Hls(val url: String, val ttlMs: Long) : PlayerReply()
        /** The video answers but has no live manifest (ended, scheduled, or a plain upload). */
        data class NoManifest(val reason: String) : PlayerReply()
        /**
         * The service asked for a sign-in or a bot check ("Sign in to confirm you're not a bot"): it does this for
         * addresses it distrusts (VPNs, datacenters). Its own embed answers the same way there, so the sheet says the
         * stream is not available on this network instead of showing that page.
         */
        data class SignInRequired(val reason: String) : PlayerReply()
    }

    /** Reads the player reply: the HLS manifest and its validity, or why there is none. Never throws. */
    fun parsePlayer(body: String): PlayerReply {
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return PlayerReply.NoManifest("unreadable")
        val ps = root["playabilityStatus"] as? JsonObject
        val status = ps?.get("status")?.jsonPrimitive?.contentOrNull.orEmpty()
        val reason = ps?.get("reason")?.jsonPrimitive?.contentOrNull.orEmpty()
        if (status == "LOGIN_REQUIRED" || (status != "OK" && reason.contains("not a bot", ignoreCase = true))) return PlayerReply.SignInRequired(reason.ifEmpty { status })
        if (status != "OK") return PlayerReply.NoManifest(status.ifEmpty { "no status" } + if (reason.isEmpty()) "" else ": $reason")
        val sd = root["streamingData"] as? JsonObject ?: return PlayerReply.NoManifest("no streaming data")
        val hls = sd["hlsManifestUrl"]?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("https://") }
            ?: return PlayerReply.NoManifest("no manifest")
        val stated = sd["expiresInSeconds"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()?.times(1000)
        val ttl = (stated ?: Regex("/expire/(\\d{9,11})/").find(hls)?.groupValues?.get(1)?.toLongOrNull()?.let { it * 1000 - System.currentTimeMillis() }
            ?: DEFAULT_TTL_MS) - MARGIN_MS
        return PlayerReply.Hls(hls, ttl.coerceAtLeast(0L))
    }

    /** The page the sheet's web player shows when no manifest is available: the video's own embed, muted, autoplaying. */
    fun embedHtml(videoId: String): String =
        "<!doctype html><html><head><meta name=viewport content=\"width=device-width,initial-scale=1\">" +
            "<style>html,body{margin:0;height:100%;background:#000;overflow:hidden}iframe{border:0;width:100%;height:100%}</style></head><body>" +
            "<iframe src=\"https://www.youtube.com/embed/$videoId?autoplay=1&mute=1&playsinline=1&controls=0&rel=0\" allow=\"autoplay; encrypted-media\" allowfullscreen></iframe></body></html>"

    /** Resolved manifests by video id, each kept for its own validity only. The clock is a parameter so tests need no sleep. */
    class Cache(private val now: () -> Long = System::currentTimeMillis, private val max: Int = 16) {
        private class Entry(val url: String, val untilMs: Long)
        private val map = LinkedHashMap<String, Entry>()

        @Synchronized fun get(videoId: String): String? {
            val e = map[videoId] ?: return null
            if (now() >= e.untilMs) { map.remove(videoId); return null }
            return e.url
        }

        @Synchronized fun put(videoId: String, hls: PlayerReply.Hls) {
            if (hls.ttlMs <= 0) return
            map[videoId] = Entry(hls.url, now() + hls.ttlMs)
            while (map.size > max) map.remove(map.keys.first())
        }
    }
}
