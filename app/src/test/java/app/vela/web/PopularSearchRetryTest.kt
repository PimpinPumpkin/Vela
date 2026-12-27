package app.vela.web

import app.vela.core.model.PlaceDetails
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** A remembered "no popular times" ends the Search step; only a real miss earns the "name city" retry. */
class PopularSearchRetryTest {
    private fun asked(first: SearchAnswer, short: String? = "Market Davis"): List<Pair<String, Boolean>> {
        val calls = mutableListOf<Pair<String, Boolean>>()
        runBlocking {
            searchWithRetry("Market 1451 W Covell Blvd", short) { q, retry ->
                calls += q to retry
                if (retry) SearchAnswer() else first
            }
        }
        return calls
    }

    @Test fun aKeptNoneAsksNothingMore() {
        assertEquals(1, asked(SearchAnswer(keptNone = true)).size)
    }

    @Test fun aRefusalOrAClosedCardAsksNothingMore() {
        assertEquals(1, asked(SearchAnswer(refused = true)).size)
        assertEquals(1, asked(SearchAnswer(gone = true)).size)
    }

    @Test fun aFoundWeekAsksNothingMore() {
        assertEquals(1, asked(SearchAnswer(PlaceDetails())).size)
    }

    @Test fun aRealMissRetriesOnceWithTheShortQuery() {
        assertEquals(listOf("Market 1451 W Covell Blvd" to false, "Market Davis" to true), asked(SearchAnswer()))
    }

    @Test fun noShorterQueryMeansNoRetry() {
        assertEquals(1, asked(SearchAnswer(), short = null).size)
    }

    @Test fun aPageIsAboutThePlaceUnderAnySpellingOfItsId() {
        val fid = "0x0000809ad0f4:0x00000001b2c3d4e5"
        assertEquals(listOf(fid, "0x809ad0f4:0x1b2c3d4e5", "7294145765"), featureIdTokens(fid))
        assertEquals(true, popularPageMatchesPlace("<a data-fid=\"0x809AD0F4:0x1B2C3D4E5\">", fid))
        assertEquals(true, popularPageMatchesPlace("ludocid=7294145765&x", fid))
        assertEquals(false, popularPageMatchesPlace("another place", fid))
        assertEquals(true, popularPageMatchesPlace("any page", null))
    }
}
