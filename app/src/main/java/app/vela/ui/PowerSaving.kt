package app.vela.ui

import android.app.Activity
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.view.WindowManager
import androidx.compose.runtime.mutableStateOf

/**
 * The power saving screen of a drive (Settings > Navigation, off by default): the drive on black, with only the roads, the route, the
 * next turn, the speed and the time left ([app.vela.ui.nav.PowerSavingScreen]), drawn at most [FPS] times a second.
 *
 * Three ways in, all while a DRIVE runs and [on] is set:
 * - the battery button in the drive's button column ([showButton]);
 * - by itself, [idleMs] after the last touch;
 * - the power button ([powerKey]): the drive shows on black over the lock screen instead of the screen going dark. The next press turns
 *   the screen off as usual, and the one after brings the black screen back.
 * A tap or OK leads back to the map, through the unlock on a locked phone. An unlock and the drive's end leave it too.
 *
 * The power button is caught as the window LOSING FOCUS while the phone goes to sleep: the lock screen takes focus about 0.2 s after the
 * press, the last moment Android lets an app come forward. The screen-off broadcast comes about 0.6 s later, when Android 14 and up
 * refuse the start as one from the background; it is there for older phones and for phones without a lock screen.
 */
object PowerSaving {
    val on = mutableStateOf(false)

    /** The power saving screen redraws the map at most this often. */
    const val FPS = 15

    /** Show the battery button on the navigation screen (on). */
    val showButton = mutableStateOf(true)

    /** The power button leads to the power saving screen during a drive (on). */
    val powerKey = mutableStateOf(true)

    /** The screen comes up by itself this long after the last touch; 0 = never. */
    val idleMs = androidx.compose.runtime.mutableLongStateOf(0L)
    val IDLE_OPTIONS = listOf(0L, 15_000L, 30_000L, 60_000L, 120_000L)

    /** Lower frame rate: 0 = off, 1 = while navigating, 2 = everywhere. Caps the map at [FPS] outside the power saving screen too. */
    val frameRate = androidx.compose.runtime.mutableIntStateOf(0)
    val FRAME_OPTIONS = listOf(0, 1, 2)

    /** The power saving screen is showing (the map and the chrome switch to the black look). */
    val active = mutableStateOf(false)

    /** A drive is running: the power button is armed only then. */
    @Volatile private var armed = false
    private var driving = false
    private var host: java.lang.ref.WeakReference<Activity>? = null
    private var screenOff: BroadcastReceiver? = null
    private var unlocked: BroadcastReceiver? = null
    private var openedAt = -10_000L
    /** The last touch, start of a drive or exit from here (uptime); the idle switch counts from it. */
    @Volatile private var lastTouch = 0L

    fun init(context: Context) {
        val p = prefs(context)
        on.value = p.getBoolean(KEY, false)
        showButton.value = p.getBoolean(KEY_BUTTON, true)
        powerKey.value = p.getBoolean(KEY_POWER, true)
        idleMs.longValue = p.getLong(KEY_IDLE, 0L).takeIf { it in IDLE_OPTIONS } ?: 0L
        frameRate.intValue = p.getInt(KEY_FRAME, 0).takeIf { it in FRAME_OPTIONS } ?: 0
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    fun setShowButton(context: Context, value: Boolean) {
        showButton.value = value
        prefs(context).edit().putBoolean(KEY_BUTTON, value).apply()
    }

    fun setPowerKey(context: Context, value: Boolean) {
        powerKey.value = value
        prefs(context).edit().putBoolean(KEY_POWER, value).apply()
    }

    fun setIdleMs(context: Context, value: Long) {
        idleMs.longValue = value
        prefs(context).edit().putLong(KEY_IDLE, value).apply()
        if (value > 0) noteTouch()
    }

    fun setFrameRate(context: Context, value: Int) {
        frameRate.intValue = value
        prefs(context).edit().putInt(KEY_FRAME, value).apply()
    }

    /** Whether the map draws at most [FPS] times a second: on the power saving screen, and where [frameRate] says so. */
    fun capped(navigating: Boolean): Boolean = active.value && navigating || cappedOutside(navigating)

    fun cappedOutside(navigating: Boolean): Boolean =
        frameRate.intValue == 2 || (frameRate.intValue == 1 && navigating)

    /** Any touch, the start of a drive, or leaving the mode: the idle switch counts from here. */
    fun noteTouch() {
        lastTouch = SystemClock.uptimeMillis()
    }

    /** Milliseconds from [now] until the screen comes up by itself; 0 or less = now, null = it will not. */
    fun idleRemaining(now: Long): Long? {
        val idle = idleMs.longValue
        if (!on.value || active.value || idle <= 0 || lastTouch <= 0) return null
        return lastTouch + idle - now
    }

    /** The battery button and the idle switch. */
    fun enterUnlocked(activity: Activity) {
        if (!on.value || active.value || PipMode.active.value) return
        host = java.lang.ref.WeakReference(activity)
        enter(activity)
    }

    /** Called with every nav state change: arms the power button for a driving navigation. */
    fun arm(activity: Activity, drivingNav: Boolean) {
        host = java.lang.ref.WeakReference(activity)
        val started = drivingNav && !driving
        driving = drivingNav
        if (started) noteTouch()
        val want = drivingNav && on.value && powerKey.value
        if (want == armed) {
            if (!drivingNav && active.value) exit(activity)
            return
        }
        armed = want
        val app = activity.applicationContext
        if (want) {
            if (screenOff == null) {
                screenOff = object : BroadcastReceiver() {
                    override fun onReceive(c: Context, i: Intent) {
                        val act = host?.get()?.takeIf { !it.isDestroyed } ?: return
                        if (active.value) {
                            watchUnlock(act)
                        } else if (armed && AppVisibility.foreground.value && !PipMode.active.value) {
                            enter(act)
                        }
                    }
                }
                androidx.core.content.ContextCompat.registerReceiver(
                    app, screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
                )
            }
        } else {
            screenOff?.let { runCatching { app.unregisterReceiver(it) } }
            screenOff = null
            if (active.value) exit(activity)
        }
    }

    /** MainActivity.onWindowFocusChanged: focus lost while the phone goes to sleep = the power button. */
    fun onFocusChanged(activity: Activity, hasFocus: Boolean) {
        if (hasFocus || PipMode.active.value) return
        val pm = activity.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        // Still awake: a dialog or the notification shade took focus, not the power button.
        if (pm.isInteractive) return
        if (active.value) {
            watchUnlock(activity)
            return
        }
        if (!armed) return
        enter(activity)
    }

    /** Shows the power saving screen: over the lock screen, the screen woken and kept on. */
    private fun enter(activity: Activity) {
        val now = SystemClock.uptimeMillis()
        if (now - openedAt < 2_000) return
        openedAt = now
        android.util.Log.i(TAG, "showing power saving mode")
        active.value = true
        LockScreenNav.endGlance()
        runCatching {
            LockScreenNav.show(activity, true)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) activity.setTurnScreenOn(true)
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            watchUnlock(activity)
            light(activity)
            // Forward again, so that turnScreenOn takes effect: it applies on resume, and the press has just paused the activity.
            activity.startActivity(
                Intent(activity, activity.javaClass)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                    .setAction(ACTION_SHOW),
            )
        }.onFailure { android.util.Log.w(TAG, "could not show power saving mode", it) }
    }

