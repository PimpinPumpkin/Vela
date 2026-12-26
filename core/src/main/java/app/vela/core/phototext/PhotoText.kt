package app.vela.core.phototext

import java.io.File
import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

@Serializable
enum class PhotoTextAlignment { LEFT, RIGHT, CENTER }

/** A rotated box in 0..1 image coordinates. The angle is degrees clockwise. */
@Serializable
data class PhotoQuad(
    val centerX: Float,
    val centerY: Float,
    val width: Float,
    val height: Float,
    val angleDegrees: Float,
) {
    val left: Float get() = centerX - width / 2f
    val top: Float get() = centerY - height / 2f
    val right: Float get() = centerX + width / 2f
    val bottom: Float get() = centerY + height / 2f
}

@Serializable
data class PhotoLine(
    val quad: PhotoQuad,
    val original: String,
    val translated: String,
    val textColorArgb: Long,
    val backgroundColorArgb: Long,
    val alignment: PhotoTextAlignment,
    val sampledBackgroundArgb: Long? = null,
    val sampledGradientEndArgb: Long? = null,
    /** Index of the OCR paragraph (block) this line belongs to; -1 when unknown. A wrapped sentence shares one id. */
    val paragraph: Int = -1,
    /** Mean horizontal length of the line's ink runs in photo pixels (stroke width proxy); 0 when not measured. */
    val inkRunPx: Float = 0f,
    /** Mean gap between letters as a share of the line height (letter spacing proxy); 0 when not measured. */
    val letterGap: Float = 0f,
    /** The language of this line when it is known on its own, else empty. */
    val sourceLanguage: String = "",
    /** The reading of this line's prices is not to be relied on ([PhotoCents]). */
    val unsure: Boolean = false,
)

/** The text of one photo, line by line, with its translation. */
@Serializable
data class PhotoText(
    val lines: List<PhotoLine>,
    val sourceLanguage: String,
    val targetLanguage: String,
)

/** A photo whose text is already in the reader's language: its lines, with no translation. */
fun PhotoText.asSameLanguage(): PhotoText = copy(lines = lines.map { it.copy(translated = "") })

/** True for a result made by [asSameLanguage]. */
val PhotoText.isSameLanguageOnly: Boolean get() = lines.isNotEmpty() && lines.all { it.translated.isBlank() }

object PhotoLanguages {
    /** Whether two language tags name the same language ("en", "en-US"). An unknown one matches nothing. */
    fun match(source: String, target: String): Boolean = primary(source).let { it.isNotEmpty() && it == primary(target) }

    /** The language part of [tag], "en" without one. */
    fun of(tag: String?): String = primary(tag.orEmpty()).ifEmpty { "en" }

    private fun primary(tag: String): String = tag.trim().lowercase().substringBefore('-').substringBefore('_')
}

/**
 * Translated photos, in memory and in one file under the cache folder, so a photo opened again is not read again. A
 * photo is filed under a hash of its address and the two languages, never under the address itself. [explicit] is the
 * source language the user picked, empty when the app chose. The least recently used go first past [max].
 */
class PhotoTextStore(private val file: File, private val max: Int = 200) {
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = MapSerializer(String.serializer(), PhotoText.serializer())
    private var rows: LinkedHashMap<String, PhotoText>? = null

    @Synchronized fun get(url: String, target: String, explicit: String = ""): PhotoText? = load()[key(url, target, explicit)]

    @Synchronized fun put(url: String, target: String, explicit: String, value: PhotoText) {
        val m = load()
        m[key(url, target, explicit)] = value
        while (m.size > max) m.remove(m.keys.first())
        runCatching {
            file.parentFile?.mkdirs()
            val part = File(file.path + ".part")
            part.writeText(json.encodeToString(serializer, m))
            if (!part.renameTo(file)) { file.delete(); part.renameTo(file) }
        }
    }

    /** Off the main thread: the first call reads the file. One that does not read is deleted. */
    private fun load(): LinkedHashMap<String, PhotoText> = rows ?: LinkedHashMap<String, PhotoText>(16, 0.75f, true).also { m ->
        if (file.isFile) runCatching { m.putAll(json.decodeFromString(serializer, file.readText())) }.onFailure { file.delete() }
        rows = m
    }

    private fun key(url: String, target: String, explicit: String): String =
        MessageDigest.getInstance("SHA-256").digest("$url\n$target\n$explicit".toByteArray()).take(16).joinToString("") { "%02x".format(it) }
}

/** Translated lines of text, kept like [PhotoTextStore]: one file under the cache folder, each line filed under a hash of it and the language. */
class TranslatedLines(private val file: File, private val max: Int = 2_000) {
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = MapSerializer(String.serializer(), String.serializer())
    private var rows: LinkedHashMap<String, String>? = null

    /** Off the main thread, as [putAll]: the first call reads the file. */
    @Synchronized fun get(line: String, to: String): String? = load()[key(line, to)]

    @Synchronized fun putAll(lines: List<Pair<String, String>>, to: String) {
        if (lines.isEmpty()) return
        val m = load()
        for ((line, value) in lines) m[key(line, to)] = value
        while (m.size > max) m.remove(m.keys.first())
        runCatching {
            file.parentFile?.mkdirs()
            val part = File(file.path + ".part")
            part.writeText(json.encodeToString(serializer, m))
            if (!part.renameTo(file)) { file.delete(); part.renameTo(file) }
        }
    }

    private fun load(): LinkedHashMap<String, String> = rows ?: LinkedHashMap<String, String>(16, 0.75f, true).also { m ->
        if (file.isFile) runCatching { m.putAll(json.decodeFromString(serializer, file.readText())) }.onFailure { file.delete() }
        rows = m
    }

    private fun key(line: String, to: String): String =
        MessageDigest.getInstance("SHA-256").digest("$to\n${line.trim()}".toByteArray()).take(12).joinToString("") { "%02x".format(it) }
}
