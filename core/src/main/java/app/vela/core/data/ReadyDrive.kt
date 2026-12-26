package app.vela.core.data

import app.vela.core.model.Route
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Google's routes for one drive, already asked for by the place page: a `directions` call that carries this in its coroutine
 * context takes them (or waits for them) in place of a Google request of its own. A context element, so `MapDataSource` and its
 * implementations stay as they are; a caller without it (reroutes, the car screen, saved trips) asks as before.
 */
class ReadyDrive(val google: kotlinx.coroutines.Deferred<List<Route>>) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ReadyDrive>
}
