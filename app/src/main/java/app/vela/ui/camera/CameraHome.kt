package app.vela.ui.camera

import android.content.Context
import android.telephony.TelephonyManager
import app.vela.core.data.camera.CameraRegion
import app.vela.core.data.camera.TrafficCameraDataset
import app.vela.ui.map.TrafficCamerasShown

/**
 * The `~geo` rule for this phone ([CameraRegion.shownIn], SPEC 4.9c): a camera that plays only inside its own country is pinned, listed and
 * counted only there. The country is the network's or the SIM's, else that of the camera nearest to the position on the map. Nothing is
 * asked of anyone, and nothing is looked up while no such camera is in view or in a list.
 */
internal object CameraHome {
    /** Whether row i of [ds] plays here; each country is looked up once per filter. */
    fun filter(context: Context, ds: TrafficCameraDataset): (Int) -> Boolean {
        val asked = HashMap<String, Boolean>()
        return { i ->
            val home = ds.homeCountry(i)
            home.isEmpty() || asked.getOrPut(home) { plays(context, home, ds) }
        }
    }

    /** Whether the cameras that play only inside [home] play here. */
    fun plays(context: Context, home: String, ds: TrafficCameraDataset? = TrafficCamerasShown.all.value): Boolean {
        val phone = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        return CameraRegion.shownIn(home, phone?.networkCountryIso, phone?.simCountryIso) {
            TrafficCamerasShown.here()?.let { ds?.countryNear(it.lat, it.lng) }
        }
    }
}
