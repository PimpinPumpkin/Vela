package app.vela.car.screen

import android.content.Context
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.model.Toggle
import app.vela.core.data.RoutingPrefs
import app.vela.car.appString

/**
 * The settings a driver reaches for in the car: spoken directions, lane guidance, the route
 * avoids and the traffic layer. They write the same prefs and holders the phone's toggles do, so
 * the two always agree. Six rows is the car library's default list limit
 * (`ConstraintManager.CONTENT_LIMIT_TYPE_LIST`); a host drops rows past its limit, so a seventh
 * setting needs a second screen.
 */
class CarSettingsScreen(carContext: CarContext, private val deps: CarDeps) : Screen(carContext) {

    private val prefs = carContext.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)

    override fun onGetTemplate(): Template {
        val list = ItemList.Builder()
            .addItem(
                toggleRow(app.vela.R.string.car_setting_voice, !deps.voiceGuide.muted) { on ->
                    app.vela.car.CarVoice.set(carContext, deps.voiceGuide, on)
                },
            )
            // Lane arrows on the turn card (issue #866). Off, the card does not grow near a turn.
            .addItem(
                toggleRow(app.vela.R.string.car_setting_lanes, app.vela.ui.CarLanes.on.value) { on ->
                    app.vela.ui.CarLanes.set(carContext, on)
                },
            )
            .addItem(
                toggleRow(app.vela.R.string.car_setting_avoid_tolls, RoutingPrefs.avoidTolls) { on ->
                    RoutingPrefs.avoidTolls = on
                    prefs.edit().putBoolean("avoid_tolls", on).apply()
                },
            )
            .addItem(
                toggleRow(app.vela.R.string.car_setting_avoid_highways, RoutingPrefs.avoidHighways) { on ->
                    RoutingPrefs.avoidHighways = on
                    prefs.edit().putBoolean("avoid_highways", on).apply()
                },
            )
            .addItem(
                toggleRow(app.vela.R.string.car_setting_avoid_ferries, RoutingPrefs.avoidFerries) { on ->
                    RoutingPrefs.avoidFerries = on
                    prefs.edit().putBoolean("avoid_ferries", on).apply()
                },
            )
            // The phone's Traffic layer: Google's traffic raster on the car map with no route.
            .addItem(
                toggleRow(app.vela.R.string.car_setting_traffic, app.vela.ui.Traffic.on.value) { on ->
                    app.vela.ui.Traffic.set(carContext, on)
                },
            )

        return ListTemplate.Builder()
            .setTitle(carContext.appString(app.vela.R.string.car_settings))
            .setHeaderAction(Action.BACK)
            .setSingleList(list.build())
            .build()
    }

    private fun toggleRow(title: Int, checked: Boolean, onChange: (Boolean) -> Unit): Row =
        Row.Builder()
            .setTitle(carContext.appString(title))
            .setToggle(Toggle.Builder { on -> onChange(on); invalidate() }.setChecked(checked).build())
            .build()
}
