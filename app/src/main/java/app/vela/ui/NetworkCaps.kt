package app.vela.ui

import android.net.NetworkCapabilities

/** A VPN with no physical network under it, e.g. a local ad blocker (like BlockAds) in airplane mode. */
fun NetworkCapabilities.isHollowVpn(): Boolean =
    hasTransport(NetworkCapabilities.TRANSPORT_VPN) && listOf(
        NetworkCapabilities.TRANSPORT_WIFI,
        NetworkCapabilities.TRANSPORT_CELLULAR,
        NetworkCapabilities.TRANSPORT_ETHERNET,
        NetworkCapabilities.TRANSPORT_BLUETOOTH,
    ).none(::hasTransport)