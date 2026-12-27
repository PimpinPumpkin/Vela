package app.vela.core.phototext

import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * The offline photo translation add-on: what can be downloaded, from where, and how each file is checked.
 * Nothing here ships model bytes; the app downloads the files listed in [OfflinePhotoManifest.DEFAULT_JSON]
 * into its own folder and verifies every one by size and SHA-256 before the pack counts as installed.
 */
@Serializable
data class OfflineAddonFile(
    /** Where the file lives under the add-on folder, shared between packs when two packs list the same path. */
    val path: String,
    val url: String,
    /** Size and SHA-256 of the file AS STORED (after gunzip when [gzip] is set). */
    val size: Long,
    val sha256: String,
    /** The URL serves a gzip stream that is unpacked while it downloads. */
    val gzip: Boolean = false,
    /** Bytes on the wire, for the progress bar; 0 = same as [size]. */
    val downloadSize: Long = 0,
)

@Serializable
data class OfflineAddonPack(
    val id: String,
    /** "reader" (the text reader, required) or "translator" (one language pair). */
    val kind: String,
    val label: String,
    /** Translator packs: source and target language codes. */
    val from: String = "",
    val to: String = "",
    /** Translator packs: the reader scripts this pack can translate (see [OfflineScript]). */
    val scripts: List<String> = emptyList(),
    val license: String = "",
    val files: List<OfflineAddonFile>,
) {
    val isReader: Boolean get() = kind == KIND_READER
    val isTranslator: Boolean get() = kind == KIND_TRANSLATOR
    /** The reader model a language pack brings for a script the base reader cannot write, when it brings one. */
    val readerFile: OfflineAddonFile? get() = if (isTranslator) files.firstOrNull { it.path.startsWith("reader-") } else null
    val sizeBytes: Long get() = files.sumOf { it.size }
    val downloadBytes: Long get() = files.sumOf { if (it.downloadSize > 0) it.downloadSize else it.size }

    companion object {
        const val KIND_READER = "reader"
        const val KIND_TRANSLATOR = "translator"
    }
}

@Serializable
data class OfflineAddonManifest(val version: Int, val packs: List<OfflineAddonPack>) {
    val reader: OfflineAddonPack? get() = packs.firstOrNull { it.isReader }
    val translators: List<OfflineAddonPack> get() = packs.filter { it.isTranslator }
    fun pack(id: String): OfflineAddonPack? = packs.firstOrNull { it.id == id }
}

object OfflinePhotoManifest {
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Parses a manifest; null on malformed JSON or on a manifest that would be unsafe to act on (a path that climbs
     * out of the add-on folder, a non-https URL, a missing checksum, or no reader), so a bad edit can never write
     * outside the folder or install an unchecked file.
     */
    fun parse(text: String): OfflineAddonManifest? {
        val m = runCatching { json.decodeFromString(OfflineAddonManifest.serializer(), text) }.getOrNull() ?: return null
        if (m.reader == null) return null
        return if (m.packs.all { safePack(it) }) m else null
    }

    private fun safePack(p: OfflineAddonPack): Boolean =
        p.id.isNotBlank() && p.files.isNotEmpty() && (p.isReader || p.isTranslator) &&
            p.files.all { f ->
                safePath(f.path) && f.url.startsWith("https://") && f.size > 0 &&
                    f.sha256.length == 64 && f.sha256.all { it in '0'..'9' || it in 'a'..'f' }
            }

    /** The packs of a [CATALOG_RESOURCE]-shaped list (a JSON array of packs, unique ids); null when any entry would be unsafe to act on. */
    fun parsePacks(text: String): List<OfflineAddonPack>? {
        val packs = runCatching { json.decodeFromString(ListSerializer(OfflineAddonPack.serializer()), text) }.getOrNull() ?: return null
        return if (packs.isNotEmpty() && packs.all { safePack(it) } && packs.map { it.id }.toSet().size == packs.size) packs else null
    }

    /** A relative path made of plain segments: no "..", no leading slash, no backslash. */
    fun safePath(path: String): Boolean =
        path.isNotBlank() && !path.startsWith("/") && '\\' !in path &&
            path.split('/').all { it.isNotEmpty() && it != "." && it != ".." }

    /** The parsed built-in base manifest: the text reader and the Japanese pair. */
    val default: OfflineAddonManifest by lazy { requireNotNull(parse(DEFAULT_JSON)) { "built-in manifest is invalid" } }

    /** The language packs beyond [default]: a JSON array of packs in a resource (the list is too long for a string constant). */
    const val CATALOG_RESOURCE = "/app/vela/core/data/offline-photo-packs.json"

    /**
     * The whole catalog the app offers: [default] plus every pack in [CATALOG_RESOURCE]. SCOPE RULE: a pack is listed only when a
     * reader can output its script. The base reader writes Latin letters with every accent of these languages, Han and kana. A pack
     * in another script lists that script's PP-OCRv5 reader (Apache-2.0) among its files, shared between the packs of the script.
     * Left out: Hebrew, Bengali, Gujarati and Malayalam (no PP-OCR reader), Vietnamese (no reader writes its accents), Urdu and
     * Kannada (their readers misread most names), and Traditional Chinese (two vocabulary files, which the loader does not carry).
     * A missing or unsafe resource leaves the base manifest, never a crash.
     */
    val catalog: OfflineAddonManifest by lazy {
        val extra = runCatching {
            OfflinePhotoManifest::class.java.getResourceAsStream(CATALOG_RESOURCE)?.use { parsePacks(it.readBytes().toString(Charsets.UTF_8)) }
        }.getOrNull().orEmpty()
        val known = default.packs.map { it.id }.toSet()
        default.copy(packs = default.packs + extra.filter { it.id !in known })
    }

