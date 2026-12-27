package app.vela.core.net

import android.util.Log
import okhttp3.Call
import okhttp3.Connection
import okhttp3.EventListener
import okhttp3.Handshake
import okhttp3.Protocol
import okhttp3.Response
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy

/** Opt-in request timings (adb shell setprop log.tag.VelaNet DEBUG).
 *  Paths and queries can contain typed searches and coordinates. */
object NetTimes : EventListener.Factory {
    const val TAG = "VelaNet"

    override fun create(call: Call): EventListener =
        if (runCatching { Log.isLoggable(TAG, Log.DEBUG) }.getOrDefault(false)) Times() else EventListener.NONE

    private val plainSegment = Regex("[a-z_-]+")

    internal fun nameOf(host: String, path: String, query: String?): String {
        if (GoogleUsage.isGoogle(host)) return "google ${GoogleUsage.kindOf(host, path, query)}"
        val first = path.substringAfter('/', "").substringBefore('/')
        return if (plainSegment.matches(first)) "$host/$first" else host
    }

    private class Times : EventListener() {
        private val t0 = System.nanoTime()
        private var dns = 0L
        private var dnsMs = 0L
        private var dial = 0L
        private var dialMs = 0L
        private var firstMs = -1L
        private var bytes = 0L
        private var code = 0
        private var proto = ""

        private fun since(ns: Long) = (System.nanoTime() - ns) / 1_000_000
        override fun dnsStart(call: Call, domainName: String) { dns = System.nanoTime() }
        override fun dnsEnd(call: Call, domainName: String, inetAddressList: List<java.net.InetAddress>) { dnsMs += since(dns) }
        override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) { if (dial == 0L) dial = System.nanoTime() }
        override fun connectEnd(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: Protocol?) { dialMs = since(dial) }
        override fun connectionAcquired(call: Call, connection: Connection) { proto = connection.protocol().toString() }
        override fun secureConnectEnd(call: Call, handshake: Handshake?) { dialMs = since(dial) }
        override fun responseHeadersEnd(call: Call, response: Response) { firstMs = since(t0); code = response.code }
        override fun responseBodyEnd(call: Call, byteCount: Long) { bytes = byteCount }
        override fun callEnd(call: Call) = say(call, "$code")
        override fun callFailed(call: Call, ioe: IOException) = say(call, if (call.isCanceled()) "canceled" else ioe.javaClass.simpleName)

        private fun say(call: Call, how: String) {
            val u = call.request().url
            Log.d(
                TAG,
                "${nameOf(u.host, u.encodedPath, u.encodedQuery)}: $how in ${since(t0)} ms" +
                    (if (firstMs >= 0) " (name $dnsMs, connect $dialMs, first byte $firstMs, $bytes B, $proto)" else ""),
            )
        }
    }
}
