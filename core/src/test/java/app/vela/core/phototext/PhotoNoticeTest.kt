package app.vela.core.phototext

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a press of Translate asks the user to download, over the packs Vela ships a list of. */
class PhotoNoticeTest {
    private val all = OfflinePhotoManifest.catalog
    private val reader = all.reader!!.id
    private fun missing(installed: Set<String>, script: OfflineScript?, target: String = "en", hint: LanguageHint = LanguageHint.NONE) =
        PhotoNotices.missing(all, installed, script, target, hint)
    private fun pack(from: String) = all.translators.first { it.from == from && it.to == "en" }.id

    @Test fun theTextReaderComesFirst() {
        assertEquals(PhotoNotice(reader), missing(emptySet(), null))
        assertEquals(PhotoNotice(reader), missing(setOf(pack("ja")), OfflineScript.JAPANESE))
    }

    @Test fun beforeThePhotoIsReadTheReaderIsEnough() {
        assertNull(missing(setOf(reader), null))
    }

    @Test fun thePackOfThePhotosOwnLanguageIsAskedFor() {
        assertEquals(PhotoNotice(pack("ja")), missing(setOf(reader), OfflineScript.JAPANESE))
        assertEquals(PhotoNotice(pack("de")), missing(setOf(reader), OfflineScript.LATIN, hint = LanguageHint(null, listOf("de"), emptyList())))
        assertNull(missing(setOf(reader, pack("ja")), OfflineScript.JAPANESE))
    }

    @Test fun aLanguageWithoutAPackSaysWhichOnesThereAre() {
        val n = missing(setOf(reader), OfflineScript.JAPANESE, target = "kmr")!!
        assertNull(n.packId)
        assertTrue(n.covers.isNotEmpty())
    }
}
