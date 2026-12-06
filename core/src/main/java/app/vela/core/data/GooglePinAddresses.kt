package app.vela.core.data

/**
 * "Look up dropped pins on Google" (Settings > Privacy and Settings > Places, on by default). Off,
 * a dropped pin's or a tapped house number's address comes from Nominatim and the point never
 * reaches Google ([app.vela.core.data.google.GoogleMapsDataSource.reverseGeocode]). The app sets
 * it from its pref at start.
 */
object GooglePinAddresses {
    @Volatile var on: Boolean = true
}
