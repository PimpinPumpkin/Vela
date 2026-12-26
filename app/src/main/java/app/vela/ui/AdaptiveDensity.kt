package app.vela.ui

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.util.DisplayMetrics
import android.view.WindowManager
import kotlin.math.roundToInt

/**
 * Adaptive UI density for tiny (feature-phone) screens - the app CHECKS the screen and scales its own
 * density so the layout fits.
 *
 * Standard Material layouts assume roughly [MIN_WIDTH_DP] of logical width (48dp touch targets, list
 * paddings, dialog button rows). On a 240px-wide feature phone that only exists at higher density, the
 * logical width is far below that, so controls crowd and clip. Rather than hand-fix every screen for
 * every device, this lowers the app's effective `densityDpi` ONCE (from `attachBaseContext`) so a small
 * screen reports at least [MIN_WIDTH_DP] dp of width - then every screen lays out with room, in one place.
 *
 * It ONLY ever SHRINKS a small screen; a normal/large screen (>= [MIN_WIDTH_DP] wide) is a byte-for-byte
 * no-op, so ordinary phones are untouched. The cost is physically smaller text on a tiny panel, so
 * [MIN_WIDTH_DP] is tuned VISUALLY on the real target sizes (240x320, 320x240).
 *
 * The screen is the display: an Activity re-created inside a picture-in-picture or split-screen
 * window gets that window's size in its configuration, and a shrink taken from it would stay after
 * the window grew back. [override] is a delta that [AppLocale.wrap] applies together with the
 * language, in MainActivity/VelaApp.attachBaseContext.
 */
object AdaptiveDensity {
    /** Ensure the app has at least this much logical width (dp). Tunable; verify visually per device. */
    const val MIN_WIDTH_DP = 360

    /** The density override for [base] when its display is narrower than [MIN_WIDTH_DP], or null.
     *  The result sets only the density and the sizes it changes, so every other field keeps
     *  following the live configuration. Runs from `attachBaseContext`, before any init. */
    fun override(base: Context): Configuration? {
        val cfg = base.resources.configuration
        // Unknown (0) or already wide enough -> leave the default path byte-for-byte untouched.
        if (cfg.screenWidthDp <= 0 || cfg.screenWidthDp >= MIN_WIDTH_DP) return null
        val scale = scale(cfg.screenWidthDp, displayWidthDp(base, cfg)) ?: return null
        return Configuration().apply {
            densityDpi = (cfg.densityDpi * scale).roundToInt().coerceAtLeast(1)
            // Report the larger logical size that the shrunk density buys, so layouts see the room.
            screenWidthDp = (cfg.screenWidthDp / scale).roundToInt()
            screenHeightDp = (cfg.screenHeightDp / scale).roundToInt()
            smallestScreenWidthDp = (cfg.smallestScreenWidthDp / scale).roundToInt()
        }
    }

    /** The shrink (< 1) for a window [windowDp] wide on a display [displayDp] wide (0 when unknown),
     *  or null for none. A narrow window on a wide display (picture-in-picture, split screen) is not
     *  a small screen, and a narrow display gets its own shrink whatever window the app is in. */
    internal fun scale(windowDp: Int, displayDp: Int): Float? {
        if (windowDp <= 0 || windowDp >= MIN_WIDTH_DP) return null
        val widthDp = if (displayDp > 0) displayDp else windowDp
        return if (widthDp >= MIN_WIDTH_DP) null else widthDp.toFloat() / MIN_WIDTH_DP
    }

    /** The display's width in dp in its current rotation: the largest window an app can have on it,
     *  whatever size this window is. 0 when it cannot be read. */
    private fun displayWidthDp(base: Context, cfg: Configuration): Int {
        if (cfg.densityDpi <= 0) return 0
        val px = runCatching {
            val wm = base.getSystemService(WindowManager::class.java) ?: return@runCatching 0
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                wm.maximumWindowMetrics.bounds.width()
            } else {
                @Suppress("DEPRECATION")
                DisplayMetrics().also { wm.defaultDisplay.getRealMetrics(it) }.widthPixels
            }
        }.getOrDefault(0)
        return if (px > 0) (px * DisplayMetrics.DENSITY_DEFAULT.toFloat() / cfg.densityDpi).roundToInt() else 0
    }
}
