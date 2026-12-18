package app.vela.core.safety

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** sp-safelbl-1204: every kind of crime reads in the words a person uses, on every path, never the police or statistics wording. */
class SafetyPlainWordsTest {
    private val banned = listOf("from the person", "offenses", "break and enter", "figure")

    private fun assertPlain(where: String, text: String) =
        banned.forEach { assertTrue("$where shows \"$text\"", !text.contains(it, ignoreCase = true)) }

    @Test fun `every category has the agreed headline and noun`() {
        val headline = mapOf(
            SafetyCategory.THEFT_PERSON to "Pickpocketing", SafetyCategory.VEHICLE to "Vehicle crime", SafetyCategory.ROBBERY to "Robbery",
            SafetyCategory.VIOLENCE to "Violent crime", SafetyCategory.BIKE_THEFT to "Bike theft", SafetyCategory.WEAPONS to "Weapons crime",
            SafetyCategory.ALL_OFFENSES to "All crime",
        )
        val noun = mapOf(
            SafetyCategory.THEFT_PERSON to "pickpocketing", SafetyCategory.VEHICLE to "car crime",
            SafetyCategory.ROBBERY to "robberies", SafetyCategory.VIOLENCE to "violent crime", SafetyCategory.BIKE_THEFT to "bike theft",
            SafetyCategory.WEAPONS to "weapons crime", SafetyCategory.ALL_OFFENSES to "all crime",
        )
        assertEquals(SafetyCategory.entries.toSet(), headline.keys)
        SafetyCategory.entries.forEach {
            assertEquals(it.key, headline.getValue(it), it.headline)
            assertEquals(it.key, noun.getValue(it), it.noun)
            assertPlain("headline ${it.key}", it.headline)
            assertPlain("noun ${it.key}", it.noun)
        }
    }

    @Test fun `every classifier kind has the agreed row title and noun`() {
        val title = mapOf(
            "violence" to "Violent crime", "robbery" to "Robbery", "break_enter" to "Break-ins", "theft_person" to "Pickpocketing",
            "vehicle" to "Vehicle crime", "bike" to "Bike theft", "weapons" to "Weapons crime", "theft" to "Theft", "all_offenses" to "All crime",
        )
        val noun = mapOf(
            "violence" to "violent crime", "robbery" to "robberies", "break_enter" to "break-ins", "theft_person" to "pickpocketing",
            "vehicle" to "car crime", "bike" to "bike theft", "weapons" to "weapons crime", "theft" to "theft",
            "all_offenses" to "all crime",
        )
        val kinds = SafetyClassifier.KINDS + SafetyClassifier.GENERAL_THEFT + SafetyClassifier.ALL_OFFENSES
        assertEquals(title.keys, kinds.map { it.key }.toSet())
        kinds.forEach {
            val shown = SafetyLabels.kindTitle(it.key, it.name)
            assertEquals(it.key, title.getValue(it.key), shown)
            assertEquals(it.key, noun.getValue(it.key), it.plural)
            assertPlain("title ${it.key}", shown)
            assertPlain("noun ${it.key}", it.plural)
        }
    }

    private fun andCount(s: String) = Regex("\\band\\b").findAll(s).count()

    @Test fun `a mostly line built from any two kinds has one and`() {
        val kinds = SafetyClassifier.KINDS + SafetyClassifier.GENERAL_THEFT + SafetyClassifier.ALL_OFFENSES
        fun fig(k: CrimeKind) = CrimeCategoryFigure(k.key, k.name, k.plural, k.severity, 10, null, CrimeLabel.HIGH, true, 0.5, 2.0)
        for (a in kinds) for (b in kinds) {
            if (a === b) continue
            val line = SafetyClassifier.kindsLine(listOf(fig(a), fig(b)))
            assertEquals(line, 1, andCount(line))
            assertEquals("Mostly ${a.plural} and ${b.plural}", line)
        }
        val cats = SafetyCategory.entries
        for (a in cats) for (b in cats) {
            if (a == b) continue
            val line = "mostly ${a.noun} and ${b.noun}"
            assertEquals(line, 1, andCount(line))
        }
        assertEquals("mostly pickpocketing and car crime", "mostly ${SafetyCategory.THEFT_PERSON.noun} and ${SafetyCategory.VEHICLE.noun}")
    }

    @Test fun `every headline reads as a sentence in the notice templates`() {
        SafetyCategory.entries.forEach {
            val sentence = "${it.headline} is high here"
            assertTrue(sentence, !sentence.startsWith("Weapons is") && it.headline.lowercase() != "weapons")
            assertPlain("sentence ${it.key}", sentence)
        }
        assertEquals("Weapons crime is high here", "${SafetyCategory.WEAPONS.headline} is high here")
    }

    @Test fun `the page model words a tier by its plain heading`() {
        assertEquals("police district", SafetyPageModels.plainLevelNoun("police service"))
        assertEquals("district", SafetyPageModels.plainLevelNoun("territorial authority"))
        assertEquals("metro area", SafetyPageModels.plainLevelNoun("metropolitan police area"))
        assertEquals("police precinct", SafetyPageModels.plainLevelNoun("police precinct"))
        assertEquals("council area", SafetyPageModels.plainLevelNoun("council area"))
        assertEquals("municipality", SafetyPageModels.plainLevelNoun("municipality"))
        assertEquals("Police district", FigureScope.POLICE.word)
    }
}
