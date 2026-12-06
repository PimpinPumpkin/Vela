package app.vela.core.config

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.net.URI

/**
 * An Android Auto replacement that Settings > Android Auto names and links (SPEC 10.6). [note] is
 * the remote list's own line about it, shown under the name in place of the app's built-in one.
 */
data class CarApp(val name: String, val url: String, val note: String? = null) {
    companion object {
        /** The most a bundle's `carApps` list keeps. */
        const val MAX = 6

        /** The longest `note` kept; a longer one is dropped and the entry keeps the rest. */
        const val NOTE_MAX = 160

        /** The list when the bundle has none (SPEC 11). The first is the one the card names. */
        val DEFAULTS: List<CarApp> = listOf(
            CarApp("Gearslip", "https://github.com/twinksoftware/Gearslip"),
            CarApp("AARE", "https://github.com/prototux/AARE"),
            CarApp("Graphene Auto", "https://github.com/psychobarge/graphene-auto"),
            CarApp("myCar", "https://github.com/SirioNero/MyCar"),
        )

        /**
         * A bundle's `carApps`: a list of `{"name": ..., "url": ..., "note": ...}`, `note`
         * optional. An entry with a blank name, or a link that is not https with a host, is
         * dropped, and at most [MAX] are kept. A blank note, or one past [NOTE_MAX], is left out.
         * Missing, not a list, or nothing left: null, and the compiled [DEFAULTS] stand.
         */
        fun parse(el: JsonElement?): List<CarApp>? =
            (el as? JsonArray)?.mapNotNull { e ->
                val o = e as? JsonObject ?: return@mapNotNull null
                val name = (o["name"] as? JsonPrimitive)?.content?.trim()?.takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                val url = (o["url"] as? JsonPrimitive)?.content?.trim()?.takeIf { link(it) }
                    ?: return@mapNotNull null
                val note = (o["note"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
                    ?.takeIf { it.isNotBlank() && it.length <= NOTE_MAX }
                CarApp(name, url, note)
            }?.take(MAX)?.takeIf { it.isNotEmpty() }

        private fun link(s: String): Boolean =
            s.startsWith("https://") && s.all { it.code in 0x21..0x7E } &&
                runCatching { !URI(s).host.isNullOrBlank() }.getOrDefault(false)
    }
}
