package app.vela.ui

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build

/**
 * Is the current default network a **constrained** one - satellite, or otherwise flagged by the
 * system as bandwidth-limited (issue #235)?
 *
 * Vela's manifest declares `PROPERTY_SATELLITE_DATA_OPTIMIZED`, which is what lets carriers who
 * gate satellite service (Rogers, AT&T, KDDI) pass its traffic at all. Android's own guidance is
 * that the declaration is only half of it: an app that claims to be satellite-optimized is also
 * expected to ADAPT and conserve on such a link. This is the detector behind that adaptation.
 *
 * Both signals are read by NAME through reflection rather than compiled against:
 * `NET_CAPABILITY_NOT_BANDWIDTH_CONSTRAINED` is Android 16+ and `TRANSPORT_SATELLITE` is 15+,
 * while Vela compiles against 35 and ships to minSdk 26. Reflection resolves them where they
 * exist and yields null everywhere else - no hardcoded framework integer that could silently
 * mean something different on another release, and no compileSdk bump for a two-field read.
 *
 * A name that resolves is not yet a signal. A newer network module can bring
 * `NET_CAPABILITY_NOT_BANDWIDTH_CONSTRAINED` to an older Android whose networks never carry it, so a
 * missing capability counts only on Android 16 and up, and only where a plain [NetworkRequest] asks
 * for it, which is Android's default where it marks networks with it.
 */
object ConstrainedNetwork {

    private val notConstrainedCap: Int? by lazy { capabilityField("NET_CAPABILITY_NOT_BANDWIDTH_CONSTRAINED") }
    private val satelliteTransport: Int? by lazy { capabilityField("TRANSPORT_SATELLITE") }

    private val systemMarksNetworks: Boolean by lazy {
        val cap = notConstrainedCap
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA && cap != null &&
            runCatching { NetworkRequest.Builder().build().hasCapability(cap) }.getOrDefault(false)
    }

    private fun capabilityField(name: String): Int? = runCatching {
        NetworkCapabilities::class.java.getField(name).getInt(null)
    }.getOrNull()

    /** True when the active network is satellite, or lacks the "not bandwidth constrained"
     *  capability on a system that marks networks with it. False everywhere else: absence of the
     *  signal is NOT evidence of a constrained link, and guessing would put every user on the data
     *  diet. */
    fun isConstrained(cm: ConnectivityManager?): Boolean {
        val caps = runCatching { cm?.getNetworkCapabilities(cm.activeNetwork) }.getOrNull() ?: return false
        return isConstrained(caps)
    }

    fun isConstrained(caps: NetworkCapabilities): Boolean = constrained(
        sdk = Build.VERSION.SDK_INT,
        satellite = satelliteTransport?.let { runCatching { caps.hasTransport(it) }.getOrDefault(false) } ?: false,
        systemMarks = systemMarksNetworks,
        notConstrained = notConstrainedCap?.let { runCatching { caps.hasCapability(it) }.getOrDefault(true) },
    )

    /** The rule, pure. [notConstrained] is whether the network carries the capability, null where the
     *  platform has no such name; [systemMarks] is whether a plain request asks for it. */
    internal fun constrained(sdk: Int, satellite: Boolean, systemMarks: Boolean, notConstrained: Boolean?): Boolean =
        // Android's guidance is to check BOTH: a satellite transport should take the conserving
        // path whatever its capability bits say, and a non-satellite link can still be flagged
        // constrained by the carrier.
        satellite || (sdk >= Build.VERSION_CODES.BAKLAVA && systemMarks && notConstrained == false)
}
