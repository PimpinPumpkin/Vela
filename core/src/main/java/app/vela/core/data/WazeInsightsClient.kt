package app.vela.core.data

import app.vela.core.model.LatLng
import app.vela.core.util.S2Cell
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPInputStream

/**
 * Fetches live crowd-reported alerts (`POLICE`, `CRASH`/`ACCIDENT`, `HAZARD`, `CLOSURE`, `JAM`,
 * `WEATHER`) from Waze mobile gRPC `InsightsServingExternal/getInsightsTile`.
 *
 * Authentication and routing flow matches Waze Android (`com.waze` 5.30.5.0):
 * 1. Automatic guest account provisioning (`Register` command on `rt.waze.com`), or optional user
 *    sign-in via Email + 6-digit inbox code (`VerifyEmailRequest` -> `CompleteVerifyEmailRequest`
 *    -> `RegisterConnect`).
 * 2. `ConfigurationDiscoveryService/GetEnvironmentDiscovery` maps coordinates to the active Waze
 *    shard (`wig-am.waze.com`, `wig-il.waze.com`, or `wig-row.waze.com`).
 * 3. `com.waze.auth.AuthService/getToken` on the shard returns `Authorization: Waze <token>`.
 * 4. `waze.insightsserving.InsightsServingExternal/getInsightsTile` per S2 level-10 cell token.
 */
object WazeInsightsClient {
    private const val DISCOVERY_HOST = "mobile.wazeapis.com"
    private const val HOST_AM = "wig-am.waze.com"
    private const val HOST_IL = "wig-il.waze.com"
    private const val HOST_ROW = "wig-row.waze.com"
    private const val COMMAND_URL = "https://rt.waze.com/rtserver/distrib/command"
    private const val CLIENT_VERSION = "5.30.5.0"
    private const val PROTOCOL_VERSION = 234
    private const val CELL_LEVEL = 10
    private const val TILE_CACHE_MS = 30_000L
    private const val GUEST_RETRY_MS = 60_000L

    private val MEDIA_GRPC = "application/grpc".toMediaType()
    private val MEDIA_TEXT = "text/plain; charset=utf-8".toMediaType()
    private val lock = Any()
    private val txSeq = AtomicInteger(1)
    private val tileCache = ConcurrentHashMap<String, CachedTile>()
    private val hostCache = ConcurrentHashMap<String, String>()
    private val hostTokenCache = ConcurrentHashMap<String, CachedToken>()

    private data class CachedTile(
        val fetchedAtMs: Long,
        val alerts: List<WazePoliceAlert>,
    )

    private data class CachedToken(
        val token: String,
        val expireTimeMs: Long,
    )

    data class AuthResult(
        val ok: Boolean,
        val error: String? = null,
    )

    data class EmailCodeChallenge(
        val ok: Boolean,
        val verificationToken: String = "",
        val pinDigits: Int = 6,
        val error: String? = null,
    )

    data class SessionSnapshot(
        val username: String,
        val password: String,
        val refreshToken: String,
        val accessToken: String,
        val accessTokenExpiryMs: Long,
        val sessionId: String,
        val serverSessionId: String,
        val installId: String,
        val isGuest: Boolean = false,
    )

    @Volatile var username: String = ""
        private set
    @Volatile private var password: String = ""
    @Volatile private var refreshToken: String = ""
    @Volatile private var accessToken: String = ""
    @Volatile private var accessTokenExpiryMs: Long = 0L
    @Volatile private var sessionId: String = ""
    @Volatile private var serverSessionId: String = ""
    @Volatile private var installId: String = UUID.randomUUID().toString()
    @Volatile private var sessionUuid: String = UUID.randomUUID().toString()
    @Volatile var isGuest: Boolean = false
        private set
    @Volatile var lastError: String? = null
        private set
    @Volatile private var lastGuestAttemptMs: Long = 0L

    /** Callback notified on the calling thread whenever tokens/session update so :app can persist. */
    @Volatile var onSessionChanged: ((SessionSnapshot) -> Unit)? = null

    @Volatile private var grpcHttp: OkHttpClient? = null

    fun hasCredentials(): Boolean =
        username.isNotBlank() && (password.isNotBlank() || refreshToken.isNotBlank())

    fun configure(
        username: String,
        password: String,
        refreshToken: String = "",
        accessToken: String = "",
        accessTokenExpiryMs: Long = 0L,
        sessionId: String = "",
        serverSessionId: String = "",
        installId: String = "",
        isGuest: Boolean = false,
    ) {
        synchronized(lock) {
            this.username = username.trim()
            this.password = password
            this.refreshToken = refreshToken
            this.accessToken = accessToken
            this.accessTokenExpiryMs = accessTokenExpiryMs
            this.sessionId = sessionId
            this.serverSessionId = serverSessionId
            if (installId.isNotBlank()) this.installId = installId
            this.isGuest = isGuest
            this.lastError = null
            hostTokenCache.clear()
        }
    }

    fun clear() {
        synchronized(lock) {
            username = ""
            password = ""
            refreshToken = ""
            accessToken = ""
            accessTokenExpiryMs = 0L
            sessionId = ""
            serverSessionId = ""
            isGuest = false
            lastError = null
            lastGuestAttemptMs = 0L
            tileCache.clear()
            hostTokenCache.clear()
        }
        notifySession()
    }

    fun snapshot(): SessionSnapshot = synchronized(lock) {
        SessionSnapshot(
            username = username,
            password = password,
            refreshToken = refreshToken,
            accessToken = accessToken,
            accessTokenExpiryMs = accessTokenExpiryMs,
            sessionId = sessionId,
            serverSessionId = serverSessionId,
            installId = installId,
            isGuest = isGuest,
        )
    }

