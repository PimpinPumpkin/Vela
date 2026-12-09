package app.vela.car

import android.content.Context
import app.vela.core.model.LatLng

/**
 * Save parking from the car's arrival card: [at] becomes the parking spot, in the same store and
 * history as the phone's parking button. Through the map's view model while it is alive, so the
 * phone's map shows the spot at once ([app.vela.ui.ParkingActions.saveAt]); else straight to the
 * store, which the map reads when it opens.
 */
object CarParking {
    fun save(context: Context, at: LatLng) {
        val phone = app.vela.ui.ParkingActions.saveAt
        if (phone != null) phone(at)
        else app.vela.core.data.ParkingStore(context).save(app.vela.core.model.ParkedSpot(at.lat, at.lng, System.currentTimeMillis()))
        android.util.Log.d("VelaParking", "spot saved: the car's arrival card")
    }
}
