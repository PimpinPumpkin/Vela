// IMapVoice.aidl
// The car app's interface for taking Vela's spoken directions (SPEC 10.6, Voice through the car
// app). Gearslip defines it; the package and the methods' order must stay as Gearslip has them.
package app.seb3thehacker.gearslip.api;

/**
 * The map app in the car hands Gearslip its own spoken directions, for the car's directions
 * channel. Bound with the action app.seb3thehacker.gearslip.action.MAP_VOICE. Only the map app
 * Gearslip is showing in the car may call it.
 */
interface IMapVoice {
    /**
     * The directions channel's sample rate and channel count, as {rate, channels}, for 16-bit
     * PCM. Empty when Gearslip can't play the map app's voice now: no car, no directions
     * channel, or spoken directions turned off. A non-empty answer also keeps Gearslip's own
     * spoken turns quiet for the rest of the connection, since the map app speaks for itself.
     */
    int[] claim();

    /**
     * Plays one prompt. Write 16-bit little-endian PCM in the claimed format to the other end of
     * [pcm], at the pace it should play, and close it when the prompt ends. Closing it early cuts
     * the prompt off. False when Gearslip refused, and the map app should play it itself.
     */
    boolean speak(in ParcelFileDescriptor pcm);
}
