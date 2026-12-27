package app.vela.ui

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import app.vela.core.data.WazeAlertCategory
import app.vela.core.data.WazeInsightsClient

/**
 * Preferences for crowdsourced incident reports from Waze.
 * Supports granular toggles for individual alert categories, spoken warnings, and Waze account session.
 */
object WazeAlertsPrefs {
    val masterOn = mutableStateOf(true)
    val wazeSignedIn = mutableStateOf(false)
    val wazeIsGuest = mutableStateOf(false)
    val wazeUsername = mutableStateOf("")
    val wazeLastError = mutableStateOf<String?>(null)

    // Category toggles
    val policeOn = mutableStateOf(true)
    val evadePoliceOn = mutableStateOf(false)
    val accidentsOn = mutableStateOf(true)
    val hazardsOn = mutableStateOf(true)
    val closuresOn = mutableStateOf(true)
    val jamsOn = mutableStateOf(true)

    // Spoken navigation warnings
    val policeWarnOn = mutableStateOf(false)
    val accidentsWarnOn = mutableStateOf(false)
    val hazardsWarnOn = mutableStateOf(false)
    val closuresWarnOn = mutableStateOf(true)  // default on: closure on your route is always relevant
    val jamsWarnOn = mutableStateOf(false)

    fun init(context: Context) {
        val p = prefs(context)
        masterOn.value = p.getBoolean(KEY_MASTER, true)
        policeOn.value = p.getBoolean(KEY_POLICE, true)
        evadePoliceOn.value = p.getBoolean(KEY_EVADE_POLICE, false)
        accidentsOn.value = p.getBoolean(KEY_ACCIDENTS, true)
        hazardsOn.value = p.getBoolean(KEY_HAZARDS, true)
        closuresOn.value = p.getBoolean(KEY_CLOSURES, true)
        jamsOn.value = p.getBoolean(KEY_JAMS, true)

        policeWarnOn.value = p.getBoolean(KEY_POLICE_WARN, false)
        accidentsWarnOn.value = p.getBoolean(KEY_ACCIDENTS_WARN, false)
        hazardsWarnOn.value = p.getBoolean(KEY_HAZARDS_WARN, false)
        closuresWarnOn.value = p.getBoolean(KEY_CLOSURES_WARN, true)
        jamsWarnOn.value = p.getBoolean(KEY_JAMS_WARN, false)

        val auth = authPrefs(context)
        WazeInsightsClient.configure(
            username = auth.getString(KEY_WAZE_USER, "") ?: "",
            password = auth.getString(KEY_WAZE_PASS, "") ?: "",
            refreshToken = auth.getString(KEY_WAZE_REFRESH, "") ?: "",
            accessToken = auth.getString(KEY_WAZE_TOKEN, "") ?: "",
            accessTokenExpiryMs = auth.getLong(KEY_WAZE_TOKEN_EXP, 0L),
            sessionId = auth.getString(KEY_WAZE_SID, "") ?: "",
            serverSessionId = auth.getString(KEY_WAZE_SSID, "") ?: "",
            installId = auth.getString(KEY_WAZE_INSTALL, "") ?: "",
            isGuest = auth.getBoolean(KEY_WAZE_IS_GUEST, false),
        )
        WazeInsightsClient.onSessionChanged = { snap -> persistSnapshot(context, snap) }
        syncStatusFromClient()
    }

    fun syncStatusFromClient() {
        wazeSignedIn.value = WazeInsightsClient.hasCredentials() && !WazeInsightsClient.isGuest
        wazeIsGuest.value = WazeInsightsClient.hasCredentials() && WazeInsightsClient.isGuest
        wazeUsername.value = WazeInsightsClient.username
        wazeLastError.value = WazeInsightsClient.lastError
    }

    fun persistSnapshot(context: Context, snap: WazeInsightsClient.SessionSnapshot = WazeInsightsClient.snapshot()) {
        authPrefs(context).edit()
            .putString(KEY_WAZE_USER, snap.username)
            .putString(KEY_WAZE_PASS, snap.password)
            .putString(KEY_WAZE_REFRESH, snap.refreshToken)
            .putString(KEY_WAZE_TOKEN, snap.accessToken)
            .putLong(KEY_WAZE_TOKEN_EXP, snap.accessTokenExpiryMs)
            .putString(KEY_WAZE_SID, snap.sessionId)
            .putString(KEY_WAZE_SSID, snap.serverSessionId)
            .putString(KEY_WAZE_INSTALL, snap.installId)
            .putBoolean(KEY_WAZE_IS_GUEST, snap.isGuest)
            .apply()
        syncStatusFromClient()
    }

    fun clearAccount(context: Context) {
        WazeInsightsClient.clear()
        authPrefs(context).edit().clear().apply()
        syncStatusFromClient()
    }

