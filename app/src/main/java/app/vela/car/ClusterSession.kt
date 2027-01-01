package app.vela.car

import android.content.Intent
import android.content.res.Configuration
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import app.vela.core.location.LocationProvider
import app.vela.core.nav.NavSession
import app.vela.core.voice.VoiceGuide
import app.vela.offline.BasemapTileStore
import kotlinx.coroutines.launch

/**
 * The instrument cluster's session: a map of its own behind the wheel. It only reads the drive;
 * [VelaCarSession] runs it. The dial `carClusterMap` off leaves the bare template.
 */
internal class ClusterSession(
    private val locationProvider: LocationProvider,
    private val navSession: NavSession,
    private val basemapStore: BasemapTileStore,
    private val voice: VoiceGuide,
    private val routeLine: CarRouteLine,
) : Session(), DefaultLifecycleObserver {

    private var renderer: CarMapRenderer? = null

    init {
        lifecycle.addObserver(this)
    }

    override fun onCreateScreen(intent: Intent): Screen {
        if (app.vela.ui.AppTune.on("carClusterMap", true)) {
            CarLocationAccess.check(carContext)
            renderer = CarMapRenderer(
                carContext, locationProvider, navSession, basemapStore, voice = voice, role = CarMapRole.CLUSTER, routeLine = routeLine,
            ).also {
                // Tilted and heading-up with no route too, as the main screen's map-only landing.
                it.setDriveScreen(true)
                it.follow()
                lifecycleScope.launch { navSession.state.collect { _ -> it.requestRender() } }
            }
        }
        return ClusterScreen(carContext, renderer)
    }

    /** Day or night: a parked car may send no fix to redraw the map. */
    override fun onCarConfigurationChanged(newConfiguration: Configuration) {
        renderer?.requestRender()
    }

    override fun onDestroy(owner: LifecycleOwner) {
        renderer?.stop()
        renderer = null
    }
}

/** A bare navigation template, the one kind the cluster allows, over [renderer]'s map. */
private class ClusterScreen(carContext: CarContext, private val renderer: CarMapRenderer?) :
    Screen(carContext), DefaultLifecycleObserver {

    init {
        lifecycle.addObserver(this)
    }

    override fun onStart(owner: LifecycleOwner) {
        val map = renderer ?: return
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(map)
        map.start()
    }

    override fun onGetTemplate(): Template =
        NavigationTemplate.Builder()
            .setActionStrip(ActionStrip.Builder().addAction(Action.APP_ICON).build())
            .build()
}
