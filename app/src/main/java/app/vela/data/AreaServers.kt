package app.vela.data

import app.vela.core.config.CalibrationStore

/** The servers a city's or a country's page asks can be moved or switched off by the remote settings (`areaPageServers`, SPEC 5.13). */
internal object AreaServers {
    /** [url] on the server set in place of its own, or null when that one is switched off. */
    fun moved(url: String, servers: Map<String, String> = CalibrationStore.latest.areaPageServers): String? {
        val rest = url.substringAfter("://")
        val host = rest.substringBefore('/')
        val to = servers[host] ?: return url
        return if (to.isEmpty()) null else to.trimEnd('/') + rest.removePrefix(host)
    }
}
