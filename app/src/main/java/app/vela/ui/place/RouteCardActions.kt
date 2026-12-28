package app.vela.ui.place

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf

/** What the route sheet offers the endpoints card's menu. A holder, since the two are drawn apart and
 *  the map screen takes no further argument. Each entry is null while the sheet cannot do it. */
internal object RouteCardActions {
    val share = mutableStateOf<(() -> Unit)?>(null)
    val otherRoutes = mutableStateOf<(() -> Unit)?>(null)
    val setTime = mutableStateOf<(() -> Unit)?>(null)

    /** "Set depart or arrive time" was tapped: the time chooser opens its picker and clears this. */
    val askTime = mutableStateOf(false)
}

/** Publishes the sheet's entries for as long as it is on screen. */
@Composable
internal fun PublishRouteCardActions(onShare: () -> Unit, onOtherRoutes: (() -> Unit)?, onSetTime: () -> Unit) {
    SideEffect {
        RouteCardActions.share.value = onShare
        RouteCardActions.otherRoutes.value = onOtherRoutes
        RouteCardActions.setTime.value = onSetTime
    }
    DisposableEffect(Unit) {
        onDispose {
            RouteCardActions.share.value = null
            RouteCardActions.otherRoutes.value = null
            RouteCardActions.setTime.value = null
            RouteCardActions.askTime.value = false
        }
    }
}
