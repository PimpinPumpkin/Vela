package app.vela.service

/**
 * What [NavigationService] shows in its one notification, from whether a car screen is up
 * ([app.vela.car.CarBridge.live]) and the drive's state.
 *
 * With a car screen up and no drive the service holds the quiet car card: Android counts an app
 * whose only screen is the car's as in the background, and once the phone locks it stops that
 * app's location unless a location foreground service runs. A drive swaps the card for the
 * drive's, and the drive's end swaps it back. An arrival with the car up goes back to the car
 * card too, as the car screen goes back to its landing. The arrival card is left in the shade
 * only when no car is up.
 */
internal enum class NavServiceMode {
    /** Nothing to show: the service stops. */
    OFF,

    /** A car screen is up and no drive runs: the car card. */
    CAR,

    /** A drive: the drive's card, which a spoken line drops down as a banner. */
    DRIVE,

    /** A drive arrived with no car screen up: the arrival card stays in the shade, dismissable, and
     *  the service stops. */
    ARRIVED;

    companion object {
        /** The mode after [prev] for a car screen up or not ([car]) and the drive's state. A car
         *  card that replaced an arrival does not turn back into the arrival card when the car
         *  goes. */
        fun next(prev: NavServiceMode, car: Boolean, navigating: Boolean, arrived: Boolean): NavServiceMode = when {
            navigating && !arrived -> DRIVE
            arrived && !car && prev != CAR -> ARRIVED
            car -> CAR
            else -> OFF
        }
    }
}
