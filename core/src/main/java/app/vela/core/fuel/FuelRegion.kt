package app.vela.core.fuel

/**
 * Where GasBuddy has station prices: the United States, Canada and Mexico. A gas search or station anywhere else
 * must not send a GasBuddy request at all (it could only come back empty). A coarse box, generous at the borders
 * (a miss would drop real prices, a hit only costs one empty call): Central America east of Mexico and the
 * Caribbean islands are cut out; Greenland's west coast is not worth a polygon.
 */
object FuelRegion {
    fun covers(lat: Double, lng: Double): Boolean {
        if (lat !in 14.5..72.0 || lng !in -170.0..-52.0) return false
        // Chiapas, Tabasco and southern Campeche run east of -92.2 (Palenque, Comitan, Tenosique): kept; Guatemala's lowlands behind them cost one empty call.
        if (lat < 18.0 && lng > -92.2 && !(lat >= 16.0 && lng <= -90.4)) return false // Guatemala, Belize south, Honduras and the rest of Central America
        if (lat in 17.6..18.8 && lng in -67.5..-64.4) return true // Puerto Rico and the US Virgin Islands (GasBuddy lists them)
        if (lat < 24.0 && lng > -85.0) return false // Cuba, Jamaica, Hispaniola, the eastern Caribbean
        return true
    }
}