    /**
     * THE ONE PLACE the download URLs live. Current homes (all public, fetched unchanged by the measurement jobs):
     * the reader from RapidAI's ModelScope mirror of PaddleOCR PP-OCRv6 (Apache-2.0, the URLs rapidocr 3.10.0 itself
     * pins, same SHA-256), the translation engine from the npm package @browsermt/bergamot-translator 0.4.9 via
     * jsDelivr (MPL-2.0), and the Japanese to English model from Mozilla's Firefox Translations bucket (MPL-2.0; the repository
     * mozilla/firefox-translations-models carries the MPL 2.0 LICENSE). Every other language pair is in [CATALOG_RESOURCE] with
     * the same file layout, host and license; its sizes and hashes are the publisher's registry values.
     * A permanent home is a GitHub release on an infrastructure tag; moving there changes only the url fields.
     */
    const val DEFAULT_JSON: String = """
{
  "version": 1,
  "packs": [
    {
      "id": "reader-ppocrv6s",
      "kind": "reader",
      "label": "Text reader",
      "license": "Apache-2.0",
      "files": [
        {"path": "reader/det.onnx", "size": 9929594,
         "sha256": "090f04abcd9d9a7498bc4ebf677e4cb9bdce1fe4197ddb7e529f1ef44e1ff94f",
         "url": "https://www.modelscope.cn/models/RapidAI/RapidOCR/resolve/v3.10.0/onnx/PP-OCRv6/det/PP-OCRv6_det_small.onnx"},
        {"path": "reader/rec.onnx", "size": 21234383,
         "sha256": "6f327246b50388f3c176ae304bd95767ea6dc0c9ae92153ef8cbe210b3c14884",
         "url": "https://www.modelscope.cn/models/RapidAI/RapidOCR/resolve/v3.10.0/onnx/PP-OCRv6/rec/PP-OCRv6_rec_small.onnx"}
      ]
    },
    {
      "id": "mt-ja-en",
      "kind": "translator",
      "label": "Japanese to English",
      "from": "ja", "to": "en",
      "scripts": ["japanese"],
      "license": "MPL-2.0",
      "files": [
        {"path": "engine/translator.js", "size": 30661,
         "sha256": "b46f0ccf834392caf097cf4eed968d72e3ec8a855faaabe1b57bcc5f661994a5",
         "url": "https://cdn.jsdelivr.net/npm/@browsermt/bergamot-translator@0.4.9/translator.js"},
        {"path": "engine/worker/translator-worker.js", "size": 17191,
         "sha256": "90257af9ee0758983501bdce77ca7ec168cd7360d4689298c20a81b0251d6b62",
         "url": "https://cdn.jsdelivr.net/npm/@browsermt/bergamot-translator@0.4.9/worker/translator-worker.js"},
        {"path": "engine/worker/bergamot-translator-worker.js", "size": 80474,
         "sha256": "748b2418418a2ffc6e70721aeb10098d8e6fb589ea156b91f4ae8bc3490d8f7a",
         "url": "https://cdn.jsdelivr.net/npm/@browsermt/bergamot-translator@0.4.9/worker/bergamot-translator-worker.js"},
        {"path": "engine/worker/bergamot-translator-worker.wasm", "size": 5174294,
         "sha256": "95a2b58dd6773bf1b3f345d71f9149928b9f75f4ec9c9064c0b3e42c298671b2",
         "url": "https://cdn.jsdelivr.net/npm/@browsermt/bergamot-translator@0.4.9/worker/bergamot-translator-worker.wasm"},
        {"path": "ja-en/model.bin", "size": 43977787, "gzip": true, "downloadSize": 32577435,
         "sha256": "3a603e20bfe1be86071913f9e23ab5129075bc0a8490151020ac4821e4f17302",
         "url": "https://storage.googleapis.com/moz-fx-translations-data--303e-prod-translations-data/models/ja-en/cjk_retrain_base-memory_NLRJLD_pQFyrvgKtbie2nA/exported/model.jaen.intgemm.alphas.bin.gz"},
        {"path": "ja-en/lex.bin", "size": 9348172, "gzip": true, "downloadSize": 4819610,
         "sha256": "525f412f0d210536c2933c78ae395fa0bf2b5ee6cc5dda61ebc2e79410ebaee4",
         "url": "https://storage.googleapis.com/moz-fx-translations-data--303e-prod-translations-data/models/ja-en/cjk_retrain_base-memory_NLRJLD_pQFyrvgKtbie2nA/exported/lex.50.50.jaen.s2t.bin.gz"},
        {"path": "ja-en/vocab.spm", "size": 1443222, "gzip": true, "downloadSize": 746616,
         "sha256": "5cb217758bae05877bb3f0c2f612e4e7c1e4cb03c10db11f4a47098d7ae62919",
         "url": "https://storage.googleapis.com/moz-fx-translations-data--303e-prod-translations-data/models/ja-en/cjk_retrain_base-memory_NLRJLD_pQFyrvgKtbie2nA/exported/vocab.jaen.spm.gz"}
      ]
    }
  ]
}
"""
}

/** Size and SHA-256 checks for downloaded add-on files. */
object OfflineChecksum {
    fun sha256Hex(input: InputStream): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            md.update(buf, 0, n)
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** True only when the file exists with exactly the listed size and hash. The size is checked first: it is free. */
    fun matches(file: File, expected: OfflineAddonFile): Boolean =
        file.isFile && file.length() == expected.size &&
            runCatching { file.inputStream().use { sha256Hex(it) } }.getOrNull() == expected.sha256
}
