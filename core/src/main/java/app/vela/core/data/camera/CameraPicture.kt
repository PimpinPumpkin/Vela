package app.vela.core.data.camera

import app.vela.core.VelaConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.Base64

/** How a still camera's address gives its picture: the word after `~` in its row (`tools/cameras/README.md`). An unknown word reads as [PLAIN]. */
enum class CameraResolver(val key: String) {
    /** The address is the picture, or the playlist. */
    PLAIN(""),
    /** A short clip the agency keeps replacing: played in a loop, asked for again on the refresh interval. */
    MP4("mp4"),
    /** An endless multipart stream of pictures: live video, shown frame after frame. */
    MJPEG("mjpeg"),
    /** JSON with the picture in it, `{"snippet": "<base64 JPEG>"}`. */
    B64JSON("b64json"),
    /** `<listing>#id=<camera id>`: the listing names the picture's address, which changes with every picture. */
    JSONPICK("jsonpick"),
    /** JSON that names the address: a stream when the row is `h~jsonurl`, a picture when it is `s~jsonurl` ([CameraPicture.streamIn], [CameraPicture.pictureIn]). */
    JSONURL("jsonurl");

    companion object {
        fun of(camera: TrafficCamera): CameraResolver = entries.firstOrNull { it.key == camera.resolver } ?: PLAIN
    }
}

/** Gets a camera's current picture from its agency (SPEC 4.9c). Blocking: call it off the main thread. */
object CameraPicture {
    const val MAX_BYTES = 8L * 1024 * 1024

    /** Servers that answer a browser and refuse Vela's name; `tools/cameras/verify.py` asks the same ones the same way. */
    private val browserHosts = setOf("www.quebec511.info", "webcams.transport.nsw.gov.au", "www.trimarc.org", "informo.madrid.es")

    /** The name a request to [url] carries: Vela's own, but for the few servers that turn it away. */
    fun userAgent(url: String): String =
        if (url.substringAfter("://").substringBefore('/').substringBefore(':').lowercase() in browserHosts) BROWSER_UA else VelaConfig.VELA_UA

    private const val BROWSER_UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/130.0 Mobile Safari/537.36"

    /** By the first bytes: JPEG, PNG, GIF or WebP. An agency's error page, sent as a success, is none of them. */
    fun isPicture(b: ByteArray): Boolean {
        fun starts(at: Int, vararg v: Int) = b.size >= at + v.size && v.indices.all { (b[at + it].toInt() and 0xff) == v[it] }
        return starts(0, 0xFF, 0xD8, 0xFF) || starts(0, 0x89, 0x50, 0x4E, 0x47) || starts(0, 0x47, 0x49, 0x46, 0x38) ||
            (starts(0, 0x52, 0x49, 0x46, 0x46) && starts(8, 0x57, 0x45, 0x42, 0x50))
    }

    /** The picture of a camera whose address is not the picture itself ([CameraResolver.B64JSON], `JSONPICK`, `JSONURL`), or null. */
    fun resolve(http: OkHttpClient, camera: TrafficCamera): ByteArray? = resolve(CameraResolver.of(camera), camera.url, asking(http))

    /** The stream a [CameraResolver.JSONURL] camera answers with right now, or null. Such an address runs out after some minutes. */
    fun stream(http: OkHttpClient, url: String): String? = stream(freshly(url, System.currentTimeMillis()), asking(http))

    /** [url] with the minute at its end: Texas' cache keeps an answer for twenty minutes and more, twice as long as the stream address in it is good for. */
    internal fun freshly(url: String, nowMs: Long): String = url + (if ('?' in url) "&" else "?") + "_=" + nowMs / 60_000L

    internal fun stream(url: String, ask: (String) -> Response): String? = runCatching { body(ask(url))?.let { streamIn(it.toString(Charsets.UTF_8)) } }.getOrNull()

    private fun asking(http: OkHttpClient): (String) -> Response = { url ->
        http.newCall(Request.Builder().url(url).header("User-Agent", userAgent(url)).build()).execute()
    }

    internal fun resolve(how: CameraResolver, url: String, ask: (String) -> Response): ByteArray? = runCatching {
        when (how) {
            CameraResolver.B64JSON -> body(ask(url))?.let { inJson(it.toString(Charsets.UTF_8)) }
            CameraResolver.JSONPICK -> {
                val (listing, id) = url.split("#id=", limit = 2)
                body(ask(listing))?.let { inListing(it.toString(Charsets.UTF_8), id) }?.takeIf { it.startsWith("https://") }?.let { body(ask(it)) }
            }
            CameraResolver.JSONURL -> body(ask(url))?.let { pictureIn(it.toString(Charsets.UTF_8)) }?.let { body(ask(it)) }
            CameraResolver.MJPEG -> ask(url).use { r -> if (r.isSuccessful) r.body?.byteStream()?.let { MjpegReader(it).nextFrame() } else null }
            CameraResolver.PLAIN, CameraResolver.MP4 -> body(ask(url))
        }
    }.getOrNull()?.takeIf(::isPicture)