    fun setMaster(context: Context, value: Boolean) {
        masterOn.value = value
        prefs(context).edit().putBoolean(KEY_MASTER, value).apply()
    }

    fun setPolice(context: Context, value: Boolean) {
        policeOn.value = value
        prefs(context).edit().putBoolean(KEY_POLICE, value).apply()
    }

    fun setEvadePolice(context: Context, value: Boolean) {
        evadePoliceOn.value = value
        prefs(context).edit().putBoolean(KEY_EVADE_POLICE, value).apply()
    }

    fun evadePoliceEffective(): Boolean = masterOn.value && policeOn.value && evadePoliceOn.value

    fun setAccidents(context: Context, value: Boolean) {
        accidentsOn.value = value
        prefs(context).edit().putBoolean(KEY_ACCIDENTS, value).apply()
    }

    fun setHazards(context: Context, value: Boolean) {
        hazardsOn.value = value
        prefs(context).edit().putBoolean(KEY_HAZARDS, value).apply()
    }

    fun setClosures(context: Context, value: Boolean) {
        closuresOn.value = value
        prefs(context).edit().putBoolean(KEY_CLOSURES, value).apply()
    }

    fun setJams(context: Context, value: Boolean) {
        jamsOn.value = value
        prefs(context).edit().putBoolean(KEY_JAMS, value).apply()
    }

    fun setPoliceWarn(context: Context, value: Boolean) {
        policeWarnOn.value = value
        prefs(context).edit().putBoolean(KEY_POLICE_WARN, value).apply()
    }

    fun setAccidentsWarn(context: Context, value: Boolean) {
        accidentsWarnOn.value = value
        prefs(context).edit().putBoolean(KEY_ACCIDENTS_WARN, value).apply()
    }

    fun setHazardsWarn(context: Context, value: Boolean) {
        hazardsWarnOn.value = value
        prefs(context).edit().putBoolean(KEY_HAZARDS_WARN, value).apply()
    }

    fun setClosuresWarn(context: Context, value: Boolean) {
        closuresWarnOn.value = value
        prefs(context).edit().putBoolean(KEY_CLOSURES_WARN, value).apply()
    }

    fun setJamsWarn(context: Context, value: Boolean) {
        jamsWarnOn.value = value
        prefs(context).edit().putBoolean(KEY_JAMS_WARN, value).apply()
    }

    fun enabledCategories(): Set<WazeAlertCategory> {
        if (!masterOn.value) return emptySet()
        val set = mutableSetOf<WazeAlertCategory>()
        if (policeOn.value) set.add(WazeAlertCategory.POLICE)
        if (accidentsOn.value) set.add(WazeAlertCategory.ACCIDENT)
        if (hazardsOn.value) set.add(WazeAlertCategory.HAZARD)
        if (closuresOn.value) set.add(WazeAlertCategory.ROAD_CLOSED)
        if (jamsOn.value) set.add(WazeAlertCategory.JAM)
        return set
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private fun authPrefs(c: Context) = c.getSharedPreferences("vela_waze_auth", Context.MODE_PRIVATE)

    private const val KEY_WAZE_USER = "waze_username"
    private const val KEY_WAZE_PASS = "waze_password"
    private const val KEY_WAZE_REFRESH = "waze_refresh_token"
    private const val KEY_WAZE_TOKEN = "waze_access_token"
    private const val KEY_WAZE_TOKEN_EXP = "waze_access_token_exp"
    private const val KEY_WAZE_SID = "waze_session_id"
    private const val KEY_WAZE_SSID = "waze_server_session_id"
    private const val KEY_WAZE_INSTALL = "waze_install_id"
    private const val KEY_WAZE_IS_GUEST = "waze_is_guest"

    private const val KEY_MASTER = "waze_alerts_master_on"
    private const val KEY_POLICE = "waze_alerts_police_on"
    private const val KEY_EVADE_POLICE = "waze_evade_police_on"
    private const val KEY_ACCIDENTS = "waze_alerts_accidents_on"
    private const val KEY_HAZARDS = "waze_alerts_hazards_on"
    private const val KEY_CLOSURES = "waze_alerts_closures_on"
    private const val KEY_JAMS = "waze_alerts_jams_on"

    private const val KEY_POLICE_WARN = "waze_alerts_police_warn_on"
    private const val KEY_ACCIDENTS_WARN = "waze_alerts_accidents_warn_on"
    private const val KEY_HAZARDS_WARN = "waze_alerts_hazards_warn_on"
    private const val KEY_CLOSURES_WARN = "waze_alerts_closures_warn_on"
    private const val KEY_JAMS_WARN = "waze_alerts_jams_warn_on"
}
