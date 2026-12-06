package app.vela.car

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import app.vela.core.config.CalibrationStore
import app.vela.core.config.CarApp

/** Which Google Play services a phone has, as an app can tell from outside. */
enum class PlayServices {
    /** Part of the system image: a stock phone. */
    SYSTEM,

    /** Installed as an ordinary app, as GrapheneOS's sandboxed Play is. */
    SANDBOXED,

    /** Not installed. */
    NONE;

    companion object {
        fun of(installed: Boolean, system: Boolean): PlayServices = when {
            !installed -> NONE
            system -> SYSTEM
            else -> SANDBOXED
        }
    }
}

/** Where a phone stands for showing Vela in Android Auto (Settings > Android Auto, SPEC 10.6). */
enum class CarState {
    /** Android Auto is here and Vela's install is recorded as Play's. Unknown sources is left. */
    READY,

    /** Android Auto is here and Vela's install is not recorded as Play's. */
    NOT_RECORDED,

    /** Play services is part of the system and Android Auto is not installed. */
    NO_AUTO,

    /** Sandboxed Play: Android Auto lists no sideloaded navigation app, whatever installed it. */
    SANDBOXED,

    /** No Play services: Android Auto cannot run. */
    NO_PLAY,
}

/** What Vela can read about itself and the phone. Unknown sources is Android Auto's own setting
 *  and cannot be read, so it is not here. */
data class CarCheck(
    val play: PlayServices,
    /** Android Auto is installed and enabled. */
    val autoInstalled: Boolean,
    /** Either install record names Play ([app.vela.update.InstallSource.setForCar]). */
    val recordedAsPlay: Boolean,
) {
    val state: CarState
        get() = when {
            play == PlayServices.NONE -> CarState.NO_PLAY
            play == PlayServices.SANDBOXED -> CarState.SANDBOXED
            !autoInstalled -> CarState.NO_AUTO
            recordedAsPlay -> CarState.READY
            else -> CarState.NOT_RECORDED
        }
}

/**
 * The Android Auto readiness check: what Vela can read, and when the one-time card on the map
 * offers it. The decisions are pure ([card]); [read] asks the package manager.
 */
object CarReadiness {
    const val AUTO_PACKAGE = "com.google.android.projection.gearhead"
    const val PLAY_SERVICES_PACKAGE = "com.google.android.gms"

    /** The dial that turns the feature on (`adb shell setprop debug.vela.tune.carReadiness 1`, then
     *  restart the app). */
    const val SWITCH = "carReadiness"

    /**
     * The feature's one switch, read once per launch. Off, Settings has no Android Auto page, row
     * or search entry, the card never shows and nothing is written (SPEC 10.6). Only adb sets it
     * ([app.vela.ui.AppTune.localOn]), so a settings push cannot turn it on.
     */
    val enabled: Boolean by lazy { app.vela.ui.AppTune.localOn(SWITCH) }

    /** The Android Auto replacements the page lists and the card names (SPEC 10.6): the signed
     *  bundle's `carApps`, else the compiled list. Names are data, never translated. */
    fun apps(): List<CarApp> = CalibrationStore.latest.carApps

    /** The one app the card names: the first of [apps], the suggested one. */
    fun cardName(apps: List<CarApp>): String = (apps.firstOrNull() ?: CarApp.DEFAULTS.first()).name

    /**
     * The built-in line under a known app on the page, matched on its link, so a remote list that
     * reorders the apps keeps each one's line. A remote `note` wins; an unknown app with none gets
     * the shared line.
     */
    @androidx.annotation.StringRes
    fun noteRes(url: String): Int? = when (url.trimEnd('/').lowercase()) {
        "https://github.com/twinksoftware/gearslip" -> app.vela.R.string.car_alt_gearslip
        "https://github.com/prototux/aare" -> app.vela.R.string.car_alt_aare
        "https://github.com/psychobarge/graphene-auto" -> app.vela.R.string.car_alt_graphene_auto
        "https://github.com/sirionero/mycar" -> app.vela.R.string.car_alt_mycar
        else -> null
    }

    /** How long after the map opens the card is decided, so the launch's other prompts and the
     *  routing offer have armed first. */
    const val CARD_DELAY_MS = 8_000L

    /**
     * Which card shows, or none. Never with the feature's switch off ([switchOn], [enabled]). Only
     * where Android Auto is installed and would not list Vela: an install not recorded as Play's,
     * sandboxed Play (recorded or not), or no Play services. Never when the card was answered
     * ([done]), on a launch that armed another one-time prompt ([otherPrompt]), or while the map is
     * busy ([busy]: a drive, driving mode, a car session, an open route, place or result list).
     */
    fun card(check: CarCheck, switchOn: Boolean, done: Boolean, otherPrompt: Boolean, busy: Boolean): CarState? {
        if (!switchOn || done || otherPrompt || busy || !check.autoInstalled) return null
        return when (val s = check.state) {
            CarState.NOT_RECORDED, CarState.SANDBOXED, CarState.NO_PLAY -> s
            CarState.READY, CarState.NO_AUTO -> null
        }
    }

    /** The phone as it is now. Package manager calls: run off the main thread. */
    fun read(context: Context): CarCheck = simulated() ?: run {
        val pm = context.packageManager
        val gms = appInfo(pm, PLAY_SERVICES_PACKAGE)
        val auto = appInfo(pm, AUTO_PACKAGE)
        CarCheck(
            play = PlayServices.of(gms != null, gms != null && (gms.flags and ApplicationInfo.FLAG_SYSTEM) != 0),
            autoInstalled = auto != null && auto.enabled,
            recordedAsPlay = app.vela.update.InstallSource.setForCar(context),
        )
    }

    /** adb only (`setprop debug.vela.tune.carCheck <n>`): a phone state for the screen and the card
     *  on a test phone. 1 not recorded, 2 ready, 3 sandboxed Play, 4 no Play with Android Auto,
     *  5 no Android Auto. */
    private fun simulated(): CarCheck? = when (app.vela.ui.AppTune.local("carCheck")?.toInt()) {
        1 -> CarCheck(PlayServices.SYSTEM, autoInstalled = true, recordedAsPlay = false)
        2 -> CarCheck(PlayServices.SYSTEM, autoInstalled = true, recordedAsPlay = true)
        3 -> CarCheck(PlayServices.SANDBOXED, autoInstalled = true, recordedAsPlay = false)
        4 -> CarCheck(PlayServices.NONE, autoInstalled = true, recordedAsPlay = false)
        5 -> CarCheck(PlayServices.SYSTEM, autoInstalled = false, recordedAsPlay = false)
        else -> null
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
