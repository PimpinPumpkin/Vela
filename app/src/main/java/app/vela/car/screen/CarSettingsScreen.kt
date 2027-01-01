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
 * avoids, and "More settings" (Traffic, Avoid cameras, Waze crowd alerts, Evade police).
 * They write the same prefs and holders the phone's toggles do, so the two always agree. Six rows
 * is the car library's default list limit (`ConstraintManager.CONTENT_LIMIT_TYPE_LIST`); a host
 * drops rows past its limit, so extra settings sit in [CarMoreSettingsScreen].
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
            .addItem(
                Row.Builder()
                    .setTitle(carContext.appString(app.vela.R.string.car_setting_more))
                    .setBrowsable(true)
                    .setOnClickListener { screenManager.push(CarMoreSettingsScreen(carContext)) }
                    .build(),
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

/** Secondary car settings list: Traffic, Avoid cameras, Waze crowd alerts, and Evade police. */
private class CarMoreSettingsScreen(carContext: CarContext) : Screen(carContext) {
    override fun onGetTemplate(): Template {
        val list = ItemList.Builder()
            .addItem(
                toggleRow(app.vela.R.string.car_setting_traffic, app.vela.ui.Traffic.on.value) { on ->
                    app.vela.ui.Traffic.set(carContext, on)
                },
            )
            .addItem(
                toggleRow(app.vela.R.string.car_setting_avoid_cameras, app.vela.ui.FlockRouteAlert.on.value) { on ->
                    app.vela.ui.FlockRouteAlert.set(carContext, on)
                    RoutingPrefs.tripCameras = null
                },
            )
        if (!app.vela.ui.GoogleFree.on.value) {
            list.addItem(
                toggleRow(app.vela.R.string.car_setting_waze_alerts, app.vela.ui.WazeAlertsPrefs.masterOn.value) { on ->
                    app.vela.ui.WazeAlertsPrefs.setMaster(carContext, on)
                },
            )
            list.addItem(
                toggleRow(app.vela.R.string.car_setting_evade_police, app.vela.ui.WazeAlertsPrefs.evadePoliceEffective()) { on ->
                    if (on) {
                        if (!app.vela.ui.WazeAlertsPrefs.masterOn.value) app.vela.ui.WazeAlertsPrefs.setMaster(carContext, true)
                        if (!app.vela.ui.WazeAlertsPrefs.policeOn.value) app.vela.ui.WazeAlertsPrefs.setPolice(carContext, true)
                    }
                    app.vela.ui.WazeAlertsPrefs.setEvadePolice(carContext, on)
                    RoutingPrefs.tripEvadePolice = null
                },
            )
        }
        return ListTemplate.Builder()
            .setTitle(carContext.appString(app.vela.R.string.car_setting_more))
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
