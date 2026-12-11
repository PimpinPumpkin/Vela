package app.vela.ui.nav

import app.vela.core.model.Maneuver
import app.vela.core.model.Route
import app.vela.core.voice.SpokenScript

/**
 * Street names as the phone's turn card shows them, for the surfaces that build their text from the
 * drive's own state: the car's turn card, its "then" step, its road pill and the cluster's trip,
 * the drive's notification, the picture-in-picture cards and the lock screen's glance (SPEC 9.2,
 * 10.6). A name in a script the app's language cannot read becomes its Latin form from the drive's
 * dictionary. On the phone's screens that is the map's ([app.vela.ui.map.MapUiState.roadNameLatin]).
 * Away from them it is the phone's ([app.vela.core.voice.VoiceGuide.roadNameLatin]: the tiles'
 * aliases and the routes' names) with the driven route's own names on top
 * ([Route.roadNamesLatin]), so a drive started from the car with no phone screen open has them too.
 */
internal object DriveNames {
    private val merge = SpokenScript.Merged()

    /** The dictionary for [route]: [phone], the phone's, with the route's names on top. The same
     *  instance while neither changes. */
    fun dict(phone: Map<String, String>, route: Route?): Map<String, String> = merge.of(phone, route?.roadNamesLatin.orEmpty())

    /** [m] with its words and names as a reader of [lang] sees them; [m] itself when nothing changes. */
    fun step(m: Maneuver, dict: Map<String, String>, lang: String? = appLang()): Maneuver = SpokenScript.forDisplay(m, lang, dict)

    /** [s], a road's name or a step's words, as a reader of [lang] sees it. */
    fun text(s: String, dict: Map<String, String>, lang: String? = appLang()): String =
        if (dict.isEmpty() || s.isEmpty()) s else SpokenScript.forDisplay(s, lang, dict)

    private fun appLang(): String = app.vela.ui.AppLocale.effective().language
}