    fun invalidateCache() {
        tileCache.clear()
    }

    /** Sends a 6-digit verification PIN code to [email] via Waze `VerifyEmailRequest`. */
    fun requestEmailCode(baseHttp: OkHttpClient, email: String): EmailCodeChallenge {
        val clean = email.trim()
        if (clean.isBlank() || '@' !in clean || '.' !in clean) {
            return EmailCodeChallenge(ok = false, error = "Enter a valid email address")
        }
        val http = client(baseHttp)
        val reqMsg = encodeVerifyEmailRequest(clean)

        return runCatching {
            val raw = postDistribCommand(http, 2452, reqMsg)
                ?: return EmailCodeChallenge(ok = false, error = "Waze server unreachable")
            val parsed = parseVerifyEmailResponse(raw)
            if (parsed.verificationToken.isNotBlank() && !parsed.hasStatusError) {
                EmailCodeChallenge(
                    ok = true,
                    verificationToken = parsed.verificationToken,
                    pinDigits = parsed.pinDigits.coerceIn(4, 8),
                )
            } else {
                val msg = parsed.errorMessage ?: mapVerifyEmailFailure(parsed.failureType)
                EmailCodeChallenge(ok = false, error = msg)
            }
        }.getOrElse { EmailCodeChallenge(ok = false, error = it.message ?: "Request failed") }
    }

    /**
     * Completes email verification with [verificationToken] and [pinCode] from the user's inbox,
     * exchanges the resulting registration token for Waze account credentials, and fetches an
     * initial auth token.
     */
    fun completeEmailSignIn(
        baseHttp: OkHttpClient,
        verificationToken: String,
        pinCode: String,
    ): AuthResult {
        val cleanPin = pinCode.trim()
        if (verificationToken.isBlank() || cleanPin.isBlank()) {
            return AuthResult(false, "Verification code required")
        }
        val http = client(baseHttp)
        return runCatching {
            val completeReq = encodeCompleteVerifyEmailRequest(verificationToken, cleanPin)
            val completeRaw = postDistribCommand(http, 2469, completeReq)
                ?: return AuthResult(false, "Waze server unreachable")
            val cv = parseCompleteVerifyEmailResponse(completeRaw)
            if (cv.hasStatusError || cv.registrationToken.isBlank()) {
                val msg = cv.errorMessage ?: mapCompleteVerifyFailure(cv.failureType)
                lastError = msg
                return AuthResult(false, msg)
            }

            val rcReq = ProtoWriter().apply {
                writeString(1, "email")
                writeString(2, cv.registrationToken)
                writeVarint(4, 1L) // RETURN_WAZE_ACCOUNT
                writeMessage(8) {
                    writeVarint(1, 0L)
                    writeVarint(2, 0L)
                }
                writeVarint(9, 1L) // uid_enabled
                writeVarint(10, 1L) // AccessTokenType.AS_IS
            }.toByteArray()
            val rcRaw = postDistribCommand(http, 2233, rcReq)
                ?: return AuthResult(false, "Waze server unreachable")
            val rc = parseRegisterConnectResponse(rcRaw)
            val resolvedUser = rc.userName.ifBlank { cv.email }
            if (resolvedUser.isBlank() || (rc.token.isBlank() && rc.password.isBlank())) {
                val msg = rc.errorMessage ?: "Could not sign in with verified email"
                lastError = msg
                return AuthResult(false, msg)
            }

            synchronized(lock) {
                username = resolvedUser
                password = rc.password
                refreshToken = rc.token
                accessToken = ""
                accessTokenExpiryMs = 0L
                sessionId = ""
                serverSessionId = ""
                isGuest = false
                lastError = null
                tileCache.clear()
                hostTokenCache.clear()
            }

            val tokResult = fetchAccessToken(http, host = HOST_ROW, forceRefresh = true)
            if (!tokResult.ok) {
                lastError = tokResult.error
                return AuthResult(false, tokResult.error ?: "Authentication failed")
            }
            lastError = null
            notifySession()
            AuthResult(true, null)
        }.getOrElse {
            val msg = it.message ?: "Verification failed"
            lastError = msg
            AuthResult(false, msg)
        }
    }

