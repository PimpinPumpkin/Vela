package app.vela.ui.map

import app.vela.ui.map.ReviewLoadPolicy.Trigger
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReviewLoadPolicyTest {
    private fun scrape(t: Trigger, full: Boolean = false, light: Boolean = false, done: Boolean = false, limited: Boolean = false) =
        ReviewLoadPolicy.scrape(t, full, light, done, limited)

    @Test fun aTapNeverScrapesUnlessTheFullLoadSettingIsOn() {
        assertFalse(scrape(Trigger.TAP))
        assertFalse(scrape(Trigger.TAP, light = false))
        assertTrue(scrape(Trigger.TAP, full = true))
    }

    @Test fun theReviewsTabScrapesOnlyWhenTheFeedGaveNothing() {
        assertFalse(scrape(Trigger.TAB, light = true))
        assertTrue(scrape(Trigger.TAB, light = false))
        assertTrue(scrape(Trigger.TAB, full = true, light = true))
    }

    @Test fun moreReviewsScrapesWhenTheFeedHasNoNextPage() {
        assertTrue(scrape(Trigger.MORE, light = false))
        // The feed gave its first page but has no next one: the page is the only way to more.
        assertTrue(scrape(Trigger.MORE, light = true))
        assertFalse(scrape(Trigger.MORE, light = true, done = true))
    }

    @Test fun savingAPlaceScrapesWhateverTheFeedGave() {
        assertTrue(scrape(Trigger.SAVE, light = true))
        assertTrue(scrape(Trigger.SAVE, light = false))
    }

    @Test fun aPageThatAlreadyRanForThePlaceIsNotRunAgain() {
        for (t in Trigger.values()) assertFalse("$t", scrape(t, full = true, light = false, done = true))
    }

    @Test fun openingTheTabScrapesOnceForALimitedViewList() {
        assertTrue(scrape(Trigger.TAB, light = true, limited = true))
        assertFalse(scrape(Trigger.TAB, light = true, limited = true, done = true))
    }

    @Test fun aLimitedViewListNeverScrapesOnATap() {
        assertFalse(scrape(Trigger.TAP, light = true, limited = true))
    }

    @Test fun aPlaceThatHasNoReviewsIsNeverScrapedForTabSaveOrMore() {
        for (t in listOf(Trigger.TAB, Trigger.SAVE, Trigger.MORE))
            assertFalse(ReviewLoadPolicy.scrape(t, false, false, false, false, reviewCount = 0))
        assertTrue(ReviewLoadPolicy.scrape(Trigger.TAB, false, false, false, false, reviewCount = 3))
        assertTrue(ReviewLoadPolicy.scrape(Trigger.TAB, false, false, false, false, reviewCount = null))
    }

    @Test fun feedLimitedDetectsShortEndedLists() {
        assertTrue(ReviewLoadPolicy.feedLimited(end = true, got = 5, expected = 200, firstPage = 10))
        assertFalse(ReviewLoadPolicy.feedLimited(end = false, got = 5, expected = 200, firstPage = 10))
        assertFalse(ReviewLoadPolicy.feedLimited(end = true, got = 5, expected = 5, firstPage = 10))
        assertFalse(ReviewLoadPolicy.feedLimited(end = true, got = 10, expected = 200, firstPage = 10))
        assertFalse(ReviewLoadPolicy.feedLimited(end = true, got = 0, expected = 200, firstPage = 10))
    }

    @Test fun tryFeedFirstRunsFeedForEnrichedSuggestionsBeforeScraping() {
        assertTrue(ReviewLoadPolicy.tryFeedFirst(fullSetting = false, nativeReviewFeed = true, feedAttempted = false, feedEligible = true))
        assertFalse(ReviewLoadPolicy.tryFeedFirst(fullSetting = true, nativeReviewFeed = true, feedAttempted = false, feedEligible = true))
        assertFalse(ReviewLoadPolicy.tryFeedFirst(fullSetting = false, nativeReviewFeed = false, feedAttempted = false, feedEligible = true))
        assertFalse(ReviewLoadPolicy.tryFeedFirst(fullSetting = false, nativeReviewFeed = true, feedAttempted = true, feedEligible = true))
        assertFalse(ReviewLoadPolicy.tryFeedFirst(fullSetting = false, nativeReviewFeed = true, feedAttempted = false, feedEligible = false))
    }
}
