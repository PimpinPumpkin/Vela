package app.vela.core.phototext

import app.vela.core.placedata.BingTranslator
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * What bing.com's visual search page does with a picture, as pure parsing; [BingPhotoReader] does the talking. An upload
 * answers with the address of its results page, that page holds a session key for every visitor, and the page's own
 * request with that key answers with the picture's text, line by line with boxes, and a translation of each line.
 */
object BingPhoto {
    const val HOST = "https://www.bing.com"

    /** The longest side of the picture that is sent. */
    const val MAX_SIDE = 1280

    class Upload(val path: String, val id: String)

    /** The key and page id of one results page. */
    class Session(val key: String, val ig: String)

    /** Lines in photo pixels, and for each its translation and the language Bing took it for ("" unknown). No lines: no text. */
    class Reading(val lines: List<OfflineLine>, val translated: List<String>, val languages: List<String>)

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val ID = Regex("""[?&]bcid=([A-Za-z0-9._*+-]+)""")
    private val KEY = Regex("""skey=([A-Za-z0-9_-]{20,})""")
    private val IG = Regex("""IG:"([A-F0-9]+)"""")

    /** `{"redirectUrl":"/search?q=..&bcid=X.."}`; null for anything else, or a path that would leave Bing. */
    fun parseUpload(reply: String): Upload? {
        val path = (parse(reply) as? JsonObject)?.text("redirectUrl") ?: return null
        if (!path.startsWith("/") || path.startsWith("//")) return null
        val id = ID.find(path)?.groupValues?.get(1) ?: return null
        return Upload(path, id)
    }

    fun parsePage(html: String): Session? {
        val key = KEY.find(html)?.groupValues?.get(1) ?: return null
        return Session(key, IG.find(html)?.groupValues?.get(1).orEmpty())
    }

    fun knowledgeUrl(session: Session): String =
        "$HOST/images/api/custom/knowledge?nbl=1&form=VSSERP&skey=${session.key}" +
            (if (session.ig.isEmpty()) "" else "&IG=${session.ig}") + "&IID=vserpgen&SFX=1&ajaxreq=1"

    /** The page's form field: read the text of picture [id] and put it into [target]. */
    fun knowledgeRequest(id: String, target: String): String = buildJsonObject {
        putJsonObject("imageInfo") { put("imageInsightsToken", "bcid_$id") }
        putJsonObject("knowledgeRequest") {
            putJsonArray("invokedSkills") { add("OCR"); add("Translate") }
            putJsonObject("invokedSkillsRequestData") {
                putJsonObject("translateRequest") {
                    put("TargetLanguage", BingTranslator.code(target))
                    put("UserLanguage", BingTranslator.code(target))
                    put("IsLanguageListNeeded", false)
                }
            }
        }
    }.toString()

    /**
     * The reply for a picture of [width] by [height] pixels. Boxes come as shares of the picture. Null when the reply is
     * not an answer to the request, or holds lines and no translation of any.
     */
    fun parseReading(reply: String, width: Int, height: Int): Reading? {
        val top = parse(reply) as? JsonObject ?: return null
        if (top.text("_type") != "ImageKnowledge") return null
        val actions = (top["tags"] as? JsonArray ?: return null)
            .flatMap { ((it as? JsonObject)?.get("actions") as? JsonArray).orEmpty() }
            .filterIsInstance<JsonObject>()
        fun data(type: String) = actions.filter { it.text("actionType") == type }.mapNotNull { it["data"] as? JsonObject }
        val read = data("TextRecognition")
            .flatMap { (it["regions"] as? JsonArray).orEmpty() }
            .flatMap { ((it as? JsonObject)?.get("lines") as? JsonArray).orEmpty() }
            .filterIsInstance<JsonObject>()
        val translations = data("TranslateResult").flatMap { (it["lines"] as? JsonArray).orEmpty() }.filterIsInstance<JsonObject>()
        val byBox = HashMap<String, JsonObject>()
        for (t in translations) corners(t)?.let { byBox[it.joinToString()] = t }
        val lines = ArrayList<OfflineLine>()
        val translated = ArrayList<String>()
        val languages = ArrayList<String>()
        for (line in read) {
            val text = line.text("text")?.takeIf { it.isNotBlank() } ?: continue
            val c = corners(line) ?: continue
            val t = byBox[c.joinToString()]
            lines += OfflineLine(text, FloatArray(8) { c[it] * if (it % 2 == 0) width else height }, 1f)
            translated += t?.text("text").orEmpty()
            languages += (t?.get("detectedLanguageInfo") as? JsonObject)?.text("detectedLanguage").orEmpty()
        }
        if (lines.isNotEmpty() && translated.all { it.isBlank() }) return null
        return Reading(lines, translated, languages)
    }

    /** Top-left, top-right, bottom-right, bottom-left as x, y pairs, or null. */
    private fun corners(line: JsonObject): List<Float>? {
        val box = line["boundingBox"] as? JsonObject ?: return null
        return listOf("topLeft", "topRight", "bottomRight", "bottomLeft").flatMap { name ->
            val p = box[name] as? JsonObject ?: return null
            listOf("x", "y").map { (p[it] as? JsonPrimitive)?.floatOrNull ?: return null }
        }
    }

    private fun parse(s: String): JsonElement? = runCatching { json.parseToJsonElement(s) }.getOrNull()

    private fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull
}
