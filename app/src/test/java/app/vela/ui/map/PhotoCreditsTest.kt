package app.vela.ui.map

import app.vela.core.model.Review
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The viewer's "Name · age" credit for a gallery photo that a review also carries. */
class PhotoCreditsTest {
    @After fun reset() = PhotoCredits.clear()

    private fun review(author: String, whenText: String?, vararg photos: String, avatar: String? = null) =
        Review(author = author, authorPhoto = avatar, rating = 5, relativeTime = whenText, text = "ok", photos = photos.toList())

    @Test fun reviewPhotoIsCreditedToItsReviewerWhateverTheShardOrSize() {
        PhotoCredits.addReviews(listOf(review("Ele Campbell", "4 months ago", "https://lh3.googleusercontent.com/p/AF1Q=w300-h300", avatar = "https://lh3.googleusercontent.com/a/x")))
        val c = PhotoCredits.of("https://lh5.googleusercontent.com/p/AF1Q=w1024-h768")!!
        assertEquals("Ele Campbell · 4 months ago", c.caption)
        assertEquals("https://lh3.googleusercontent.com/a/x", c.avatarUrl)
    }

    @Test fun aPhotoNoReviewCarriesHasNoCredit() {
        PhotoCredits.addReviews(listOf(review("A", "1 week ago", "https://lh3.googleusercontent.com/p/one")))
        assertNull(PhotoCredits.caption("https://lh3.googleusercontent.com/p/two=w1024-h768"))
    }

    @Test fun missingAgeGivesTheBareName() {
        PhotoCredits.addReviews(listOf(review("A", null, "https://lh3.googleusercontent.com/p/one")))
        assertEquals("A", PhotoCredits.caption("https://lh3.googleusercontent.com/p/one"))
    }

    @Test fun aFresherLoadReplacesTheStaleAgeAndReviewsWithoutPhotosAreSkipped() {
        PhotoCredits.addReviews(listOf(review("Ele", "2 hours ago", "https://lh3.googleusercontent.com/p/one"), review("Nobody", "x")))
        PhotoCredits.addReviews(listOf(review("Ele", "3 hours ago", "https://lh3.googleusercontent.com/p/one")))
        assertEquals("Ele · 3 hours ago", PhotoCredits.caption("https://lh3.googleusercontent.com/p/one"))
    }

    @Test fun theGalleryDateFillsAMissingAgeAndBlankAuthorsAreRefused() {
        PhotoCredits.addReviews(listOf(review("A", null, "https://lh3.googleusercontent.com/p/one", avatar = " ")))
        val c = PhotoCredits.of("https://lh3.googleusercontent.com/p/one")!!
        assertEquals("A · Jun 2025", c.captionWith("Jun 2025"))
        assertNull(c.avatarUrl)
        PhotoCredits.put("https://lh3.googleusercontent.com/p/two", PhotoCredits.Credit(" ", "1 day ago", null))
        assertNull(PhotoCredits.of("https://lh3.googleusercontent.com/p/two"))
    }
}
