package app.vela.core.data.google

import app.vela.core.data.MapDataSource
import app.vela.core.data.MockMapDataSource
import app.vela.core.data.google.parse.PhotoChip
import app.vela.core.data.google.parse.PhotoPage
import app.vela.core.data.google.parse.SearchPhotosParser
import app.vela.core.model.Photo
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** One request for a place's tabs and one per tab, kept for the session. */
class PhotoTabRepositoryTest {
    private class Fake(var chips: List<PhotoChip>? = null, var page: PhotoPage? = null) {
        var chipCalls = 0
        val pageCalls = ArrayList<Triple<String, String, String>>()
        val source: MapDataSource = object : MapDataSource by MockMapDataSource() {
            override suspend fun photoChips(featureId: String): List<PhotoChip>? { chipCalls++; return chips }
            override suspend fun searchPhotoPage(featureId: String, pageToken: String, filter: String): PhotoPage? {
                pageCalls += Triple(featureId, filter, pageToken); return page
            }
        }
    }

    private val menuChip = PhotoChip(SearchPhotosParser.FILTER_MENU, "Menu", "https://lh3.googleusercontent.com/m", false)
    private val dish = PhotoChip("Cg0qCS9tLzA0ZG5yajAL", "Fried rice", "https://lh3.googleusercontent.com/d", true)
    private val noThumb = PhotoChip("Cg0qCS9tLzAxZG5yajAL", "Tea", null, true)
    private val page = PhotoPage(listOf(Photo("https://lh3.googleusercontent.com/p1")), "NEXT")

    @Test fun `chips are asked once per place and kept`() = runBlocking {
        val f = Fake(chips = listOf(menuChip, dish))
        val repo = PhotoTabRepository(f.source)
        assertEquals(2, repo.chips("0x1:0x2")!!.size)
        assertEquals(2, repo.chips("0x1:0x2")!!.size)
        assertEquals(1, f.chipCalls)
        repo.chips("0x3:0x4")
        assertEquals(2, f.chipCalls)
        assertEquals(2, repo.requests)
    }

    @Test fun `an empty answer is an answer and is kept`() = runBlocking {
        val f = Fake(chips = emptyList())
        val repo = PhotoTabRepository(f.source)
        assertEquals(emptyList<PhotoChip>(), repo.chips("0x1:0x2"))
        repo.chips("0x1:0x2")
        assertEquals(1, f.chipCalls)
    }

    @Test fun `a failure is not kept but not retried for a minute`() = runBlocking {
        var t = 1_000L
        val f = Fake(chips = null)
        val repo = PhotoTabRepository(f.source) { t }
        assertNull(repo.chips("0x1:0x2"))
        assertNull(repo.chips("0x1:0x2"))
        assertEquals(1, f.chipCalls)
        t += PhotoTabRepository.RETRY_AFTER_MS + 1
        f.chips = listOf(menuChip)
        assertNotNull(repo.chips("0x1:0x2"))
        assertEquals(2, f.chipCalls)
    }

    @Test fun `the first menu page is kept and later pages are asked each time`() = runBlocking {
        val f = Fake(page = page)
        val repo = PhotoTabRepository(f.source)
        assertEquals("NEXT", repo.tabPhotos("0x1:0x2", SearchPhotosParser.FILTER_MENU)!!.nextToken)
        repo.tabPhotos("0x1:0x2", SearchPhotosParser.FILTER_MENU)
        assertEquals(1, f.pageCalls.size)
        assertEquals(Triple("0x1:0x2", SearchPhotosParser.FILTER_MENU, ""), f.pageCalls[0])
        repo.tabPhotos("0x1:0x2", SearchPhotosParser.FILTER_MENU, "NEXT")
        repo.tabPhotos("0x1:0x2", SearchPhotosParser.FILTER_MENU, "NEXT")
        assertEquals(3, f.pageCalls.size)
        assertEquals("NEXT", f.pageCalls[2].third)
    }

    @Test fun `each tab has its own first page`() = runBlocking {
        val f = Fake(page = page)
        val repo = PhotoTabRepository(f.source)
        repo.tabPhotos("0x1:0x2", "CgIgARICGAI=")
        repo.tabPhotos("0x1:0x2", SearchPhotosParser.FILTER_MENU)
        repo.tabPhotos("0x1:0x2", "CgIgARICGAI=")
        assertEquals(2, f.pageCalls.size)
    }

}
