package app.vela.core.indoor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IndoorLevelsTest {
    @Test fun singleValues() {
        assertEquals(listOf("0"), IndoorLevels.parse("0"))
        assertEquals(listOf("-1"), IndoorLevels.parse("-1"))
        assertEquals(listOf("1.5"), IndoorLevels.parse("1.5"))
        assertEquals(listOf("1"), IndoorLevels.parse("1.0"))
        assertEquals(listOf("0"), IndoorLevels.parse("-0"))
    }

    @Test fun listsAreSplitSortedAndDeduplicated() {
        assertEquals(listOf("0", "1"), IndoorLevels.parse("0;1"))
        assertEquals(listOf("-1", "0", "2"), IndoorLevels.parse(" 2 ; 0 ;-1; 2"))
    }

    @Test fun rangesExpand() {
        assertEquals(listOf("1", "2", "3"), IndoorLevels.parse("1-3"))
        assertEquals(listOf("-1", "0", "1"), IndoorLevels.parse("-1-1"))
        assertEquals(emptyList<String>(), IndoorLevels.parse("3-1"))
    }

    @Test fun junkTokensAreDropped() {
        assertEquals(emptyList<String>(), IndoorLevels.parse("repeat_on"))
        assertEquals(listOf("1"), IndoorLevels.parse("B1;1"))
        assertEquals(emptyList<String>(), IndoorLevels.parse(null))
        assertEquals(emptyList<String>(), IndoorLevels.parse("  "))
    }

    @Test fun repeatOnIsMergedIntoTheElementsLevels() {
        assertEquals(listOf("0", "1"), IndoorLevels.levelsOf(mapOf("level" to "1", "repeat_on" to "0;1")))
        assertEquals(listOf("-1", "0", "1"), IndoorLevels.levelsOf(mapOf("level" to "1", "repeat_on" to "-1;0;1")))
        // the bare token as the level value: the repeat list is the whole answer
        assertEquals(listOf("2", "3"), IndoorLevels.levelsOf(mapOf("level" to "repeat_on", "repeat_on" to "2;3")))
        assertEquals(emptyList<String>(), IndoorLevels.levelsOf(mapOf("name" to "x")))
    }

    @Test fun nameTagPrefersLevelRefAndNormalizesLPrefix() {
        assertEquals("G", IndoorLevels.nameTag(mapOf("level:ref" to "G", "level_name" to "L1")))
        assertEquals("2", IndoorLevels.nameTag(mapOf("level_name" to "L2")))
        assertEquals("-1", IndoorLevels.nameTag(mapOf("level:name" to "L-1")))
        assertEquals("Lobby", IndoorLevels.nameTag(mapOf("level_name" to "Lobby")))
        assertNull(IndoorLevels.nameTag(mapOf("level" to "1")))
    }

    private fun names(refs: List<String>, tags: Map<String, String>, cc: String?) =
        IndoorLevelNames.displayNames(refs, tags, cc)

    @Test fun northAmericaShiftsTheGroundFloorUp() {
        val want = mapOf("-1" to "-1", "0" to "1", "1" to "2")
        assertEquals(want, names(listOf("-1", "0", "1"), emptyMap(), "US"))
        assertEquals(want, names(listOf("-1", "0", "1"), emptyMap(), "CA"))
        assertEquals(want, names(listOf("-1", "0", "1"), emptyMap(), "us"))
    }

    @Test fun otherCountriesAndUnknownKeepTheOsmValue() {
        val osm = mapOf("-1" to "-1", "0" to "0", "1" to "1")
        assertEquals(osm, names(listOf("-1", "0", "1"), emptyMap(), "GB"))
        assertEquals(osm, names(listOf("-1", "0", "1"), emptyMap(), null))
    }

    @Test fun noShiftWhenTheVenueHasNoLevelZero() {
        assertEquals(mapOf("1" to "1", "2" to "2"), names(listOf("1", "2"), emptyMap(), "US"))
    }

    @Test fun fractionalLevelsShiftToo() {
        assertEquals(mapOf("0" to "1", "1.5" to "2.5"), names(listOf("0", "1.5"), emptyMap(), "US"))
    }

    @Test fun tagNamesWinOverTheRule() {
        assertEquals(
            mapOf("0" to "G", "1" to "Mezzanine"),
            names(listOf("0", "1"), mapOf("0" to "G", "1" to "Mezzanine"), "US"),
        )
        // a partly named venue fills the rest by the rule
        assertEquals(mapOf("-1" to "-1", "0" to "G", "1" to "2"), names(listOf("-1", "0", "1"), mapOf("0" to "G"), "CA"))
    }

    @Test fun duplicateLabelsFallBackSoTwoChipsNeverMatch() {
        // tag "2" on level 0 collides with level 1 shifted to "2": drop the tags, keep the rule
        assertEquals(mapOf("0" to "1", "1" to "2"), names(listOf("0", "1"), mapOf("0" to "2"), "US"))
        // two floors tagged alike and no rule: plain OSM values
        assertEquals(mapOf("0" to "0", "1" to "1"), names(listOf("0", "1"), mapOf("0" to "L", "1" to "L"), null))
    }
}
