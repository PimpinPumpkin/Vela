package app.vela.data

import androidx.compose.runtime.mutableIntStateOf
import app.vela.R
import app.vela.core.data.camera.CameraPicture
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.Closeable
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.SSLException

/** Why a camera stream did not play, in a form the viewer can word and the log can print. */
internal class StreamFailure(
    val kind: Kind,
    val host: String,
    val httpStatus: Int? = null,
    val exception: String? = null,
    val contentType: String? = null,
    val redirects: List<String> = emptyList(),
) {
    enum class Kind { TLS_CHAIN, TLS_EXPIRED, TLS_OTHER, HTTP_DENIED, HTTP_GONE, HTTP_OTHER, TIMEOUT, DNS, CONNECT, CLEARTEXT, NOT_PLAYLIST, PLAYER }

    /** The sentence the viewer shows. */
    @get:androidx.annotation.StringRes
    val words: Int get() = when (kind) {
        Kind.TLS_CHAIN, Kind.TLS_OTHER -> R.string.camera_fail_certificate
        Kind.TLS_EXPIRED -> R.string.camera_fail_expired
        Kind.HTTP_DENIED -> R.string.camera_fail_denied
        Kind.HTTP_GONE -> R.string.camera_fail_offline
        Kind.HTTP_OTHER -> R.string.camera_fail_error
        Kind.TIMEOUT -> R.string.camera_fail_timeout
        Kind.DNS -> R.string.camera_fail_no_server
        Kind.CONNECT -> R.string.camera_fail_connect
        Kind.CLEARTEXT -> R.string.camera_fail_cleartext
        Kind.NOT_PLAYLIST -> R.string.camera_fail_no_stream
        Kind.PLAYER -> R.string.camera_fail_player
    }

    /** `kind http=.. ex=.. ctype=.. redirects=..` for the VelaCameras log line. */
    fun logFields(): String =
        "$kind host=$host http=${httpStatus ?: "-"} ex=${exception ?: "-"} ctype=${contentType ?: "-"} redirects=${if (redirects.isEmpty()) "-" else redirects.joinToString(">")}"

    companion object {
        fun fromStatus(host: String, status: Int, ctype: String?, redirects: List<String>): StreamFailure = StreamFailure(
            when (status) {
                401, 403 -> Kind.HTTP_DENIED
                404, 410 -> Kind.HTTP_GONE
                else -> Kind.HTTP_OTHER
            },
            host, httpStatus = status, contentType = ctype, redirects = redirects,
        )

        fun fromException(host: String, e: Throwable, redirects: List<String> = emptyList()): StreamFailure {
            val name = e.javaClass.simpleName
            var c: Throwable? = e
            var expired = false
            while (c != null) { if (c is java.security.cert.CertificateExpiredException) expired = true; c = c.cause }
            val msg = (e.message ?: "")
            val kind = when {
                expired -> Kind.TLS_EXPIRED
                e is SSLException && (msg.contains("Trust anchor") || msg.contains("path validation") || msg.contains("chain", true) || e.cause is java.security.cert.CertificateException) -> Kind.TLS_CHAIN
                e is SSLException -> Kind.TLS_OTHER
                e is SocketTimeoutException || e is java.io.InterruptedIOException -> Kind.TIMEOUT
                e is UnknownHostException -> Kind.DNS
                msg.contains("CLEARTEXT") -> Kind.CLEARTEXT
                else -> Kind.CONNECT
            }
            return StreamFailure(kind, host, exception = name, redirects = redirects)
        }
    }
}

/** The HTTP client and the name of the camera player's requests. */
internal object CameraStreamClient {
    val http: OkHttpClient get() = CameraCollector.http

    /** What Android's own player says of itself: some stream servers refuse any other name. A server that wants a browser gets its name (`CameraPicture.userAgent`). */
    private val PLAYER_UA by lazy { "stagefright/1.2 (Linux;Android " + android.os.Build.VERSION.RELEASE + ")" }

    fun userAgent(url: String): String = CameraPicture.userAgent(url).takeIf { it.startsWith("Mozilla/") } ?: PLAYER_UA

