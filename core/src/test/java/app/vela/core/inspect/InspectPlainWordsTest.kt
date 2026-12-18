package app.vela.core.inspect

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The grade words and authority names the sheet shows are plain English: no Norwegian, Danish, Finnish or Dutch word of the old labels. */
class InspectPlainWordsTest {
    private val banned = listOf(
        "smilefjes", "strekmunn", "sur munn", "ingen anm", "indsk", "påbud", "bødeforel", "mattilsynet", "fødevarestyrelsen",
        "oivallinen", "hyvä", "korjattavaa", "huono", "oivakartta", "voldoet", "verbeterpunten",
    )

    private fun clean(label: String, what: String) {
        val l = label.lowercase()
        for (w in banned) assertTrue("$what: \"$label\" holds \"$w\"", w !in l)
    }

    @Test fun bulkFeedsShowEnglishWordsAndAuthorities() {
        for (d in InspectionBulkFeeds.all) {
            clean(d.authority, d.id)
            for ((_, v) in d.scale) clean(v.second, d.id)
        }
        val no = InspectionBulkFeeds.all.first { it.id == "no-smilefjes" }
        assertEquals(listOf("Smiley: happy face", "Smiley: happy face", "Smiley: straight face", "Smiley: sad face"), no.scale.toSortedMap().values.map { it.second })
        val dk = InspectionBulkFeeds.all.first { it.id == "dk-smiley" }
        assertEquals(
            listOf("Smiley 1: no remarks", "Smiley 2: warning", "Smiley 3: order to fix", "Smiley 4: fine or police report"),
            dk.scale.toSortedMap().values.map { it.second },
        )
    }

    @Test fun finnishGradesAreEnglish() {
        val text = javaClass.getResource("/inspect/oivakartta_helsinki.json")!!.readText()
        val list = OivakarttaSource(InspectionHttp { throw InspectionFetchException("no network") }).parse(Json.parseToJsonElement(text))
        assertTrue(list.isNotEmpty())
        for ((_, r) in list) {
            clean(r.authority, "fi authority")
            clean(r.headline, "fi headline")
            r.history.forEach { clean(it.result, "fi history") }
            assertTrue(r.headline, r.headline in setOf("Excellent", "Good", "Needs fixing", "Poor"))
        }
    }

    @Test fun authorityTableNamesAreEnglishFirst() {
        for (a in InspectionAuthorities.all) clean(a.authority, a.id)
    }
}
