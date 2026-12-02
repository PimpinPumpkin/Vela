package app.vela.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.annotation.AnyRes
import androidx.annotation.StringRes
import app.vela.R

/** The launcher icons Appearance > App icon offers. [key] is the suffix of the alias names. */
enum class LauncherIcon(val key: String, @AnyRes val icon: Int, @StringRes val label: Int) {
    CLASSIC("", R.mipmap.ic_launcher, R.string.settings_app_icon_classic),
    NIGHT("Night", R.mipmap.ic_launcher_night, R.string.settings_app_icon_night),
    LIGHT("Light", R.mipmap.ic_launcher_light, R.string.settings_app_icon_light),
    SUNSET("Sunset", R.mipmap.ic_launcher_sunset, R.string.settings_app_icon_sunset),
    OCEAN("Ocean", R.mipmap.ic_launcher_ocean, R.string.settings_app_icon_ocean),
    MAP("Map", R.mipmap.ic_launcher_map, R.string.settings_app_icon_map),
    BLUEPRINT("Blueprint", R.mipmap.ic_launcher_blueprint, R.string.settings_app_icon_blueprint),
    MONO("Mono", R.mipmap.ic_launcher_mono, R.string.settings_app_icon_mono),
}

/** One launcher entry: the name ("Vela Maps" or the generic "Maps") and the icon. */
data class LauncherFace(val generic: Boolean, val icon: LauncherIcon) {
    val alias: String get() = "app.vela." + (if (generic) "LauncherMaps" else "Launcher") + icon.key
}

/**
 * The launcher entry lives on manifest activity-aliases, one per name and icon pair, and this
 * enables exactly one of them. The "call it just Maps" switch (issue #226) and the icon pick
 * each change one half of the pair. The "maps app" entry (Android Automotive's map pane, "open
 * maps" on a phone) is a second pair that follows the name. Component state persists across
 * reboots and updates on its own, so there is no pref to keep in sync.
 */
object LauncherAlias {
    private val ALL = LauncherIcon.entries.flatMap { listOf(LauncherFace(false, it), LauncherFace(true, it)) }
    private const val PANEL = "app.vela.MapsPanel"
    private const val PANEL_GENERIC = "app.vela.MapsPanelGeneric"

    /** The aliases that answer the launcher now: one, or two if a switch was cut short. */
    private fun enabled(context: Context): List<String> =
        context.packageManager.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(context.packageName),
            0,
        ).map { it.activityInfo.name }

    /** The last face read or set in this process. Only this object changes the aliases, so the
     *  Settings screen can draw from it without a PackageManager call on the main thread. */
    @Volatile var known: LauncherFace? = null
        private set

    /** One PackageManager query. The plain Vela entry when nothing matches. */
    fun current(context: Context): LauncherFace {
        val on = enabled(context)
        return (ALL.firstOrNull { it.alias in on } ?: LauncherFace(false, LauncherIcon.CLASSIC)).also { known = it }
    }

    /**
     * Enables [face], disables whatever else answers the launcher, and moves the "maps app" pair
     * to the same name. Blocking IPC: call off the main thread. Synchronized so two quick picks
     * never read the same "before" and leave two entries on. DONT_KILL_APP because this runs
     * from inside Settings; launchers pick the change up within a moment.
     */
    @Synchronized
    fun set(context: Context, face: LauncherFace) {
        val before = enabled(context)
        // Enable the new face BEFORE disabling the old one so the app never has zero launcher
        // entries if the process dies between the calls.
        set(context, face.alias, true)
        before.filter { it != face.alias && ALL.any { f -> f.alias == it } }.forEach { set(context, it, false) }
        known = face
        syncPanel(context, face.generic)
    }

    /** Puts the "maps app" pair on the launcher's name. Run at start too: an install that took
     *  the generic name before the pair existed still has the default one enabled. */
    @Synchronized
    fun syncPanel(context: Context, generic: Boolean = current(context).generic) {
        val on = if (generic) PANEL_GENERIC else PANEL
        val off = if (generic) PANEL else PANEL_GENERIC
        if (!panelOn(context, on)) set(context, on, true)
        if (panelOn(context, off)) set(context, off, false)
    }

    /** A panel alias counts as enabled when its state is ENABLED, or DEFAULT and the manifest says so. */
    private fun panelOn(context: Context, cls: String): Boolean =
        when (context.packageManager.getComponentEnabledSetting(ComponentName(context, cls))) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> cls == PANEL
            else -> false
        }

    private fun set(context: Context, cls: String, enabled: Boolean) =
        context.packageManager.setComponentEnabledSetting(
            ComponentName(context, cls),
            if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP,
        )
}