    /**
     * A Wowza server that lists `playlist_sfm4s.m3u8` (fragmented MP4, which the platform player cannot read: error -1007)
     * also serves the stream as `playlist.m3u8` in MPEG-TS, which it can.
     */
    fun playable(url: String): String = url.replace("/playlist_sfm4s.m3u8", "/playlist.m3u8")
}

/** Fragmented-MP4 fixes for HLS segments, pure so they are unit tested. */
internal object Fmp4 {
    fun isSegmentPath(path: String): Boolean = path.lowercase().let { it.endsWith(".cmfv") || it.endsWith(".cmfa") || it.endsWith(".m4s") }

    /**
     * Renames every top-level `sidx` box inside the first [len] bytes of a segment to `free`, which every MP4 reader skips.
     * Colorado's server writes an impossible first time into the sidx (0xFFFFD89B7362F5B9), and Media3's
     * FragmentedMp4Extractor throws on it ("Top bit not zero"); in HLS the sidx is never needed. Returns how many were renamed.
     */
    fun neutralizeSidx(buf: ByteArray, len: Int): Int {
        var p = 0
        var n = 0
        while (p + 8 <= len) {
            val size = ((buf[p].toLong() and 0xff) shl 24) or ((buf[p + 1].toLong() and 0xff) shl 16) or ((buf[p + 2].toLong() and 0xff) shl 8) or (buf[p + 3].toLong() and 0xff)
            if (buf[p + 4] == 's'.code.toByte() && buf[p + 5] == 'i'.code.toByte() && buf[p + 6] == 'd'.code.toByte() && buf[p + 7] == 'x'.code.toByte()) {
                buf[p + 4] = 'f'.code.toByte(); buf[p + 5] = 'r'.code.toByte(); buf[p + 6] = 'e'.code.toByte(); buf[p + 7] = 'e'.code.toByte()
                n++
            }
            if (size < 8) break // 0 = to the end, 1 = 64-bit size: the boxes that matter come first, stop here
            p += size.toInt().coerceAtMost(Int.MAX_VALUE - p)
        }
        return n
    }
}

/**
 * A small HTTP server on the phone's own loopback address, one per player, that a player reads from instead of the camera's server.
 * Android's player hides why a stream failed and takes no name for its requests; this proxy fetches every playlist, segment and
 * key through [CameraStreamClient] and rewrites the playlists so every later request comes back here. It serves only the address it
 * was given and the ones it wrote into a playlist itself, under a random token per player, so another app on the phone cannot use it
 * to fetch pages. Plain `http://127.0.0.1` is already allowed by the network security config.
 */