    /**
     * Fetches alerts covering [south, west, north, east] via S2 level-10 `getInsightsTile` calls.
     * Automatically provisions a local guest session when no Waze account is configured.
     * Returns `null` on auth/network failure (so callers do not cache), or a list when tiles
     * succeed.
     */
    fun fetchInBox(
        baseHttp: OkHttpClient,
        south: Double,
        west: Double,
        north: Double,
        east: Double,
    ): List<WazePoliceAlert>? {
        val http = client(baseHttp)
        if (!hasCredentials() && !ensureGuestCredentials(http)) return null

        val midLat = (south + north) * 0.5
        val midLng = if (west <= east) (west + east) * 0.5 else ((west + east + 360.0) * 0.5).let { if (it > 180.0) it - 360.0 else it }
        val host = resolveHost(http, midLat, midLng)
        if (!ensureToken(http, host)) return null

        val cells = S2Cell.cellsInBox(south, west, north, east, level = CELL_LEVEL, maxCells = 12)
        if (cells.isEmpty()) return emptyList()

        val now = System.currentTimeMillis()
        val results = ArrayList<WazePoliceAlert>()
        var anyTileOk = false
        var retriedAuth = false

        for (token in cells) {
            val cacheKey = "$host:$token"
            val cached = tileCache[cacheKey]
            if (cached != null && now - cached.fetchedAtMs < TILE_CACHE_MS) {
                anyTileOk = true
                results.addAll(cached.alerts)
                continue
            }
            var tile = fetchTile(http, host, token)
            if (tile.unauthenticated && !retriedAuth) {
                retriedAuth = true
                if (fetchAccessToken(http, host, forceRefresh = true).ok) {
                    tile = fetchTile(http, host, token)
                }
                if (tile.unauthenticated && isGuest && ensureGuestCredentials(http, force = true)) {
                    if (fetchAccessToken(http, host, forceRefresh = true).ok) {
                        tile = fetchTile(http, host, token)
                    }
                }
            }
            if (tile.alerts != null) {
                anyTileOk = true
                tileCache[cacheKey] = CachedTile(now, tile.alerts)
                results.addAll(tile.alerts)
            }
        }
        if (!anyTileOk) return null
        lastError = null

        val dedup = HashMap<String, WazePoliceAlert>(results.size)
        for (a in results) {
            if (a.isExpired(now)) continue
            if (inBox(a.loc, south, west, north, east)) {
                dedup[a.id] = a
            }
        }
        return dedup.values.toList()
    }

    private fun inBox(p: LatLng, south: Double, west: Double, north: Double, east: Double): Boolean {
        val latOk = p.lat in south..north
        val lngOk = if (west <= east) p.lng in west..east else p.lng >= west || p.lng <= east
        return latOk && lngOk
    }

    private fun client(base: OkHttpClient): OkHttpClient =
        grpcHttp ?: base.newBuilder()
            .callTimeout(15, TimeUnit.SECONDS)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
            .also { grpcHttp = it }

    private fun notifySession() {
        onSessionChanged?.invoke(snapshot())
    }

    private fun ensureGuestCredentials(http: OkHttpClient, force: Boolean = false): Boolean {
        synchronized(lock) {
            if (!force && hasCredentials()) return true
            val now = System.currentTimeMillis()
            if (!force && now - lastGuestAttemptMs < GUEST_RETRY_MS) return false
            lastGuestAttemptMs = now
        }
        val raw = runCatching { postDistribCommand(http, 2219, ByteArray(0)) }.getOrNull() ?: return false
        val parsed = parseRegisterResponse(raw)
        if (parsed.username.isBlank() || (parsed.token.isBlank() && parsed.password.isBlank())) {
            lastError = parsed.errorMessage ?: "Guest registration failed"
            return false
        }
        synchronized(lock) {
            username = parsed.username
            password = parsed.password
            refreshToken = parsed.token
            accessToken = ""
            accessTokenExpiryMs = 0L
            sessionId = ""
            serverSessionId = ""
            isGuest = true
            lastError = null
            hostTokenCache.clear()
        }
        notifySession()
        return true
    }

    private fun resolveHost(http: OkHttpClient, lat: Double, lng: Double): String {
        val key = "${(lat / 2.0).toInt()}:${(lng / 2.0).toInt()}"
        hostCache[key]?.let { return it }
        val reqMsg = ProtoWriter().apply {
            writeMessage(1) {
                writeVarint(101, kotlin.math.round(lng * 1_000_000.0).toInt().toLong() and 0xFFFFFFFFL)
                writeVarint(102, kotlin.math.round(lat * 1_000_000.0).toInt().toLong() and 0xFFFFFFFFL)
            }
        }.toByteArray()
        val call = grpcCall(
            http = http,
            host = DISCOVERY_HOST,
            path = "/com.waze.clientconfig.ConfigurationDiscoveryService/GetEnvironmentDiscovery",
            payload = reqMsg,
            authToken = null,
        )
        val resolved = if (call.status == 0 && call.payload != null) {
            parseEnvironmentDiscovery(call.payload)
        } else null
        val host = resolved ?: fallbackHost(lat, lng)
        hostCache[key] = host
        return host
    }

    private fun fallbackHost(lat: Double, lng: Double): String = when {
        lng < -25.0 -> HOST_AM
        lat in 29.3..33.5 && lng in 34.1..35.9 -> HOST_IL
        else -> HOST_ROW
    }

    private fun ensureToken(http: OkHttpClient, host: String): Boolean {
        val now = System.currentTimeMillis()
        val cached = hostTokenCache[host]
        if (cached != null && cached.token.isNotBlank() && (cached.expireTimeMs == 0L || cached.expireTimeMs - now > 60_000L)) {
            return true
        }
        return fetchAccessToken(http, host, forceRefresh = true).ok
    }

