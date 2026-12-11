package app.vela.update

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import app.vela.car.PlayServices

/**
 * Google's developer verification (issue #1128, SPEC 15, Keep Vela updating). On a phone with
 * Google's verifier, Android refuses installs and updates of an app whose developer has not
 * registered with Google, unless the user turned on "Allow apps from unverified developers" in
 * Developer options. Vela cannot read that switch and no intent opens it, so on such a phone it
 * says so once ([prompt]), points to the guide (`VelaLinks.keepUpdatingGuide`), and says it again
 * when an update it handed to the installer is not what runs at the next launch
 * ([didNotInstall]). Nothing here assumes whether Vela registers: the remote dial `keepUpdating`
 * turns both prompts off. The decisions are pure; [read] asks the package manager.
 */
object KeepUpdating {
    /** Google's verifier. Declared in the manifest's `<queries>`: without it the package cannot be
     *  seen, and from Android 16 QPR2 [PackageInstaller.getDeveloperVerificationServiceProvider]
     *  answers null. */
    const val VERIFIER_PACKAGE = "com.google.android.verifier"
    private const val PLAY_SERVICES_PACKAGE = "com.google.android.gms"

    /** How long after the map opens the notice is decided, before the Android Auto card's 8 s
     *  ([app.vela.car.CarReadiness.CARD_DELAY_MS]), so that card waits for another launch. */
    const val CHECK_DELAY_MS = 4_000L

    /** A notice closed without a choice comes back after this long. */
    const val REMIND_MS = 7L * 24 * 60 * 60 * 1000

    // vela_onboarding keys; all three are machine state that a settings backup skips.
    const val KEY_DONE = "keep_updating_done"
    const val KEY_SHOWN = "keep_updating_shown_ms"
    const val KEY_HANDED_OFF = "update_handed_off_code"
    private const val PREFS = "vela_onboarding"

    enum class Prompt {
        /** The one-time "Keep Vela updating" notice. */
        NOTICE,

        /** "The update didn't install", at the launch after an update did not take. */
        NOT_INSTALLED,
    }

    /**
     * Whether Android checks installs on this phone. [platform] is Android's own answer from 16
     * QPR2 on (a verification service is named), null before it or when the call fails. Without
     * it: Google's verifier is installed and enabled, and Play services is part of the system.
     * Sandboxed Play (GrapheneOS) and phones without Play have no verifier that acts.
     */
    fun applicable(platform: Boolean?, verifierInstalled: Boolean, play: PlayServices): Boolean =
        platform ?: (verifierInstalled && play == PlayServices.SYSTEM)

    /**
     * This phone will not check, so Settings > About says there is nothing to do: Play services is
     * not part of the system (none, or GrapheneOS's sandboxed Play) and the platform names no
     * verification service. A phone with Play in its system is never counted out, verifier or not:
     * Google can install the verifier on it with a Play update.
     */
    fun neverChecks(platform: Boolean?, play: PlayServices): Boolean = platform != true && play != PlayServices.SYSTEM

    /** An update handed to the installer ([handedOff], a legacy code, 0 for none) is newer than
     *  the build that is running ([running], a legacy code): it did not install. A block and a
     *  cancel look the same from here. */
    fun didNotInstall(handedOff: Int, running: Int): Boolean = handedOff > 0 && running < handedOff

    /** The notice may show: never answered, and last shown at least [REMIND_MS] ago. A stamp from
     *  the future (the clock moved back) counts as long ago. */
    fun noticeDue(done: Boolean, lastShownMs: Long, nowMs: Long): Boolean =
        !done && (lastShownMs <= 0L || nowMs - lastShownMs >= REMIND_MS || nowMs < lastShownMs)

    /**
     * Which prompt shows at this launch, or none. [force] is the adb dial `keepUpdatingShow`
     * (1 the notice, 2 the not-installed message), which skips every other test. Otherwise only on
     * an [applicable] phone with the remote switch on ([switchOn]): the not-installed message
     * when the last hand-off [failed], else the notice when [due], on a launch with no other
     * one-time prompt ([otherPrompt]), with the notice's own switch on ([noticeOn]), and nothing in the way ([busy]: a drive, driving mode, a car
     * session, an open route, place or result list).
     */
    fun prompt(
        force: Int,
        applicable: Boolean,
        switchOn: Boolean,
        failed: Boolean,
        due: Boolean,
        otherPrompt: Boolean,
        busy: Boolean,
        noticeOn: Boolean = true,
    ): Prompt? = when {
        force == 2 -> Prompt.NOT_INSTALLED
        force == 1 -> Prompt.NOTICE
        !switchOn || !applicable -> null
        failed -> Prompt.NOT_INSTALLED
        due && noticeOn && !otherPrompt && !busy -> Prompt.NOTICE
        else -> null
    }

    /** The adb dial `keepUpdatingShow`: 1 forces the notice, 2 the not-installed message. */
    fun forced(): Int = app.vela.ui.AppTune.local("keepUpdatingShow")?.toInt() ?: 0

    /** The remote switch for both prompts (on by default). The About row stays either way. */
    fun switchOn(): Boolean = app.vela.ui.AppTune.on("keepUpdating", true)

    /** The first day the notice shows by itself (`keepUpdatingNoticeFrom`'s default, epoch days):
     *  2027-01-04. Google's checks start rolling out worldwide in January 2027 and reach every
     *  install source by March 2027. */
    const val NOTICE_FROM_DAY = 20_822L

