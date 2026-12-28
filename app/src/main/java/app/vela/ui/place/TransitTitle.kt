package app.vela.ui.place

import java.util.Locale

/**
 * The transit mode is "Transit" in US English and "Public transport" in the rest of the English-speaking world. The app has one
 * English text set, so the word follows the locale the calendar uses (the app language with the phone's region). Another
 * language keeps its own word; an English with no region reads as the US form.
 */
internal object TransitTitle {
    fun usesPublicTransport(locale: Locale): Boolean =
        locale.language == "en" && locale.country.isNotEmpty() && locale.country != "US"
}

/** The mode's name for the transit title and the tab's accessibility label. */
@androidx.compose.runtime.Composable
internal fun transitModeLabelRes(): Int =
    if (TransitTitle.usesPublicTransport(app.vela.ui.AppLocale.calendarLocale())) app.vela.R.string.place_mode_transit_public
    else app.vela.R.string.place_mode_transit
