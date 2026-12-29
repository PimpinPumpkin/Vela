package app.vela.ui.place

import androidx.compose.runtime.mutableStateMapOf
import app.vela.core.hospital.HospitalWait
import app.vela.core.hospital.HospitalWaitRepository
import app.vela.core.hospital.isHospitalPlace
import app.vela.core.model.Place

/** Process-wide holder for live hospital / ER wait times shown on hospital place pages. */
internal object HospitalWaits {
    private val repo = HospitalWaitRepository()
    val waits = mutableStateMapOf<String, HospitalWait>()

    fun eligible(place: Place): Boolean =
        isHospitalPlace(place.name, place.category, place.placeType)

    suspend fun load(place: Place) {
        if (!eligible(place)) return
        val result = runCatching {
            repo.fetchFor(place.name, place.location, place.countryCode)
        }.getOrNull()
        if (result != null) {
            waits[place.id] = result
        }
    }
}
