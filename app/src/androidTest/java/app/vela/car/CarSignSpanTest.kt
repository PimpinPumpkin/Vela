package app.vela.car

import android.graphics.Bitmap
import android.graphics.Color
import android.text.Spanned
import androidx.car.app.model.CarIconSpan
import androidx.car.app.model.CarText
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.vela.core.i18n.NavStringsRegistry
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import java.util.Locale
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CarSignSpanTest {
    private val step = Maneuver(ManeuverType.RAMP_RIGHT, "Take exit 9 toward Davis",
        LatLng(38.54, -121.74), 180.0, 10.0, ref = "CA 113")
    private val locale = NavStringsRegistry.current().locale
    private val warning = ManeuverMapper.bannedNote

    @Before fun englishCue() {
        NavStringsRegistry.setLocale(Locale.US)
        ManeuverMapper.bannedNote = "may not be allowed"
    }
    @After fun restore() {
        NavStringsRegistry.setLocale(locale)
        ManeuverMapper.bannedNote = warning
    }

    @Test fun leadingAndMidSentenceExitsKeepTheirWordsOnBothSteps() {
        val keep = step.copy(type = ManeuverType.KEEP_LEFT, instruction = "Keep left past exit 9 toward I-5 N",
            ref = "I-5 N", mayBeBanned = true)
        var tab: Bitmap? = null
        for ((first, second) in listOf(step to keep, keep to step)) {
            val info = ManeuverMapper.routingInfo(first, second, 120.0, true)
            for ((native, source) in listOf(info.currentStep!! to first, info.nextStep!! to second)) {
                val cue = native.cue!!
                val signs = images(cue)
                assertEquals(source.ref, native.road.toString())
                assertTrue(images(native.road!!).isEmpty())
                assertNotNull(native.maneuver!!.icon)
                val plate = if (source == keep) {
                    assertEquals("Keep left past exit 9 toward I-5 N (may not be allowed)", cue.toString())
                    assertEquals(setOf("exit 9", "I-5 N"), signs.keys)
                    signs.getValue("exit 9")
                } else {
                    assertEquals("Exit 9 toward Davis", cue.toString())
                    signs.getValue("Exit 9")
                }
                assertTrue(plate.count(0xFF1E7E34.toInt()) > plate.width * plate.height / 3)
                assertTrue(plate.count(Color.WHITE) > 0)
                tab?.let { assertTrue(it.sameAs(plate)) }
                tab = plate
            }
        }
    }

    @Test fun oneSpanKeepsEachCardinalWithItsShieldInBothCues() {
        fun signed(label: String) = step.copy(instruction = "Keep right toward $label", ref = label)
        val base = images(ManeuverMapper.carStep(signed("I-5")).cue!!).getValue("I-5")
        val north = signed("I-5 N")
        val south = signed("I-5 S")
        for ((first, second) in listOf(north to south, south to north)) {
            val info = ManeuverMapper.routingInfo(first, second, 120.0, true)
            val badges = listOf(info.currentStep!! to first, info.nextStep!! to second).map { (native, source) ->
                val label = source.ref!!
                assertEquals("Keep right toward $label", native.cue.toString())
                val signs = images(native.cue!!)
                assertEquals(setOf(label), signs.keys)
                val b = signs.getValue(label)
                assertTrue(Bitmap.createBitmap(b, 0, 0, base.width, b.height).sameAs(base))
                assertTrue(b.count(0xFF003F87.toInt()) > 0 && b.count(0xFFB01E2E.toInt()) > 0)
                val letter = Bitmap.createBitmap(b, base.width, 0, b.width - base.width, b.height)
                assertTrue(letter.count(Color.WHITE) > 0 && letter.count(0xFF111111.toInt()) > 0)
                b
            }
            assertFalse(badges[0].sameAs(badges[1]))
        }
    }

    @Test fun continueUsesEachStepsOwnSignedRefOnBothRows() {
        val north = step.copy(type = ManeuverType.CONTINUE, instruction = "Continue on 5", road = "5", ref = "I-5", refHeading = "N")
        val south = north.copy(type = ManeuverType.STRAIGHT, instruction = "Continue onto I-5", road = "I-5", refHeading = "S")
        val networkOnly = north.copy(refHeading = null)
        val bare = networkOnly.copy(ref = null)
        for ((first, second) in listOf(north to south, south to north, north to networkOnly, networkOnly to bare, bare to networkOnly)) {
            val info = ManeuverMapper.routingInfo(first, second, 120.0, true)
            for ((native, source) in listOf(info.currentStep!! to first, info.nextStep!! to second)) {
                val cue = native.cue!!
                assertEquals(source.road, native.road.toString())
                assertTrue(images(native.road!!).isEmpty())
                if (source == bare) {
                    assertEquals("Continue on 5", cue.toString())
                    assertTrue(images(cue).isEmpty())
                } else {
                    val sign = source.shieldRef!!
                    assertEquals(if (source == south) "Continue onto $sign" else "Continue on $sign", cue.toString())
                    val signs = images(cue)
                    assertEquals(setOf(sign), signs.keys)
                    val image = signs.getValue(sign)
                    val printed = ManeuverMapper.carStep(source.copy(instruction = "Continue on $sign"))
                    assertTrue(image.sameAs(images(printed.cue!!).getValue(sign)))
                }
            }
        }
    }

    @Test fun takenAndPassedExit9BAreNeverTheEnteredHighway() {
        val take = step.copy(instruction = "Take exit 9B toward Davis", ref = "I-9B", refHeading = "N")
        val past = take.copy(type = ManeuverType.KEEP_LEFT, instruction = "Keep left past exit 9B")
        for ((first, second) in listOf(take to past, past to take)) {
            val info = ManeuverMapper.routingInfo(first, second, 120.0, true)
            for ((native, source) in listOf(info.currentStep!! to first, info.nextStep!! to second)) {
                val cue = native.cue!!
                assertEquals(if (source == take) "Exit 9B toward Davis" else "Keep left past exit 9B", cue.toString())
                val signs = images(cue)
                assertEquals(setOf(if (source == take) "Exit 9B" else "exit 9B"), signs.keys)
                assertTrue(signs.values.single().count(0xFF1E7E34.toInt()) > 0)
            }
        }
    }

    private fun images(text: CarText): Map<String, Bitmap> {
        val s = text.toCharSequence() as? Spanned ?: return emptyMap()
        return s.getSpans(0, s.length, CarIconSpan::class.java).associate {
            s.subSequence(s.getSpanStart(it), s.getSpanEnd(it)).toString() to checkNotNull(it.icon.icon?.bitmap)
        }
    }

    private fun Bitmap.count(color: Int): Int {
        val pixels = IntArray(width * height)
        getPixels(pixels, 0, width, 0, 0, width, height)
        return pixels.count { it == color }
    }
}
