package app.vela.core.placedata

import app.vela.core.model.LatLng
import app.vela.core.model.Place

/** Recorded answers (mostly Davis and Sacramento places), trimmed; no test touches the network. */
internal object Fixtures {
    fun text(name: String): String =
        checkNotNull(Fixtures::class.java.getResource("/placedata/$name")) { "missing fixture $name" }.readText()

    val coop = Place("coop", "Davis Food Co-op", LatLng(38.54931, -121.74002), address = "620 G St, Davis, CA 95616")
    val ucdmc = Place("ucdmc", "UC Davis Medical Center", LatLng(38.55483, -121.45546), address = "4301 X St, Sacramento, CA 95817")
    val peets = Place("peets", "Peet's Coffee", LatLng(38.54418, -121.74165), address = "231 E St, Davis, CA 95616")
    val redrum = Place("redrum", "Redrum Burger", LatLng(38.5403, -121.73886), address = "978 Olive Dr, Davis, CA 95616")
    val amtrak = Place("amtrak", "Davis Amtrak Station", LatLng(38.54343, -121.73768))
}
