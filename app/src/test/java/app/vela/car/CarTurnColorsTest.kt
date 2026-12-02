package app.vela.car

import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarColor
import androidx.car.app.model.Distance
import androidx.car.app.navigation.model.MessageInfo
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.RoutingInfo
import androidx.car.app.navigation.model.Step
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import app.vela.core.data.tiles.MapStyle
import app.vela.ui.MapLook
import app.vela.ui.theme.AppTheme
import app.vela.ui.theme.ThemeMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CarTurnColorsTest {
    private val savedOn = CarTurnColors.on.value
    private val savedTheme = AppTheme.mode.value
    private val savedLook = MapLook.style.value
    private val savedNight = AppTheme.night.value
    private val live = RoutingInfo.Builder()
        .setCurrentStep(Step.Builder("Turn right").build(), Distance.create(200.0, Distance.UNIT_METERS))
        .build()
    private val teal = 0xFF008A8B.toInt()
    private val day = 0xFF007E63.toInt()
    private val night = 0xFF017779.toInt()

    private fun background(info: NavigationTemplate.NavigationInfo, hostNight: Boolean = false): CarColor = checkNotNull(
        NavigationTemplate.Builder()
            .setActionStrip(ActionStrip.Builder().addAction(Action.APP_ICON).build())
            .setNavigationInfo(info)
            .setBackgroundColor(ManeuverMapper.TURN_CARD)
            .also { CarTurnColors.applyTo(it, info) { hostNight } }
            .build().backgroundColor,
    )

    @After fun restore() {
        CarTurnColors.on.value = savedOn
        AppTheme.mode.value = savedTheme
        MapLook.style.value = savedLook
        AppTheme.night.value = savedNight
    }

    @Test fun `only a live step opts in and switching off restores both original slots`() {
        MapLook.style.value = MapStyle.LIBERTY
        AppTheme.mode.value = ThemeMode.SYSTEM
        val original = CarColor.createCustom(teal, teal)
        CarTurnColors.on.value = false
        assertEquals(original, background(live))
        CarTurnColors.on.value = true
        for ((hostNight, shade) in listOf(false to day, true to night)) {
            val requested = background(live, hostNight)
            assertEquals(CarColor.createCustom(shade, shade), requested)
            assertTrue("white on the undimmed request", 1.05 / (Color(requested.color).luminance() + 0.05) >= 4.5)
        }
        assertEquals(original, background(MessageInfo.Builder("Paused").build()))
        assertEquals(original, background(RoutingInfo.Builder().setLoading(true).build()))
        CarTurnColors.on.value = false
        assertEquals(original, background(live))
    }

    @Test fun `a fixed car map requests its shade even in the opposite host mode`() {
        CarTurnColors.on.value = true
        MapLook.style.value = MapStyle.LIBERTY
        val light = CarColor.createCustom(day, day)
        val dark = CarColor.createCustom(night, night)
        AppTheme.mode.value = ThemeMode.LIGHT
        assertEquals(light, background(live, hostNight = true))
        for (theme in listOf(ThemeMode.DARK, ThemeMode.AMOLED)) {
            AppTheme.mode.value = theme
            assertEquals(dark, background(live))
        }
        AppTheme.mode.value = ThemeMode.AUTO
        AppTheme.night.value = false
        assertEquals(light, background(live))
        AppTheme.night.value = true
        assertEquals(dark, background(live))
        AppTheme.mode.value = ThemeMode.SYSTEM
        MapLook.style.value = MapStyle.POSITRON
        assertEquals(light, background(live))
        MapLook.style.value = MapStyle.FIORD
        assertEquals(dark, background(live))
    }
}