    private fun postDistribCommand(http: OkHttpClient, elementField: Int, elementPayload: ByteArray): ByteArray? {
        val clientInfo = encodeClientInfo()
        val batch1 = ProtoWriter().apply {
            writeMessage(1001) { writeBytes(2184, clientInfo) }
        }.toByteArray()
        val batch2 = ProtoWriter().apply {
            writeMessage(1001) { writeBytes(elementField, elementPayload) }
        }.toByteArray()
        val b64 = java.util.Base64.getEncoder()
        val bodyText = "ProtoBase64,${b64.encodeToString(batch1)}\nProtoBase64,${b64.encodeToString(batch2)}\n"
        val req = Request.Builder()
            .url(COMMAND_URL)
            .post(bodyText.toRequestBody(MEDIA_TEXT))
            .header("User-Agent", "Waze/$CLIENT_VERSION (Android)")
            .header("Sequence-Number", txSeq.getAndIncrement().toString())
            .header("X-Waze-Network-Version", "3")
            .header("X-Waze-Wait-Timeout", "10000")
            .build()
        return http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) null else resp.body.bytes()
        }
    }

    private fun fetchAccessToken(http: OkHttpClient, host: String, forceRefresh: Boolean): AuthResult {
        val now = System.currentTimeMillis()
        if (!forceRefresh) {
            val cached = hostTokenCache[host]
            if (cached != null && cached.token.isNotBlank() && cached.expireTimeMs > now + 60_000L) {
                return AuthResult(true, null)
            }
        }
        val reqProto = ProtoWriter().apply {
            val rt = refreshToken
            if (rt.isNotBlank()) {
                writeString(1, rt)
            } else {
                writeMessage(2) {
                    writeString(1, username)
                    writeString(2, password)
                }
            }
            writeBytes(3, encodeClientInfo())
        }.toByteArray()

        val call = grpcCall(
            http = http,
            host = host,
            path = "/com.waze.auth.AuthService/getToken",
            payload = reqProto,
            authToken = null,
        )
        if (call.status != 0 || call.payload == null) {
            val msg = "Auth gRPC status ${call.status}${call.message?.let { ": $it" } ?: ""}"
            lastError = msg
            return AuthResult(false, msg)
        }
        val resp = parseGetTokenResponse(call.payload)
        if (resp.token.isBlank()) {
            val msg = "Empty auth token"
            lastError = msg
            return AuthResult(false, msg)
        }
        val exp = if (resp.expireTimeMs > 0L) resp.expireTimeMs else System.currentTimeMillis() + 1800_000L
        synchronized(lock) {
            accessToken = resp.token
            accessTokenExpiryMs = exp
            hostTokenCache[host] = CachedToken(resp.token, exp)
            lastError = null
        }
        notifySession()
        return AuthResult(true, null)
    }

    private data class TileFetchResult(
        val alerts: List<WazePoliceAlert>? = null,
        val unauthenticated: Boolean = false,
    )

    private fun fetchTile(http: OkHttpClient, host: String, s2Token: String): TileFetchResult {
        val tok = hostTokenCache[host]?.token?.takeIf { it.isNotBlank() }
            ?: accessToken.takeIf { it.isNotBlank() }
            ?: return TileFetchResult(unauthenticated = true)
        val reqProto = encodeGetInsightsTileRequest(s2Token)
        val call = grpcCall(
            http = http,
            host = host,
            path = "/waze.insightsserving.InsightsServingExternal/getInsightsTile",
            payload = reqProto,
            authToken = tok,
        )
        if (call.status == 16) {
            lastError = "Waze token expired/rejected (gRPC 16)"
            return TileFetchResult(unauthenticated = true)
        }
        if (call.status != 0 || call.payload == null) {
            lastError = "Insights gRPC ${call.status}${call.message?.let { ": $it" } ?: ""}"
            return TileFetchResult()
        }
        lastError = null
        return TileFetchResult(alerts = parseGetInsightsTileResponse(call.payload))
    }

    private data class GrpcCallResult(
        val status: Int,
        val message: String?,
        val payload: ByteArray?,
    )

    private fun grpcCall(
        http: OkHttpClient,
        host: String,
        path: String,
        payload: ByteArray,
        authToken: String?,
    ): GrpcCallResult {
        val frame = frameGrpcMessage(payload)
        val reqBuilder = Request.Builder()
            .url("https://$host$path")
            .post(frame.toRequestBody(MEDIA_GRPC))
            .header("User-Agent", "grpc-java-okhttp/1.0")
            .header("TE", "trailers")
            .header("CLIENT-PLATFORM", "ANDROID")
            .header("CLIENT-VERSION", CLIENT_VERSION)
            .header("INSTALLATION-ID", installId)
            .header("TRANSACTION-ID", txSeq.getAndIncrement().toString())
        if (!authToken.isNullOrBlank()) {
            reqBuilder.header("Authorization", "Waze $authToken")
        }
        if (username.isNotBlank()) {
            reqBuilder.header("USER-NAME", username)
        }
        if (sessionId.isNotBlank()) {
            reqBuilder.header("CLIENT-SESSION", sessionId)
        }
        if (serverSessionId.isNotBlank()) {
            reqBuilder.header("SERVER-SESSION-UUID", serverSessionId)
        }
        return runCatching {
            http.newCall(reqBuilder.build()).execute().use { resp ->
                val rawBody = resp.body.bytes()
                val trailers = runCatching { resp.trailers() }.getOrNull()
                val statusStr = trailers?.get("grpc-status") ?: resp.header("grpc-status")
                val grpcMsg = trailers?.get("grpc-message") ?: resp.header("grpc-message")
                val encoding = resp.header("grpc-encoding")
                if (!resp.isSuccessful) {
                    return GrpcCallResult(-resp.code, "HTTP ${resp.code}", null)
                }
                val status = statusStr?.toIntOrNull() ?: if (rawBody.isNotEmpty()) 0 else -1
                val msgPayload = unframeGrpcMessage(rawBody, gzip = encoding.equals("gzip", ignoreCase = true))
                GrpcCallResult(status, grpcMsg, msgPayload)
            }
        }.getOrElse { GrpcCallResult(-1, it.message, null) }
    }

    internal fun frameGrpcMessage(payload: ByteArray): ByteArray {
        val out = ByteArray(5 + payload.size)
        out[0] = 0
        out[1] = ((payload.size ushr 24) and 0xFF).toByte()
        out[2] = ((payload.size ushr 16) and 0xFF).toByte()
        out[3] = ((payload.size ushr 8) and 0xFF).toByte()
        out[4] = (payload.size and 0xFF).toByte()
        System.arraycopy(payload, 0, out, 5, payload.size)
        return out
    }

    internal fun unframeGrpcMessage(frame: ByteArray, gzip: Boolean = false): ByteArray? {
        if (frame.size < 5) return null
        val compressed = (frame[0].toInt() and 0xFF) == 1
        val len = ((frame[1].toInt() and 0xFF) shl 24) or
            ((frame[2].toInt() and 0xFF) shl 16) or
            ((frame[3].toInt() and 0xFF) shl 8) or
            (frame[4].toInt() and 0xFF)
        if (len < 0 || 5 + len > frame.size) return null
        val msg = frame.copyOfRange(5, 5 + len)
        return if (compressed || gzip) GZIPInputStream(ByteArrayInputStream(msg)).use { it.readBytes() } else msg
    }

    private fun encodeClientInfo(): ByteArray = ProtoWriter().apply {
        writeVarint(1, PROTOCOL_VERSION.toLong())
        writeString(3, CLIENT_VERSION)
        writeString(17, installId)
        writeVarint(18, 50L) // ANDROID_DEVICE
        writeVarint(19, 1L)  // WAZE
        writeVarint(21, 3L)  // PRODUCTION
        writeString(26, sessionUuid)
        writeVarint(28, System.currentTimeMillis())
    }.toByteArray()

    internal fun encodeVerifyEmailRequest(email: String): ByteArray = ProtoWriter().apply {
        writeString(3, email)
        writeString(6, "WAZE_UID")
        writeVarint(9, 0L) // track_email_link = false
        writeVarint(10, 1L) // require_pin_code = true
        writeVarint(11, 1L) // use_new_error_scheme = true
    }.toByteArray()

    internal fun encodeCompleteVerifyEmailRequest(verificationToken: String, pinCode: String): ByteArray = ProtoWriter().apply {
        writeString(1, verificationToken)
        // Omit email_token (field 2) when verifying via PIN; proto2 hasEmailToken() must be false.
        writeString(3, pinCode)
        writeVarint(4, 1L) // use_new_error_scheme
    }.toByteArray()

    internal fun encodeGetInsightsTileRequest(s2Token: String): ByteArray = ProtoWriter().apply {
        writeMessage(1) {
            writeString(1, s2Token)
        }
        // InsightType: ALERT=2, CLOSURE=3, WEATHER=4
        writeVarint(2, 2L)
        writeVarint(2, 3L)
        writeVarint(2, 4L)
    }.toByteArray()

    internal fun parseEnvironmentDiscovery(bytes: ByteArray): String? {
        var hostUrl: String? = null
        var env = 0
        val r = ProtoReader(bytes)
        while (r.hasMore()) {
            val (f, w) = r.key()
            when {
                f == 1 && w == 2 -> hostUrl = r.string().trim()
                f == 2 && w == 0 -> env = r.varint().toInt()
                else -> r.skip(w)
            }
        }
        if (!hostUrl.isNullOrBlank()) return hostUrl.removePrefix("https://").removePrefix("http://").substringBefore('/')
        return when (env) {
            1 -> HOST_IL
            2 -> HOST_AM
            3 -> HOST_ROW
            else -> null
        }
    }

    internal data class RegisterParsed(
        val username: String = "",
        val password: String = "",
        val token: String = "",
        val errorMessage: String? = null,
    )

    internal fun parseRegisterResponse(bytes: ByteArray): RegisterParsed {
        var user = ""
        var pass = ""
        var tok = ""
        var errMsg: String? = null
        forEachElement(bytes) { elemField, elemReader ->
            when (elemField) {
                2220 -> {
                    while (elemReader.hasMore()) {
                        val (rf, rw) = elemReader.key()
                        when {
                            rf == 1 && rw == 2 -> user = elemReader.string()
                            rf == 2 && rw == 2 -> pass = elemReader.string()
                            rf == 3 && rw == 2 -> tok = elemReader.string()
                            else -> elemReader.skip(rw)
                        }
                    }
                }
                2223 -> errMsg = "Waze guest registration refused"
                2003 -> errMsg = parseErrorElement(elemReader) ?: errMsg
                32766 -> errMsg = parseBridgeErrorMessage(elemReader) ?: errMsg
                else -> return@forEachElement false
            }
            true
        }
        return RegisterParsed(user, pass, tok, errMsg)
    }

    internal data class VerifyEmailParsed(
        val verificationToken: String = "",
        val pinDigits: Int = 6,
        val failureType: Int? = null,
        val hasStatusError: Boolean = false,
        val errorMessage: String? = null,
    )

    internal fun parseVerifyEmailResponse(bytes: ByteArray): VerifyEmailParsed {
        var token = ""
        var digits = 6
        var failureType: Int? = null
        var hasStatusError = false
        var errMsg: String? = null
        forEachElement(bytes) { elemField, elemReader ->
            when (elemField) {
                2453 -> {
                    while (elemReader.hasMore()) {
                        val (vf, vw) = elemReader.key()
                        when {
                            vf == 1 && vw == 2 -> {
                                val (bad, msg) = parseLinqmapStatus(elemReader.subReader())
                                if (bad) hasStatusError = true
                                if (msg != null && errMsg == null) errMsg = msg
                            }
                            vf == 2 && vw == 0 -> failureType = elemReader.varint().toInt()
                            vf == 6 && vw == 2 -> token = elemReader.string()
                            vf == 8 && vw == 0 -> digits = elemReader.varint().toInt()
                            else -> elemReader.skip(vw)
                        }
                    }
                }
                2003 -> errMsg = parseErrorElement(elemReader) ?: errMsg
                32766 -> errMsg = parseBridgeErrorMessage(elemReader) ?: errMsg
                else -> return@forEachElement false
            }
            true
        }
        return VerifyEmailParsed(token, digits, failureType, hasStatusError, errMsg)
    }

    internal data class CompleteVerifyParsed(
        val email: String = "",
        val registrationToken: String = "",
        val failureType: Int? = null,
        val hasStatusError: Boolean = false,
        val errorMessage: String? = null,
    )

    internal fun parseCompleteVerifyEmailResponse(bytes: ByteArray): CompleteVerifyParsed {
        var email = ""
        var regToken = ""
        var failureType: Int? = null
        var hasStatusError = false
        var errMsg: String? = null
        forEachElement(bytes) { elemField, elemReader ->
            when (elemField) {
                2470 -> {
                    while (elemReader.hasMore()) {
                        val (cf, cw) = elemReader.key()
                        when {
                            cf == 1 && cw == 2 -> {
                                val (bad, msg) = parseLinqmapStatus(elemReader.subReader())
                                if (bad) hasStatusError = true
                                if (msg != null && errMsg == null) errMsg = msg
                            }
                            cf == 2 && cw == 0 -> failureType = elemReader.varint().toInt()
                            cf == 4 && cw == 2 -> email = elemReader.string()
                            cf == 7 && cw == 2 -> regToken = elemReader.string()
                            else -> elemReader.skip(cw)
                        }
                    }
                }
                2003 -> errMsg = parseErrorElement(elemReader) ?: errMsg
                32766 -> errMsg = parseBridgeErrorMessage(elemReader) ?: errMsg
                else -> return@forEachElement false
            }
            true
        }
        return CompleteVerifyParsed(email, regToken, failureType, hasStatusError, errMsg)
    }

    internal data class RegisterConnectParsed(
        val userName: String = "",
        val password: String = "",
        val email: String = "",
        val token: String = "",
        val errorMessage: String? = null,
    )

    internal fun parseRegisterConnectResponse(bytes: ByteArray): RegisterConnectParsed {
        var user = ""
        var pass = ""
        var email = ""
        var tok = ""
        var errMsg: String? = null
        forEachElement(bytes) { elemField, elemReader ->
            when (elemField) {
                2448 -> {
                    while (elemReader.hasMore()) {
                        val (rf, rw) = elemReader.key()
                        when {
                            rf == 1 && rw == 2 -> user = elemReader.string()
                            rf == 2 && rw == 2 -> pass = elemReader.string()
                            rf == 7 && rw == 2 -> email = elemReader.string()
                            rf == 10 && rw == 2 -> tok = elemReader.string()
                            else -> elemReader.skip(rw)
                        }
                    }
                }
                2003 -> errMsg = parseErrorElement(elemReader) ?: errMsg
                32766 -> errMsg = parseBridgeErrorMessage(elemReader) ?: errMsg
                else -> return@forEachElement false
            }
            true
        }
        return RegisterConnectParsed(user, pass, email, tok, errMsg)
    }

    private inline fun forEachElement(bytes: ByteArray, onElem: (Int, ProtoReader) -> Boolean) {
        val batch = ProtoReader(bytes)
        while (batch.hasMore()) {
            val (f, w) = batch.key()
            if (f == 1001 && w == 2) {
                val elem = batch.subReader()
                while (elem.hasMore()) {
                    val (ef, ew) = elem.key()
                    if (ew == 2) {
                        val sub = elem.subReader()
                        if (!onElem(ef, sub)) {
                            // unconsumed sub is safe; sub had its own pos/end
                        }
                    } else {
                        elem.skip(ew)
                    }
                }
            } else {
                batch.skip(w)
            }
        }
    }

    private fun parseLinqmapStatus(r: ProtoReader): Pair<Boolean, String?> {
        var code = 0
        var msg: String? = null
        while (r.hasMore()) {
            val (f, w) = r.key()
            when {
                f == 1 && w == 0 -> code = r.varint().toInt()
                f == 2 && w == 2 -> msg = r.string().takeIf { it.isNotBlank() }
                else -> r.skip(w)
            }
        }
        return (code != 0) to msg
    }

    private fun parseErrorElement(r: ProtoReader): String? {
        var msg: String? = null
        while (r.hasMore()) {
            val (f, w) = r.key()
            when {
                f == 2 && w == 2 -> msg = r.string().takeIf { it.isNotBlank() } ?: msg
                f == 10104 && w == 2 -> {
                    var title: String? = null
                    var body: String? = null
                    val ui = r.subReader()
                    while (ui.hasMore()) {
                        val (uf, uw) = ui.key()
                        when {
                            uf == 1 && uw == 2 -> title = ui.string().takeIf { it.isNotBlank() }
                            uf == 2 && uw == 2 -> body = ui.string().takeIf { it.isNotBlank() }
                            else -> ui.skip(uw)
                        }
                    }
                    msg = listOfNotNull(title, body).joinToString(": ").ifBlank { null } ?: msg
                }
                else -> r.skip(w)
            }
        }
        return msg
    }

    private fun parseBridgeErrorMessage(r: ProtoReader): String? {
        var title: String? = null
        var body: String? = null
        while (r.hasMore()) {
            val (f, w) = r.key()
            if (f == 3174 && w == 2) {
                val ui = r.subReader()
                while (ui.hasMore()) {
                    val (uf, uw) = ui.key()
                    when {
                        uf == 1 && uw == 2 -> title = ui.string().takeIf { it.isNotBlank() }
                        uf == 2 && uw == 2 -> body = ui.string().takeIf { it.isNotBlank() }
                        else -> ui.skip(uw)
                    }
                }
            } else {
                r.skip(w)
            }
        }
        return listOfNotNull(title, body).joinToString(": ").ifBlank { null }
    }

    private fun mapVerifyEmailFailure(code: Int?): String = when (code) {
        1 -> "Invalid email address"
        4 -> "Too many verification attempts. Try again later."
        else -> "Could not send verification email"
    }

    private fun mapCompleteVerifyFailure(code: Int?): String = when (code) {
        3 -> "Incorrect verification code"
        8 -> "Verification code expired. Request a new one."
        2 -> "Too many attempts. Try again later."
        0, 7 -> "Verification session expired. Send a new code."
        else -> "Verification failed"
    }

    internal data class TokenParsed(
        val token: String = "",
        val expireTimeMs: Long = 0L,
    )

    internal fun parseGetTokenResponse(bytes: ByteArray): TokenParsed {
        var tok = ""
        var exp = 0L
        val r = ProtoReader(bytes)
        while (r.hasMore()) {
            val (f, w) = r.key()
            when {
                f == 1 && w == 2 -> tok = r.string()
                f == 2 && w == 0 -> exp = r.varint()
                else -> r.skip(w)
            }
        }
        return TokenParsed(tok, exp)
    }

    internal fun parseGetInsightsTileResponse(bytes: ByteArray): List<WazePoliceAlert> {
        val out = ArrayList<WazePoliceAlert>()
        val root = ProtoReader(bytes)
        while (root.hasMore()) {
            val (f, w) = root.key()
            if (f == 1 && w == 2) {
                val tile = root.subReader()
                while (tile.hasMore()) {
                    val (tf, tw) = tile.key()
                    if (tf == 2 && tw == 2) {
                        parseInsight(tile.subReader())?.let { out.add(it) }
                    } else {
                        tile.skip(tw)
                    }
                }
            } else {
                root.skip(w)
            }
        }
        return out
    }

    private fun parseInsight(r: ProtoReader): WazePoliceAlert? {
        var loc: LatLng? = null
        var s2FallbackToken: String? = null
        var alertId: String? = null
        var thumbs = 0
        var rawType: String? = null
        var pubMillis = 0L
        var isClosure = false
        var closureReason = 0
        var isWeather = false

        while (r.hasMore()) {
            val (f, w) = r.key()
            when {
                f == 1 && w == 2 -> loc = parsePointInsightInfo(r.subReader()) ?: loc
                f == 5 && w == 2 -> {
                    val s2 = r.subReader()
                    while (s2.hasMore()) {
                        val (sf, sw) = s2.key()
                        if (sf == 1 && sw == 2) s2FallbackToken = s2.string() else s2.skip(sw)
                    }
                }
                f == 3 && w == 2 -> {
                    val a = r.subReader()
                    while (a.hasMore()) {
                        val (af, aw) = a.key()
                        when {
                            af == 1 && aw == 2 -> alertId = a.string()
                            af == 2 && aw == 0 -> thumbs = a.varint().toInt()
                            af == 3 && aw == 2 -> rawType = a.string()
                            af == 5 && aw == 2 -> pubMillis = parseReportingInfoTime(a.subReader())
                            else -> a.skip(aw)
                        }
                    }
                }
                f == 4 && w == 2 -> {
                    isClosure = true
                    val c = r.subReader()
                    while (c.hasMore()) {
                        val (cf, cw) = c.key()
                        when {
                            cf == 1 && cw == 2 -> alertId = c.string()
                            cf == 3 && cw == 0 -> closureReason = c.varint().toInt()
                            cf == 6 && cw == 2 -> pubMillis = parseReportingInfoTime(c.subReader())
                            else -> c.skip(cw)
                        }
                    }
                }
                f == 6 && w == 2 -> {
                    isWeather = true
                    val wt = r.subReader()
                    while (wt.hasMore()) {
                        val (wf, ww) = wt.key()
                        if (wf == 1 && ww == 2) {
                            val snap = wt.subReader()
                            while (snap.hasMore()) {
                                val (sf, sw) = snap.key()
                                if (sf == 1 && sw == 2 && pubMillis == 0L) pubMillis = parseTimestampMillis(snap.subReader()) else snap.skip(sw)
                            }
                        } else wt.skip(ww)
                    }
                }
                else -> r.skip(w)
            }
        }

        val resolvedLoc = loc ?: s2FallbackToken?.let { parseS2TokenCenter(it) } ?: return null
        val normalizedType: String
        val subtype: String?
        if (isClosure) {
            normalizedType = "ROAD_CLOSED"
            subtype = when (closureReason) {
                2 -> "ROAD_CLOSED_HAZARD"
                3 -> "ROAD_CLOSED_CONSTRUCTION"
                4 -> "ROAD_CLOSED_EVENT"
                else -> "ROAD_CLOSED"
            }
        } else if (isWeather && rawType.isNullOrBlank()) {
            normalizedType = "HAZARD"
            subtype = "HAZARD_WEATHER"
        } else {
            val rt = rawType?.takeIf { it.isNotBlank() } ?: return null
            val u = rt.uppercase(Locale.US)
            normalizedType = when {
                u.contains("POLICE") || u.contains("CAMERA") || u.contains("SPEED_CAM") -> "POLICE"
                u.contains("CRASH") || u.contains("ACCIDENT") -> "ACCIDENT"
                u.contains("CLOSURE") || u.contains("ROAD_CLOSED") -> "ROAD_CLOSED"
                u.contains("JAM") || u.contains("TRAFFIC") -> "JAM"
                else -> "HAZARD"
            }
            subtype = rt
        }

        val finalId = alertId?.takeIf { it.isNotBlank() }
            ?: String.format(Locale.US, "%s_%.5f,%.5f", normalizedType.lowercase(Locale.US), resolvedLoc.lat, resolvedLoc.lng)

        return WazePoliceAlert(
            id = finalId,
            loc = resolvedLoc,
            type = normalizedType,
            subtype = subtype,
            nThumbsUp = thumbs,
            pubMillis = if (pubMillis > 0L) pubMillis else System.currentTimeMillis(),
        )
    }

    private fun parsePointInsightInfo(r: ProtoReader): LatLng? {
        var loc: LatLng? = null
        while (r.hasMore()) {
            val (f, w) = r.key()
            if (f == 1 && w == 2) {
                val pg = r.subReader()
                while (pg.hasMore()) {
                    val (pf, pw) = pg.key()
                    if (pf == 1 && pw == 2) {
                        val coord = pg.subReader()
                        var lonE6: Int? = null
                        var latE6: Int? = null
                        while (coord.hasMore()) {
                            val (cf, cw) = coord.key()
                            when {
                                cf == 101 && cw == 0 -> lonE6 = coord.varint().toInt()
                                cf == 102 && cw == 0 -> latE6 = coord.varint().toInt()
                                else -> coord.skip(cw)
                            }
                        }
                        if (latE6 != null && lonE6 != null) {
                            loc = LatLng(latE6 / 1_000_000.0, lonE6 / 1_000_000.0)
                        }
                    } else pg.skip(pw)
                }
            } else r.skip(w)
        }
        return loc
    }

    private fun parseReportingInfoTime(r: ProtoReader): Long {
        var ms = 0L
        while (r.hasMore()) {
            val (f, w) = r.key()
            if (f == 2 && w == 2) ms = parseTimestampMillis(r.subReader()) else r.skip(w)
        }
        return ms
    }

    private fun parseTimestampMillis(r: ProtoReader): Long {
        var sec = 0L
        while (r.hasMore()) {
            val (f, w) = r.key()
            if (f == 1 && w == 0) sec = r.varint() else r.skip(w)
        }
        return if (sec > 0L) sec * 1000L else 0L
    }

    private fun parseS2TokenCenter(token: String): LatLng? {
        if (token.isBlank() || token == "X") return null
        val padded = token.lowercase(Locale.US).padEnd(16, '0')
        val id = runCatching { java.lang.Long.parseUnsignedLong(padded, 16) }.getOrNull() ?: return null
        return S2Cell.center(id)
    }

    private class ProtoWriter {
        private val out = ByteArrayOutputStream()

        fun writeVarint(field: Int, v: Long) {
            rawVarint(((field shl 3) or 0).toLong())
            rawVarint(v)
        }

        fun writeString(field: Int, s: String) {
            writeBytes(field, s.toByteArray(Charsets.UTF_8))
        }

        fun writeBytes(field: Int, bytes: ByteArray) {
            rawVarint(((field shl 3) or 2).toLong())
            rawVarint(bytes.size.toLong())
            out.write(bytes)
        }

        inline fun writeMessage(field: Int, block: ProtoWriter.() -> Unit) {
            val nested = ProtoWriter().apply(block).toByteArray()
            writeBytes(field, nested)
        }

        fun toByteArray(): ByteArray = out.toByteArray()

        private fun rawVarint(value: Long) {
            var v = value
            while (true) {
                if ((v and 0x7FL.inv()) == 0L) {
                    out.write(v.toInt())
                    return
                }
                out.write((v.toInt() and 0x7F) or 0x80)
                v = v ushr 7
            }
        }
    }

    private class ProtoReader(
        private val b: ByteArray,
        private var pos: Int = 0,
        private val end: Int = b.size,
    ) {
        fun hasMore(): Boolean = pos < end

        fun key(): Pair<Int, Int> {
            val k = varint().toInt()
            return (k ushr 3) to (k and 7)
        }

        fun varint(): Long {
            var res = 0L
            var shift = 0
            while (pos < end && shift < 64) {
                val c = b[pos++].toInt() and 0xFF
                res = res or ((c and 0x7F).toLong() shl shift)
                if (c and 0x80 == 0) return res
                shift += 7
            }
            return res
        }

        fun string(): String {
            val len = varint().toInt().coerceAtLeast(0).coerceAtMost(end - pos)
            val s = String(b, pos, len, Charsets.UTF_8)
            pos += len
            return s
        }

        fun subReader(): ProtoReader {
            val len = varint().toInt().coerceAtLeast(0).coerceAtMost(end - pos)
            val sub = ProtoReader(b, pos, pos + len)
            pos += len
            return sub
        }

        fun skip(wire: Int) {
            when (wire) {
                0 -> varint()
                1 -> pos = (pos + 8).coerceAtMost(end)
                2 -> {
                    val len = varint().toInt().coerceAtLeast(0)
                    pos = (pos + len).coerceAtMost(end)
                }
                5 -> pos = (pos + 4).coerceAtMost(end)
                else -> pos = end
            }
        }
    }
}