    /** The clamp on `keepUpdatingNoticeFrom`: 2026-01-01 to 2030-12-31, in epoch days. */
    const val NOTICE_FROM_MIN = 20_454L
    const val NOTICE_FROM_MAX = 22_279L

    /**
     * The up-front notice may show on [today] (epoch days). [dial] is `keepUpdatingNotice`: 1 on,
     * 0 off; unset (null) or below 0, the notice waits for [fromDay] (`keepUpdatingNoticeFrom`):
     * no one is blocked before enforcement reaches sideloads, and a notice seen months early is
     * forgotten. The not-installed message does not wait for it.
     */
    fun noticeOn(dial: Double?, today: Long, fromDay: Long): Boolean =
        if (dial != null && dial >= 0.0) dial >= 0.5 else today >= fromDay

    /** `keepUpdatingNoticeFrom` as read, clamped to [NOTICE_FROM_MIN]..[NOTICE_FROM_MAX]. */
    fun noticeFrom(dial: Double): Long = dial.coerceIn(NOTICE_FROM_MIN.toDouble(), NOTICE_FROM_MAX.toDouble()).toLong()

    fun noticeOn(): Boolean = noticeOn(
        app.vela.ui.AppTune.value("keepUpdatingNotice", Double.NaN).takeIf { !it.isNaN() },
        java.time.LocalDate.now().toEpochDay(),
        noticeFrom(app.vela.ui.AppTune.value("keepUpdatingNoticeFrom", NOTICE_FROM_DAY.toDouble())),
    )

    /** Record that the installer was handed [code] (a legacy code). Called by [SelfUpdater.install]. */
    fun recordHandOff(context: Context, code: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_HANDED_OFF, code).apply()
    }

    /** What the launch needs: whether the last hand-off failed (the record is cleared either way),
     *  and whether this phone is [applicable]. Package manager calls: run off the main thread. */
    class Launch(val failed: Boolean, val applicable: Boolean, val done: Boolean, val lastShownMs: Long)

    fun read(context: Context): Launch {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val handedOff = p.getInt(KEY_HANDED_OFF, 0)
        if (handedOff != 0) p.edit().remove(KEY_HANDED_OFF).apply()
        val failed = didNotInstall(handedOff, legacyCode(app.vela.BuildConfig.VERSION_CODE))
        return Launch(failed, readApplicable(context), p.getBoolean(KEY_DONE, false), p.getLong(KEY_SHOWN, 0L))
    }

    fun readApplicable(context: Context): Boolean {
        val pm = context.packageManager
        val verifier = appInfo(pm, VERIFIER_PACKAGE)
        return applicable(readPlatform(pm), verifierInstalled = verifier != null && verifier.enabled, play = readPlay(pm))
    }

    /** [neverChecks] for this phone. Package manager calls: run off the main thread. */
    fun readNeverChecks(context: Context): Boolean {
        val pm = context.packageManager
        return neverChecks(readPlatform(pm), readPlay(pm))
    }

    private fun readPlatform(pm: PackageManager): Boolean? =
        if (Build.VERSION.SDK_INT >= 36 && Build.VERSION.SDK_INT_FULL >= Build.VERSION_CODES_FULL.BAKLAVA_1) {
            runCatching { pm.packageInstaller.developerVerificationServiceProvider != null }.getOrNull()
        } else {
            null
        }

    private fun readPlay(pm: PackageManager): PlayServices {
        val gms = appInfo(pm, PLAY_SERVICES_PACKAGE)
        return PlayServices.of(gms != null, gms != null && (gms.flags and ApplicationInfo.FLAG_SYSTEM) != 0)
    }

    /** The notice was put on screen now. */
    fun markShown(context: Context, nowMs: Long = System.currentTimeMillis()) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY_SHOWN, nowMs).apply()
    }

    /** "Show me how" or "Don't remind me" on the notice: it never shows again. */
    fun markDone(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_DONE, true).apply()
    }

    /** Open the guide in the browser. */
    fun openGuide(context: Context) {
        runCatching {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, android.net.Uri.parse(app.vela.core.config.VelaLinks.keepUpdatingGuide()))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }.onFailure {
            android.widget.Toast.makeText(context, context.getString(app.vela.R.string.donate_no_browser), android.widget.Toast.LENGTH_LONG).show()
        }
    }

    /** Developer options is on. Read from the system settings, so not in a composable body. */
    fun developerOptionsOn(context: Context): Boolean =
        runCatching { Settings.Global.getInt(context.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) != 0 }
            .getOrDefault(false)

    /** Open Developer options, or the device info page (where Build number turns it on) while it
     *  is off. No intent opens the verification switch itself. Returns whether Developer options
     *  was the page asked for. */
    fun openDeveloperOptions(context: Context): Boolean {
        val on = developerOptionsOn(context)
        val action = if (on) Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS else Settings.ACTION_DEVICE_INFO_SETTINGS
        runCatching { context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .recoverCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        return on
    }

    private fun appInfo(pm: PackageManager, pkg: String): ApplicationInfo? = runCatching {
        if (Build.VERSION.SDK_INT >= 33) {
            pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getApplicationInfo(pkg, 0)
        }
    }.getOrNull()
}