internal class CameraStreamProxy(
    private val client: OkHttpClient,
    private val userAgent: (String) -> String = CameraStreamClient::userAgent,
) : Closeable {
    private val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
    private val token = ByteArray(12).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "cam-proxy").apply { isDaemon = true } }
    private val urls = object : LinkedHashMap<Int, String>(64, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<Int, String>?) = size > MAX_URLS
    }
    private val ids = HashMap<String, Int>()
    private var next = 1
    @Volatile private var closed = false

    /** The first failure seen (entry playlist or a later segment), or null while all is well. */
    @Volatile var failure: StreamFailure? = null
        private set

    /** What the entry request saw, for the log: status, content type, redirect chain. */
    @Volatile var entryInfo: String = "-"
        private set
    val bytesServed = AtomicLong()

    init {
        pool.execute {
            while (!closed) {
                val s = try { server.accept() } catch (_: Exception) { break }
                pool.execute { runCatching { serve(s) } }
            }
        }
    }

    /** The URL to give the MediaPlayer for [upstream]. */
    fun playUrl(upstream: String): String = "http://127.0.0.1:${server.localPort}/$token/${register(upstream)}/${hintOf(upstream)}"

    private fun register(url: String): Int = synchronized(urls) {
        ids[url]?.takeIf { urls.containsKey(it) } ?: next++.also { urls[it] = url; ids[url] = it }
    }

    override fun close() {
        closed = true
        runCatching { server.close() }
        pool.shutdownNow()
    }

    private fun serve(sock: Socket) {
        sock.use {
            sock.soTimeout = 20_000
            val input = sock.getInputStream().buffered()
            val line = readLine(input) ?: return
            var range: String? = null
            while (true) {
                val h = readLine(input) ?: return
                if (h.isEmpty()) break
                if (h.startsWith("range:", ignoreCase = true)) range = h.substring(6).trim()
            }
            val out = sock.getOutputStream()
            val parts = line.split(' ')
            if (parts.size < 2 || parts[0] != "GET") { reply(out, 405, null, 0); return }
            val seg = parts[1].split('/')
            val upstream = if (seg.size >= 4 && seg[1] == token) seg[2].toIntOrNull()?.let { synchronized(urls) { urls[it] } } else null
            if (upstream == null) { reply(out, 404, null, 0); return }
            fetch(out, upstream, range, entry = seg[2] == "1")
        }
    }

    private fun fetch(out: java.io.OutputStream, upstream: String, range: String?, entry: Boolean) {
        val host = upstream.toHttpUrlOrNull()?.host ?: "?"
        val req = try {
            Request.Builder().url(upstream).apply {
                header("User-Agent", userAgent(upstream))
                if (range != null) header("Range", range)
            }.build()
        } catch (e: Exception) { fail(StreamFailure(StreamFailure.Kind.CONNECT, host, exception = "BadUrl")); reply(out, 502, null, 0); return }
        val resp: Response = try {
            client.newCall(req).execute()
        } catch (e: Exception) {
            val f = StreamFailure.fromException(host, e)
            fail(f)
            if (entry) CameraRegionStatus.reportError(upstream, e) // the camera's own first request: a timeout on a listed host marks it
            if (entry) entryInfo = "ERR ${f.exception}"
            reply(out, 502, null, 0)
            return
        }
        resp.use { r ->
            val chain = ArrayList<String>()
            var p = r.priorResponse
            while (p != null) { chain.add(0, p.request.url.toString()); p = p.priorResponse }
            val ctype = r.header("Content-Type")
            if (entry) CameraRegionStatus.report(upstream, if (r.isSuccessful) app.vela.core.data.camera.CameraRegion.Outcome.OK else app.vela.core.data.camera.CameraRegion.Outcome.HTTP_ERROR)
            if (entry) entryInfo = "http=${r.code} ctype=${ctype ?: "-"} redirects=${if (chain.isEmpty()) "-" else chain.joinToString(">")}"
            if (!r.isSuccessful) {
                fail(StreamFailure.fromStatus(host, r.code, ctype, chain))
                reply(out, r.code, null, 0)
                return
            }
            val body = r.body ?: run { reply(out, 502, null, 0); return }
            val src = body.source()
            val finalUrl = r.request.url
            val looksPlaylist = (ctype?.contains("mpegurl", true) == true) || finalUrl.encodedPath.endsWith(".m3u8", true) ||
                (ctype == null || ctype.startsWith("text/") || ctype.contains("octet")) && runCatching { src.request(7); src.peek().readUtf8(7) == "#EXTM3U" }.getOrDefault(false)
            if (looksPlaylist) {
                src.request(MAX_PLAYLIST + 1)
                if (src.buffer.size > MAX_PLAYLIST) { fail(StreamFailure(StreamFailure.Kind.NOT_PLAYLIST, host, contentType = ctype)); reply(out, 502, null, 0); return }
                val text = src.readUtf8()
                if (!text.trimStart().startsWith("#EXTM3U")) {
                    fail(StreamFailure(StreamFailure.Kind.NOT_PLAYLIST, host, httpStatus = r.code, contentType = ctype, redirects = chain))
                    reply(out, 502, null, 0)
                    return
                }
                val rewritten = rewritePlaylist(text) { ref -> resolveAndProxy(finalUrl, ref) }
                val bytes = rewritten.toByteArray(Charsets.UTF_8)
                reply(out, 200, "application/vnd.apple.mpegurl", bytes.size.toLong(), extra = emptyList())
                out.write(bytes); out.flush()
                bytesServed.addAndGet(bytes.size.toLong())
                return
            }
            val len = body.contentLength()
            val extra = listOfNotNull(r.header("Content-Range")?.let { "Content-Range: $it" }, r.header("Accept-Ranges")?.let { "Accept-Ranges: $it" })
            val type = ctype ?: guessType(finalUrl.encodedPath)
            reply(out, if (r.code == 206) 206 else 200, type, len, extra)
            val buf = ByteArray(16 * 1024)
            val ins: InputStream = body.byteStream()
            val fixSidx = Fmp4.isSegmentPath(finalUrl.encodedPath)
            var first = true
            try {
                while (true) {
                    var n = ins.read(buf)
                    if (n < 0) break
                    if (first) {
                        first = false
                        if (fixSidx) {
                            // The boxes to fix sit in the first bytes: make sure a short first read still covers them.
                            while (n < 512) { val m = ins.read(buf, n, 512 - n); if (m < 0) break; n += m }
                            Fmp4.neutralizeSidx(buf, n)
                        }
                    }
                    out.write(buf, 0, n)
                    bytesServed.addAndGet(n.toLong())
                }
                out.flush()
            } catch (e: java.io.IOException) {
                // The player closed the connection (seek, stop) or the upstream broke off: nothing to report unless it is upstream.
                if (e is SocketTimeoutException) fail(StreamFailure.fromException(host, e))
            }
        }
    }

    private fun fail(f: StreamFailure) { if (failure == null) failure = f }

    private fun resolveAndProxy(base: HttpUrl, ref: String): String {
        if (ref.startsWith("data:", true)) return ref
        val abs = base.resolve(ref)?.toString() ?: return ref
        return playUrl(abs)
    }

    private fun reply(out: java.io.OutputStream, code: Int, type: String?, len: Long, extra: List<String> = emptyList()) {
        val sb = StringBuilder("HTTP/1.1 $code ${if (code == 206) "Partial Content" else if (code in 200..299) "OK" else "Error"}\r\n")
        if (type != null) sb.append("Content-Type: ").append(type).append("\r\n")
        if (len >= 0) sb.append("Content-Length: ").append(len).append("\r\n")
        for (e in extra) sb.append(e).append("\r\n")
        sb.append("Connection: close\r\n\r\n")
        out.write(sb.toString().toByteArray(Charsets.US_ASCII))
        if (len == 0L) out.flush()
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (sb.length < 8192) {
            val c = input.read()
            if (c < 0) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(c.toChar())
        }
        return null
    }

    companion object {
        private const val MAX_URLS = 4000
        private const val MAX_PLAYLIST = 2L * 1024 * 1024

        /** Rewrites every URI in an HLS playlist through [map]; tags and timing lines are untouched. Pure, unit tested. */
        fun rewritePlaylist(text: String, map: (String) -> String): String {
            val uri = Regex("URI=\"([^\"]*)\"")
            return text.split('\n').joinToString("\n") { raw ->
                val l = raw.trimEnd('\r')
                when {
                    l.isBlank() -> l
                    l.startsWith("#") -> if (l.contains("URI=\"")) uri.replace(l) { m -> "URI=\"" + map(m.groupValues[1]) + "\"" } else l
                    else -> map(l.trim())
                }
            }
        }

        /** The last path segment of [url], safe for a path (keeps `.m3u8` / `.ts` / `.mp4`, so the player sniffs the type from it). */
        fun hintOf(url: String): String {
            val noQuery = url.substringBefore('?').substringBefore('#').substringAfter("://")
            val last = if (noQuery.contains('/')) noQuery.substringAfter('/').trimEnd('/').substringAfterLast('/') else ""
            val clean = last.filter { it.isLetterOrDigit() || it == '.' || it == '-' || it == '_' }.takeLast(40)
            return clean.ifEmpty { "s" }
        }

        private fun guessType(path: String): String = when {
            path.endsWith(".ts", true) -> "video/MP2T"
            path.endsWith(".mp4", true) || path.endsWith(".m4s", true) -> "video/mp4"
            path.endsWith(".m3u8", true) -> "application/vnd.apple.mpegurl"
            else -> "application/octet-stream"
        }
    }
}

/** Cameras whose video failed in this session (nothing is stored): the map grays their pins until one plays again. */
internal object CameraStreamHealth {
    private val failed = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** Goes up with every change, for the map layer. */
    val changes = mutableIntStateOf(0)

    fun markFailed(url: String) { if (failed.add(url)) changes.intValue++ }
    fun markPlaying(url: String) { if (failed.remove(url)) changes.intValue++ }
    fun failed(url: String): Boolean = url in failed
}
