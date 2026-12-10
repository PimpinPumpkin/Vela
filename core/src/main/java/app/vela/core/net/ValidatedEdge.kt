package app.vela.core.net

/**
 * Whether a default-network callback brings the connection back, for
 * [app.vela.core.nav.NavSession.onNetworkBack]. The system calls `onCapabilitiesChanged` for every
 * change of signal strength or bandwidth estimate, each time with the network still validated:
 * only the step from no usable connection (none, lost, not validated, or blocked for this app) to a
 * validated one is the connection coming back. Fed on every callback, it answers true on that step
 * alone.
 */
class ValidatedEdge {
    private var usable = false
    private var blocked = false

    /** [validated]: the callback's capabilities say validated (false when the network was lost).
     *  [blockedNow]: the app's blocked status when the callback says it, null when it does not. */
    fun back(validated: Boolean, blockedNow: Boolean? = null): Boolean {
        if (blockedNow != null) blocked = blockedNow
        val now = validated && !blocked
        val rose = now && !usable
        usable = now
        return rose
    }
}
