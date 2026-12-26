package app.vela.ui.map

/**
 * Holds the nearby-places fan-out while nothing of the map can be seen ([MapHidden], SPEC 5.4):
 * the search page, a Settings page, the photo viewer. No pass for a view starts then, and one
 * under way (waiting out its settle or fetching) is stopped. Either way the view is owed one pass,
 * which runs through the view model's usual gates when the map shows again, so it asks Google only
 * if the view still needs it. Dial `ambientHoldHidden` 0 turns the rule off. Main thread only.
 */
internal class AmbientHold(private val on: () -> Boolean = { AmbientDials.holdHidden() }) {
    /** A pass is owed for when the map shows again. */
    var owed = false
        private set

    /** Whether a pass for the view may start now: false while the map is [hidden], and the view is
     *  then owed one. */
    fun mayRun(hidden: Boolean): Boolean {
        if (!hidden || !on()) return true
        owed = true
        return false
    }

    /** The map was hidden while a pass was [running] or not. True: stop the pass and the neighbor
     *  warm-up; a stopped pass is owed. False: the rule is off and both go on. */
    fun hidden(running: Boolean): Boolean {
        if (!on()) return false
        if (running) owed = true
        return true
    }

    /** The map shows again: whether to run the owed pass now. Clears it. */
    fun shown(): Boolean = owed.also { owed = false }
}
