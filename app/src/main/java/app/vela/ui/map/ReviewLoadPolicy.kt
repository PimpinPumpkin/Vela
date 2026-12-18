package app.vela.ui.map

/**
 * Decides when a place's reviews fall back to the hidden Google Maps page (~137 Google requests)
 * instead of the one-request review feed. A place tap loads the feed only; the hidden page runs
 * only when the caller needs what the feed could not return.
 */
internal object ReviewLoadPolicy {
    enum class Trigger {
        /** A place was just opened. */
        TAP,
        /** The Reviews tab came into view. */
        TAB,
        /** "More reviews" was tapped and the feed had no next page. */
        MORE,
        /** The place was saved: the offline copy gets a full list if not already scraped. */
        SAVE,
    }

    /** Whether a feed answer is a limited view: its end flag is set after a short, non-empty list
     *  for a place whose own count is higher. */
    fun feedLimited(end: Boolean, got: Int, expected: Int, firstPage: Int): Boolean =
        end && got > 0 && got < minOf(firstPage, expected)

    /** Whether a sparse place that gained listing details after tap (an autocomplete suggestion or
     *  map label) should try the one-request review feed first instead of falling straight through
     *  to the hidden page when the Reviews tab opens. */
    fun tryFeedFirst(
        fullSetting: Boolean,
        nativeReviewFeed: Boolean,
        feedAttempted: Boolean,
        feedEligible: Boolean,
    ): Boolean = !fullSetting && nativeReviewFeed && !feedAttempted && feedEligible

    fun scrape(
        trigger: Trigger,
        fullSetting: Boolean,
        lightGave: Boolean,
        alreadyScraped: Boolean,
        lightLimited: Boolean = false,
        reviewCount: Int? = null,
    ): Boolean {
        if (alreadyScraped) return false
        if (reviewCount == 0 && trigger != Trigger.TAP) return false
        return when (trigger) {
            Trigger.TAP -> fullSetting
            Trigger.TAB -> fullSetting || !lightGave || lightLimited
            Trigger.MORE -> true
            Trigger.SAVE -> true
        }
    }
}
