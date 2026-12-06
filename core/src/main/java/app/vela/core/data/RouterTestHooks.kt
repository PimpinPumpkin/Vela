package app.vela.core.data

/** Switches only adb can set, for trying the routing fallbacks on a test phone. Set once at launch
 *  from `VelaApp` (`adb shell setprop debug.vela.tune.<key> 1`, then restart the app). */
object RouterTestHooks {
    /** `openRouterDown`: the open router answers nothing, so a drive runs on Google's routes and the
     *  downloaded region (the reroute fallback, SPEC 4.4). The remote settings' `openRouterOff` does
     *  the same for the fleet ([OpenServiceDials.openRouterOff] reads both). */
    @Volatile var openRouterDown: Boolean = false
}
