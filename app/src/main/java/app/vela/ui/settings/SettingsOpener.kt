package app.vela.ui.settings

/** Opens Settings on a page with one row lit up, from any screen; the app's root sets it while it is up. */
internal object SettingsOpener {
    @Volatile var open: ((SettingsSection, String?) -> Unit)? = null
}
