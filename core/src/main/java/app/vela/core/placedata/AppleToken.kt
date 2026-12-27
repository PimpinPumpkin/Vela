package app.vela.core.placedata

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Apple's answer to the pass its home page carries: a token for its map search, good for about half an hour. Read
 * tolerantly: a changed shape is null, never a throw. Tokens live in memory only.
 */
internal object AppleToken {
    /** A token is not used this close to its end, so a slow call never races it. */
    const val SAFETY_MARGIN_SEC = 120L

    private val json = Json { ignoreUnknownKeys = true }

    data class Bootstrap(val accessToken: String, val expiresInSec: Long)

    fun parseBootstrap(body: String): Bootstrap? = runCatching {
        val root = json.parseToJsonElement(body).jsonObject
        val auth = root["authInfo"]?.jsonObject ?: return null
        val token = auth["access_token"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
        val expires = auth["expires_in"]?.jsonPrimitive?.intOrNull?.toLong()
            ?: root["expiresInSeconds"]?.jsonPrimitive?.intOrNull?.toLong()
            ?: return null
        Bootstrap(token, expires)
    }.getOrNull()
}
