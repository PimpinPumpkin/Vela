package app.vela.diag

import android.content.Context

/**
 * The user's settings as one line, for a crash report and a recorded drive: a bug that only
 * happens with a certain mix of switches is otherwise guesswork. Switches, numbers and short
 * option names only. Anything that could be a place, a name or a file is left out: free text, and
 * every key that holds a position, an address, a contact, a provider or a font.
 */
object SettingsDump {
    /** Key words whose number could be a position or machine state: never written. */
    private val NUMBER_SKIP = setOf("lat", "lng", "lon", "loc", "ms", "at", "stamp", "session", "seen", "code")
    /** Key words whose text could be a place, a name or a file: never written. */
    private val TEXT_SKIP = NUMBER_SKIP + setOf(
        "home", "work", "addr", "address", "font", "provider", "contact", "contacts", "name", "query",
        "recent", "token", "key", "dismiss", "dismissed",
    )
    private val OPTION = Regex("^[A-Za-z0-9_.:-]{1,24}$")

    /** The preference files whose choices the line carries; the units file's keys get a `units.` prefix. */
    private val FILES = listOf("vela_settings" to "", "vela_units" to "units.")

    fun line(context: Context): String = runCatching {
        FILES.flatMap { (file, prefix) ->
            context.getSharedPreferences(file, Context.MODE_PRIVATE).all.entries
                .filter { (k, v) -> keep(k, v) }
                .map { (k, v) -> prefix + k to v }
        }
            .sortedBy { it.first }
            .joinToString(" ") { (k, v) -> "$k=" + if (v is Boolean) (if (v) "1" else "0") else v }
    }.getOrDefault("")

    /**
     * Whether [key] and its [value] go on the line. A switch always does: true or false says
     * nothing about a place. A number does unless a word of its key ([NUMBER_SKIP], split on `_`,
     * `.` and `-`) says it could be a position or a time. Text does only when it is a short option
     * name and no word of its key ([TEXT_SKIP]) says it could hold a place, a name or a file. Whole
     * words, so a key that merely contains "loc" (`flock_cameras_on`, `nav_on_lock_screen`) or
     * "name" (`spoken_road_names`) is kept.
     */
    internal fun keep(key: String, value: Any?): Boolean {
        val words = key.lowercase().split('_', '.', '-')
        return when (value) {
            is Boolean -> true
            is Int, is Long, is Float -> words.none { it in NUMBER_SKIP }
            is String -> OPTION.matches(value) && words.none { it in TEXT_SKIP }
            else -> false
        }
    }

    /**
     * How Vela reads the device's input, for a report where taps do nothing (issue #744, a head
     * unit whose hardware buttons may register as a D-pad): whether it has a touchscreen, whether
     * Vela treats it as keypad-first (`isDpadFirstDevice`), and the physical input devices that
     * report a D-pad, by their driver names. Words, never a position.
     */
    fun input(context: Context): String = runCatching {
        val touch = context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_TOUCHSCREEN)
        val pads = ArrayList<String>()
        for (id in android.view.InputDevice.getDeviceIds()) {
            val d = android.view.InputDevice.getDevice(id) ?: continue
            val virtual = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) d.isVirtual else id < 0
            if (!virtual && (d.sources and android.view.InputDevice.SOURCE_DPAD) == android.view.InputDevice.SOURCE_DPAD) pads += d.name
        }
        "touchscreen=${if (touch) "yes" else "no"} keypadFirst=${if (app.vela.ui.isDpadFirstDevice(context)) "yes" else "no"} dpadDevices=" +
            (pads.joinToString(";").ifEmpty { "none" })
    }.getOrDefault("unknown")

    /**
     * Where fixes come from, for a recorded drive's `location:` note: whether location is off, the
     * location providers that are on and those that are off, whether the phone has a geocoder
     * (`Geocoder.isPresent`), and GrapheneOS's network location, SUPL, PSDS and geocoder choices,
     * which it keeps in `Settings.Global` under the [GRAPHENEOS] keys (absent on other phones).
     * Words, never a position. GrapheneOS declares those keys without `@Readable`, so its settings
     * provider refuses an app's read of them with a SecurityException. Each key is read on its own:
     * a refused one is written `unreadable` and cannot blank the rest of the note.
     */
    fun location(context: Context): String {
        val lm = runCatching { context.getSystemService(Context.LOCATION_SERVICE) as android.location.LocationManager }.getOrNull()
        val all = lm?.let { m -> runCatching { m.allProviders }.getOrNull() }
        val on = if (lm == null || all == null) null else all.filter { p -> runCatching { lm.isProviderEnabled(p) }.getOrDefault(false) }
        val locationOn = if (lm != null && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
            runCatching { lm.isLocationEnabled }.getOrNull()
        } else null
        val geocoder = runCatching { android.location.Geocoder.isPresent() }.getOrNull()
        val cr = context.contentResolver
        return locationNote(locationOn, all, on, geocoder) { key -> android.provider.Settings.Global.getInt(cr, key, -1) }
    }

    /** GrapheneOS's location choices in `Settings.Global`: each key and the names of its values, by number. */
    private val GRAPHENEOS = listOf(
        "network_location" to arrayOf("off", "apple", "grapheneos_proxy", "apple_china"),
        "force_disable_supl" to arrayOf("standard", "off", "grapheneos_proxy"),
        "psds_server" to arrayOf("grapheneos", "standard", "off"),
        "geocoder" to arrayOf("off", "openstreetmap", "grapheneos"),
    )

    /**
     * The `location:` note from what [location] read: [locationOn] (null when unknown), every
     * provider and the ones that are on (null when the location service did not answer),
     * [geocoder], and [read], which gives a `Settings.Global` key's number, below 0 when the key
     * is absent, and throws when the phone refuses it. Never empty.
     */
    internal fun locationNote(locationOn: Boolean?, providers: List<String>?, on: List<String>?, geocoder: Boolean?, read: (String) -> Int): String = buildString {
        if (locationOn == false) append("location off; ")
        if (providers == null || on == null) {
            append("providers unknown")
        } else {
            append("providers ").append(on.joinToString(",").ifEmpty { "none" })
            val off = providers.filter { it !in on }
            if (off.isNotEmpty()) append(" (off ").append(off.joinToString(",")).append(')')
        }
        if (geocoder != null) append("; geocoder ").append(if (geocoder) "present" else "none")
        val gos = GRAPHENEOS.mapNotNull { (key, names) ->
            val v = runCatching { read(key) }.getOrNull()
            when {
                v == null -> "$key=unreadable"
                v < 0 -> null
                else -> "$key=" + (names.getOrNull(v) ?: v.toString())
            }
        }
        if (gos.isNotEmpty()) append("; grapheneos ").append(gos.joinToString(" "))
    }
}
