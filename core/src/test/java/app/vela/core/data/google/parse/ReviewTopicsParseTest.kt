package app.vela.core.data.google.parse

import app.vela.core.model.ReviewTopic
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The topics of a place's reviews (`reviewTopics`), and the chip texts the reviews page draws for them. */
class ReviewTopicsParseTest {
    private fun entry(topics: String): kotlinx.serialization.json.JsonElement =
        Json.parseToJsonElement("[$topics]")

    private fun topic(label: String, mentions: String) = "[[\"/m/0\"],\"$label\",null,[null,null,null,null,$mentions,0,1],null,\"x\"]"

    @Test fun labelsAndMentionCountsAreRead() {
        val e = entry(listOf(topic("patio", "80"), topic("cold brew", "32"), topic("pastries", "7")).joinToString(","))
        assertEquals(
            listOf(ReviewTopic("patio", 80), ReviewTopic("cold brew", 32), ReviewTopic("pastries", 7)),
            SearchParser.reviewTopicsOf(e),
        )
    }

    @Test fun blankLabelsAndRepeatsAreDroppedAndAnUnreadableCountIsNull() {
        val e = entry(listOf(topic("patio", "80"), topic("  ", "9"), topic("Patio", "5"), topic("tea", "null"), topic("pie", "-3")).joinToString(","))
        assertEquals(
            listOf(ReviewTopic("patio", 80), ReviewTopic("tea", null), ReviewTopic("pie", null)),
            SearchParser.reviewTopicsOf(e),
        )
    }

    @Test fun nodeWithoutTheBlockGivesNoTopics() {
        assertTrue(SearchParser.reviewTopicsOf(null).isEmpty())
        assertTrue(SearchParser.reviewTopicsOf(Json.parseToJsonElement("[1,2,3]")).isEmpty())
    }

    @Test fun chipTextsAreReadWithAndWithoutACount() {
        assertEquals(
            listOf(ReviewTopic("wait time", 139), ReviewTopic("potato dumplings", 1050), ReviewTopic("gluten free", null)),
            ReviewTopic.ofChips(listOf("wait time 139", "potato dumplings ×1,050", " gluten free ", "Wait time 12", "24")),
        )
    }
}