    /** Lights a screen that is already dark: the activity is up already, or Android refuses the start above as one from the background. */
    private fun light(activity: Activity) {
        val pm = activity.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        if (pm.isInteractive) return
        @Suppress("DEPRECATION")
        pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "vela:saving").acquire(LIGHT_MS)
    }

    /** A tap on the power saving screen: back to normal navigation, through the unlock if locked. */
    fun requestExit(activity: Activity) {
        val km = activity.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        if (km == null || !km.isKeyguardLocked) {
            exit(activity)
            return
        }
        km.requestDismissKeyguard(
            activity,
            object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() = exit(activity)
            },
        )
    }

    /** Leaves the black look and stops showing over the lock screen. */
    fun exit(activity: Activity) {
        active.value = false
        // Leaving counts as interaction, or the idle switch would fire straight back in.
        noteTouch()
        runCatching {
            LockScreenNav.show(activity, driving && LockScreenNav.on.value) // the drive's own setting again
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) activity.setTurnScreenOn(false)
            // "Keep screen on while navigating" decides again; with it on, the drive's own flag stays.
            if (!driving || !prefs(activity).getBoolean("keep_screen_on_nav", true)) activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        unlocked?.let { runCatching { activity.applicationContext.unregisterReceiver(it) } }
        unlocked = null
    }

    /** Whether [Intent.ACTION_USER_PRESENT] is watched on entry: only when the keyguard is locked, or waking a phone with no screen lock fires it straight away and leaves the screen. */
    internal fun shouldWatchUnlock(keyguardLocked: Boolean): Boolean = keyguardLocked

    /** The phone was unlocked some other way (fingerprint, face): normal navigation again. */
    private fun watchUnlock(activity: Activity) {
        if (unlocked != null) return
        val km = activity.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        if (!shouldWatchUnlock(km?.isKeyguardLocked == true)) return
        unlocked = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                val act = host?.get()?.takeIf { !it.isDestroyed } ?: return
                if (active.value) exit(act)
            }
        }
        // Exported: the system UI sends this one, and a receiver that is not exported does not hear it. Only the system may send it.
        androidx.core.content.ContextCompat.registerReceiver(
            activity.applicationContext, unlocked, IntentFilter(Intent.ACTION_USER_PRESENT), androidx.core.content.ContextCompat.RECEIVER_EXPORTED,
        )
    }

    const val ACTION_SHOW = "app.vela.action.POWER_SAVING"
    private const val TAG = "VelaPowerSaving"
    private const val LIGHT_MS = 3_000L
    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "low_power_nav"
    private const val KEY_BUTTON = "low_power_show_button"
    private const val KEY_POWER = "low_power_power_key"
    private const val KEY_IDLE = "low_power_idle_ms"
    private const val KEY_FRAME = "low_power_frame_rate"
}
