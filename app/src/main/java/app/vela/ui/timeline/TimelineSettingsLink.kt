package app.vela.ui.timeline

/** The way from the map to the timeline's setting (Settings > Privacy), set by the root while it stands. */
internal object TimelineSettingsLink {
    @Volatile var open: (() -> Unit)? = null
}
