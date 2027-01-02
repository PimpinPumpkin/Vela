package app.vela.ui

import android.annotation.SuppressLint
import android.net.NetworkCapabilities
import android.os.Build

/** A VPN with no physical network under it, e.g. a local ad blocker (like BlockAds) in airplane mode. */
@SuppressLint("InlinedApi", "NewApi") // TRANSPORT_SATELLITE: older Android just reports false
fun NetworkCapabilities.isHollowVpn(): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&   // Android 9+
            hasTransport(NetworkCapabilities.TRANSPORT_VPN) && listOf(
        NetworkCapabilities.TRANSPORT_WIFI,
        NetworkCapabilities.TRANSPORT_CELLULAR,
        NetworkCapabilities.TRANSPORT_ETHERNET,
        NetworkCapabilities.TRANSPORT_BLUETOOTH,
        NetworkCapabilities.TRANSPORT_SATELLITE,
    ).none(::hasTransport)