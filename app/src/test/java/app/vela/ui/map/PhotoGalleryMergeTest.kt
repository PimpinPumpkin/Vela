package app.vela.ui.map

import app.vela.core.model.Photo
import org.junit.Assert.assertEquals
import org.junit.Test

class PhotoGalleryMergeTest {
    private fun p(id: String, cat: String? = null, date: String? = null) = Photo("https://lh3.googleusercontent.com/$id=w400", date, cat)

    @Test fun smallerUntaggedWalkKeepsTheRpcGallery() {
        val shown = (1..10).map { p("r$it") }
        val merged = mergePhotoGallery(shown, listOf(p("w1")))
        assertEquals(10, merged.size - 1)
        assertEquals(shown, merged.take(10))
        assertEquals("https://lh3.googleusercontent.com/w1=w400", merged.last().url)
    }

    @Test fun walkOfTheSamePhotoAddsNothing() {
        val shown = listOf(p("a", date = "2 weeks ago"), p("b"))
        assertEquals(shown, mergePhotoGallery(shown, listOf(Photo("https://lh3.googleusercontent.com/a=w1200"))))
    }

    @Test fun categoryTaggedWalkLeadsAndKeepsRpcExtras() {
        val shown = listOf(p("a"), p("b"), p("c"))
        val walked = listOf(p("a", "Food"))
        val merged = mergePhotoGallery(shown, walked)
        assertEquals(listOf("a", "b", "c"), merged.map { it.url.substringAfterLast('/').substringBefore('=') })
        assertEquals("Food", merged.first().category)
    }

    @Test fun largerWalkLeadsAndDedupesByImageId() {
        val shown = listOf(p("a"), p("z"))
        val walked = listOf(p("a"), p("b"), p("c"))
        assertEquals(listOf("a", "b", "c", "z"), mergePhotoGallery(shown, walked).map { it.url.substringAfterLast('/').substringBefore('=') })
    }

    @Test fun emptySidesPassTheOtherThrough() {
        val x = listOf(p("a"))
        assertEquals(x, mergePhotoGallery(x, emptyList()))
        assertEquals(x, mergePhotoGallery(emptyList(), x))
        assertEquals(emptyList<Photo>(), mergePhotoGallery(emptyList(), emptyList()))
    }

    private fun ids(l: List<Photo>) = l.map { it.url.substringAfterLast('/').substringBefore('=') }

    @Test fun biggerUntaggedWalkDoesNotPushATaggedGalleryBehindIt() {
        val shown = listOf(p("a", "Food", "2 weeks ago"), p("b", "Menu"))
        val walked = (1..5).map { p("w$it") } + p("a")
        val merged = mergePhotoGallery(shown, walked)
        assertEquals(listOf("a", "b"), ids(merged).take(2))
        assertEquals("Food", merged.first().category)
        assertEquals("2 weeks ago", merged.first().postedText)
    }

    @Test fun smallTaggedWalkLeadsAnUntaggedGallery() {
        val shown = (1..12).map { p("r$it") }
        assertEquals("w1", ids(mergePhotoGallery(shown, listOf(p("w1", "Food")))).first())
    }

    @Test fun bothTaggedLargerSetLeads() {
        val shown = (1..12).map { p("r$it", "Food") }
        val walked = listOf(p("w1", "Menu"), p("w2", "Menu"))
        assertEquals(ids(shown) + ids(walked), ids(mergePhotoGallery(shown, walked)))
    }

    @Test fun duplicateFillsMissingDateAndCategory() {
        val shown = listOf(p("a"), p("b"))
        val walked = listOf(p("a", "Food", "a month ago"), p("c"), p("d"))
        val merged = mergePhotoGallery(shown, walked)
        assertEquals(listOf("a", "c", "d", "b"), ids(merged))
        assertEquals("Food", merged.first().category)
        assertEquals("a month ago", merged.first().postedText)
    }

    @Test fun duplicateNeverOverwritesTheFirstEntry() {
        val shown = listOf(p("a", "Food", "2 weeks ago"))
        val walked = listOf(p("a", "Menu", "a year ago"), p("b", "Menu"))
        val merged = mergePhotoGallery(shown, walked)
        assertEquals("Menu", merged.first().category)
        assertEquals("a year ago", merged.first().postedText)
    }

    @Test fun sameImageOnAnotherShardIsOneEntry() {
        val shown = listOf(Photo("https://lh5.googleusercontent.com/p/AF1QipXYZ=w408-h306-k-no"))
        val walked = listOf(Photo("https://lh3.googleusercontent.com/p/AF1QipXYZ=s1360-w1360-h1020", null, "Food"))
        val merged = mergePhotoGallery(shown, walked)
        assertEquals(1, merged.size)
        assertEquals("Food", merged.single().category)
    }
}
