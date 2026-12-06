package app.vela.core.config

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.net.URI

/** An Android Auto replacement that Settings > Android Auto names and links (SPEC 10.6). */
data class CarApp(val name: String, val url: String) {
    companion object {
        /** The most a bundle's `carApps` list keeps. */
        const val MAX = 6

        /** The list when the bundle has none (SPEC 11). */
        val DEFAULTS: List<CarApp> = listOf(
            CarApp("Gearslip", "https://github.com/twinksoftware/Gearslip"),
            CarApp("myCar", "https://github.com/SirioNero/MyCar"),
            CarApp("AARE", "https://github.com/prototux/AARE"),
            CarApp("Graphene Auto", "https://github.com/psychobarge/graphene-auto"),
        )

        /**
         * A bundle's `carApps`: a list of `{"name": ..., "url": ...}`. An entry with a blank name,
         * or a link that is not https with a host, is dropped, and at most [MAX] are kept. Missing,
         * not a list, or nothing left: null, and the compiled [DEFAULTS] stand.
         */
        fun parse(el: JsonElement?): List<CarApp>? =
            (el as? JsonArray)?.mapNotNull { e ->
                val o = e as? JsonObject ?: return@mapNotNull null
                val name = (o["name"] as? JsonPrimitive)?.content?.trim()?.takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                val url = (o["url"] as? JsonPrimitive)?.content?.trim()?.takeIf { link(it) }
                    ?: return@mapNotNull null
                CarApp(name, url)
            }?.take(MAX)?.takeIf { it.isNotEmpty() }

        private fun link(s: String): Boolean =
            s.startsWith("https://") && s.all { it.code in 0x21..0x7E } &&
                runCatching { !URI(s).host.isNullOrBlank() }.getOrDefault(false)
    }
}
