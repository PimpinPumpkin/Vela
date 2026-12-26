package app.vela.core.phototext

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflinePhotoManifestTest {
    private val sha = "a".repeat(64)

    private fun manifest(path: String = "reader/det.onnx", url: String = "https://example.org/det.onnx", hash: String = sha) = """
        {"version": 1, "packs": [
          {"id": "r", "kind": "reader", "label": "Reader", "files": [
            {"path": "$path", "url": "$url", "size": 3, "sha256": "$hash"}]},
          {"id": "t", "kind": "translator", "label": "JA", "from": "ja", "to": "en", "scripts": ["japanese"],
           "files": [{"path": "ja-en/model.bin", "url": "https://example.org/m.gz", "size": 10, "gzip": true,
                      "downloadSize": 4, "sha256": "$sha"}],
           "future": "ignored"}
        ]}
    """

    @Test fun builtInManifestParses() {
        val m = OfflinePhotoManifest.default
        val reader = m.reader!!
        assertEquals(2, reader.files.size)
        assertEquals(31_163_977L, reader.sizeBytes)
        val ja = m.translators.single()
        assertEquals("ja", ja.from); assertEquals("en", ja.to)
        assertTrue(OfflineScript.JAPANESE.id in ja.scripts)
        // Engine (5.30 MB) plus the Japanese to English model files (54.77 MB).
        assertEquals(60_071_801L, ja.sizeBytes)
        assertTrue(m.packs.flatMap { it.files }.all { it.url.startsWith("https://") })
    }

    @Test fun parsesPairsAsDataAndIgnoresUnknownKeys() {
        val m = OfflinePhotoManifest.parse(manifest())!!
        assertEquals(listOf("r", "t"), m.packs.map { it.id })
        val f = m.pack("t")!!.files.single()
        assertTrue(f.gzip)
        assertEquals(4L, m.pack("t")!!.downloadBytes)
        assertEquals(10L, m.pack("t")!!.sizeBytes)
    }

    @Test fun rejectsUnsafeOrUncheckedEntries() {
        assertNull(OfflinePhotoManifest.parse(manifest(path = "../escape.onnx")))
        assertNull(OfflinePhotoManifest.parse(manifest(path = "/abs.onnx")))
        assertNull(OfflinePhotoManifest.parse(manifest(url = "http://example.org/det.onnx")))
        assertNull(OfflinePhotoManifest.parse(manifest(hash = "abc")))
        assertNull(OfflinePhotoManifest.parse(manifest(hash = "A".repeat(64))))
        assertNull(OfflinePhotoManifest.parse("not json"))
        assertNull(OfflinePhotoManifest.parse("""{"version": 1, "packs": []}"""))
    }

    @Test fun checksumMatchesOnlyExactSizeAndHash() {
        val dir = Files.createTempDirectory("addon").toFile()
        try {
            val f = File(dir, "x.bin").apply { writeText("abc") }
            // SHA-256("abc")
            val good = OfflineAddonFile("x.bin", "https://e/x", 3, "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
            assertTrue(OfflineChecksum.matches(f, good))
            assertFalse(OfflineChecksum.matches(f, good.copy(size = 4)))
            assertFalse(OfflineChecksum.matches(f, good.copy(sha256 = sha)))
            assertFalse(OfflineChecksum.matches(File(dir, "missing"), good))
        } finally {
            dir.deleteRecursively()
        }
    }
}
