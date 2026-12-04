package app.vela.car

import android.text.SpannableString
import android.text.Spanned
import androidx.car.app.model.CarIcon
import androidx.car.app.model.CarIconSpan
import androidx.car.app.model.CarText
import androidx.car.app.model.Row
import androidx.car.app.navigation.model.Maneuver
import androidx.car.app.navigation.model.Step
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.Locale
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UpcomingTurnRowTest {
    @Test fun warningGetsItsOwnTitleWithoutLosingTheManeuverItsSignsOrItsShortVariant() {
        val words = "Keep left past exit 9 toward I-5 N"
        val warning = "may not be allowed"
        val cue = SpannableString(words)
        val signs = mapOf("exit 9" to CarIcon.ALERT, "I-5 N" to CarIcon.APP_ICON)
        for ((label, icon) in signs) {
            val start = words.indexOf(label)
            cue.setSpan(CarIconSpan.create(icon), start, start + label.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val step = Step.Builder(CarText.Builder(cue).addVariant("Keep left").build())
            .setManeuver(Maneuver.Builder(Maneuver.TYPE_KEEP_LEFT).setIcon(CarIcon.BACK).build()).build()
        val ordinary = numberedTurnRow(step, "2. ^1", "Step 2") {}
        val flagged = numberedTurnRow(step, "2. ^1", "Step 2", warning) {}
        assertTrue(ordinary.texts.isEmpty())
        assertEquals("2. $warning", flagged.title.toString())
        for ((row, numberedCue) in listOf(ordinary to true, flagged to false)) {
            val field = if (numberedCue) checkNotNull(row.title) else row.texts.single()
            val prefix = if (numberedCue) "2. " else ""
            assertEquals("$prefix$words", field.toString())
            assertEquals("${prefix}Keep left", field.variants.single().toString())
            val text = field.toCharSequence() as Spanned
            assertEquals(signs, text.getSpans(0, text.length, CarIconSpan::class.java).associate {
                text.subSequence(text.getSpanStart(it), text.getSpanEnd(it)).toString() to it.icon
            })
            assertEquals(CarIcon.BACK, row.image)
            assertEquals(Row.IMAGE_TYPE_ICON, row.rowImageType)
        }
    }

    @Test fun translatedOrderAndDigitsSurviveWithAPlainOrEmptyCue() {
        val locale = Locale.forLanguageTag("ar-EG")
        val numbered = String.format(locale, "%2\$s (%1\$d)", 12, "^1")
        val fallback = String.format(locale, "الخطوة %1\$d", 12)
        val cue = "انعطف يمينًا"
        assertEquals("$cue (١٢)", numberedTurnRow(Step.Builder(cue).build(), numbered, fallback) {}.title.toString())
        val warning = "قد لا يكون مسموحًا"
        val flagged = numberedTurnRow(Step.Builder(cue).build(), numbered, fallback, warning) {}
        assertEquals("$warning (١٢)", flagged.title.toString())
        assertEquals(cue, flagged.texts.single().toString())
        assertEquals("الخطوة ١٢", numberedTurnRow(Step.Builder(" ").build(), numbered, fallback) {}.title.toString())
    }
}