    /** The picture in Texas' reply, `{"snippet": "<base64 JPEG>"}`. */
    internal fun inJson(body: String): ByteArray? {
        val text = ((Json.parseToJsonElement(body) as? JsonObject)?.get("snippet") as? JsonPrimitive)?.contentOrNull ?: return null
        return Base64.getMimeDecoder().decode(text.substringAfter("base64,"))
    }

    /** The `image` address beside `camera_id` [id], anywhere in a listing (Singapore). */
    internal fun inListing(body: String, id: String): String? {
        fun look(e: JsonElement): String? = when (e) {
            is JsonObject -> (e["image"] as? JsonPrimitive)?.contentOrNull?.takeIf { (e["camera_id"] as? JsonPrimitive)?.contentOrNull == id }
                ?: e.values.firstNotNullOfOrNull(::look)
            is JsonArray -> e.firstNotNullOfOrNull(::look)
            else -> null
        }
        return look(Json.parseToJsonElement(body))
    }

    /** Every web address in a JSON reply, in its order. */
    private fun addresses(body: String): List<String> {
        val all = ArrayList<String>()
        fun look(e: JsonElement) {
            when (e) {
                is JsonObject -> e.values.forEach(::look)
                is JsonArray -> e.forEach(::look)
                is JsonPrimitive -> if (e.isString && (e.content.startsWith("https://", true) || e.content.startsWith("http://", true))) all += e.content
            }
        }
        look(Json.parseToJsonElement(body))
        return all
    }

    private fun String.endsIn(vararg ends: String) = substringBefore('?').substringBefore('#').let { path -> ends.any { path.endsWith(it, true) } }

    /** The stream a `jsonurl` reply names: the first playlist, else the first clip. */
    internal fun streamIn(body: String): String? = addresses(body).let { all -> all.firstOrNull { it.endsIn(".m3u8") } ?: all.firstOrNull { it.endsIn(".mp4") } }

    /** The picture a `jsonurl` reply names when it names no stream: the last one, the newest of a list. */
    internal fun pictureIn(body: String): String? =
        if (streamIn(body) != null) null else addresses(body).lastOrNull { it.endsIn(".jpg", ".jpeg", ".png", ".gif", ".webp") }

    private fun body(response: Response): ByteArray? = response.use { r ->
        val src = r.body?.source()
        if (!r.isSuccessful || src == null) return null
        src.request(MAX_BYTES + 1)
        if (src.buffer.size > MAX_BYTES) null else src.buffer.readByteArray()
    }
}

/**
 * Cuts a multipart MJPEG stream into JPEG frames. Each part has headers, a blank line, then the picture: its length
 * comes from `Content-Length` when the part has one, else the picture runs to the next boundary line (`--...`).
 * Anything before the first boundary is ignored; a frame that does not start with the JPEG marker is skipped.
 */
class MjpegReader(private val input: InputStream, private val maxFrame: Int = 4 * 1024 * 1024) {
    /** True right after a frame ended at a boundary line that was already consumed: the next bytes are the part's headers. */
    private var atHeaders = false

    /** The next frame, or null at the end of the stream. */
    fun nextFrame(): ByteArray? {
        while (true) {
            if (!atHeaders) {
                var line = readLine() ?: return null
                while (!line.startsWith("--")) line = readLine() ?: return null
            }
            atHeaders = false
            var length = -1
            while (true) {
                val h = readLine() ?: return null
                if (h.isEmpty()) break
                if (h.startsWith("Content-Length:", true)) length = h.substringAfter(':').trim().toIntOrNull() ?: -1
            }
            val frame = (if (length in 1..maxFrame) readExactly(length) else readToBoundary()) ?: return null
            if (frame.size > 4 && frame[0] == 0xFF.toByte() && frame[1] == 0xD8.toByte()) return frame
        }
    }

    private fun readLine(): String? {
        val sb = StringBuilder()
        while (sb.length < 4096) {
            val c = input.read()
            if (c < 0) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(c.toChar())
        }
        return sb.toString()
    }

    private fun readExactly(n: Int): ByteArray? {
        val buf = ByteArray(n)
        var got = 0
        while (got < n) {
            val r = input.read(buf, got, n - got)
            if (r < 0) return null
            got += r
        }
        return buf
    }

    /** Reads the picture up to a line break followed by `--` (the boundary), consumes that boundary line, and drops the break. */
    private fun readToBoundary(): ByteArray? {
        val out = ByteArrayOutputStream()
        var p1 = -1
        var p2 = -1
        while (out.size() < maxFrame) {
            val c = input.read()
            if (c < 0) return if (out.size() > 0) out.toByteArray() else null
            out.write(c)
            if (c == '-'.code && p1 == '-'.code && p2 == '\n'.code) {
                val b = out.toByteArray()
                var end = b.size - 3
                if (end > 0 && b[end - 1] == '\r'.code.toByte()) end--
                readLine()
                atHeaders = true
                return b.copyOf(end)
            }
            p2 = p1; p1 = c
        }
        return null
    }
}
