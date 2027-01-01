package app.vela.ui.map

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import app.vela.core.util.VisibleArea

/**
 * What covers the map, for the map keys' select key and its crosshair (docs/dpad.md, Map keys).
 * Every panel that covers part of the map reports its own bounds with [coversMap]; a page that
 * covers all of it calls [CoversWholeMap]. The point both the crosshair and the select key use is
 * [center]: the middle of what the panels leave uncovered ([VisibleArea]), in window pixels.
 *
 * A panel that does not report is invisible here: the crosshair would draw over it and the select
 * key would tap the map under it. New map chrome that covers the map reports.
 */
internal object MapCover {
    private val covers = mutableStateMapOf<Any, FloatArray>()

    /** Owners in [covers] that count only while some other panel covers the map too. */
    private val onlyWithOthers = mutableStateMapOf<Any, Boolean>()

    /** The map's own bounds in window pixels, set by the crosshair's layer ([MapKeysCrosshair]). */
    val map = mutableStateOf<FloatArray?>(null)

    /** False while a drive's camera follows the car: no crosshair, and the select key does nothing.
     *  Set by [MapKeysCrosshair]. */
    @Volatile var selectLive = true

    /** The middle of the visible map in window pixels, or null when nothing of it is visible.
     *  Reads snapshot state: read it in a layout or draw phase. */
    fun center(): Pair<Float, Float>? = centerIn(map.value)

    /** [center] for map bounds the caller already read. */
    fun centerIn(map: FloatArray?): Pair<Float, Float>? {
        val m = map ?: return null
        val alone = covers.keys.all { onlyWithOthers[it] == true }
        return VisibleArea.center(m, if (alone) emptyList() else covers.values.toList())
    }

    /** Whether a panel lies under or over any part of [b] (left, top, right, bottom in window
     *  pixels). The search bar alone is not one. Reads snapshot state. */
    fun overlaps(b: FloatArray): Boolean = covers.any { (owner, c) ->
        onlyWithOthers[owner] != true && c[0] < b[2] && b[0] < c[2] && c[1] < b[3] && b[1] < c[3]
    }

    internal fun set(owner: Any, bounds: FloatArray?, withOthersOnly: Boolean = false) {
        if (bounds == null) {
            covers.remove(owner)
            onlyWithOthers.remove(owner)
            return
        }
        if (withOthersOnly && onlyWithOthers[owner] != true) onlyWithOthers[owner] = true
        if (!bounds.contentEquals(covers[owner])) covers[owner] = bounds
    }

    internal fun bounds(c: LayoutCoordinates): FloatArray {
        val b = c.boundsInWindow()
        return floatArrayOf(b.left, b.top, b.right, b.bottom)
    }

    /** Larger than any window: whatever it overlaps is covered. */
    internal val WHOLE = floatArrayOf(-1e7f, -1e7f, 1e7f, 1e7f)

    /** Pages open that cover the whole map ([CoversWholeMap]), for [MapHidden]. */
    val wholeCovers = mutableIntStateOf(0)
}

/** Reports this element's bounds as covering the map while it is laid out ([MapCover]). Put it on
 *  a panel's outermost element. It reports as the panel moves and stops when the panel leaves.
 *  [withOthersOnly] is for the search bar: it narrows the strip a sheet leaves, but on the bare map
 *  the crosshair stays in the middle of the screen, where the D-pad map target draws its own. */
internal fun Modifier.coversMap(withOthersOnly: Boolean = false): Modifier =
    this then if (withOthersOnly) CoversMapElement.WITH_OTHERS else CoversMapElement.ALWAYS

/** For a card drawn over the map that belongs to no panel (a download's progress): it shows only
 *  where the map is bare, and fades out, out of reach of a tap, while a panel lies where it is
 *  ([MapCover.overlaps]). Over an open place page raised to the top it hid the place's name. It
 *  keeps its place, so it comes back as the panel goes down. */
@Composable
internal fun Modifier.onBareMap(): Modifier {
    val mine = remember { mutableStateOf<FloatArray?>(null) }
    val covered by remember { derivedStateOf { mine.value?.let(MapCover::overlaps) == true } }
    val shown = animateFloatAsState(if (covered) 0f else 1f, label = "cardOnBareMap")
    return this
        .onGloballyPositioned { c -> MapCover.bounds(c).let { b -> if (!b.contentEquals(mine.value)) mine.value = b } }
        .layout { measurable, constraints ->
            val card = measurable.measure(constraints)
            layout(card.width, card.height) {
                if (shown.value > 0f) card.placeWithLayer(0, 0) { alpha = shown.value }
            }
        }
}

/** For an opaque page that covers the whole map while it is composed and [on]: the search page,
 *  search along the route in portrait, the photo viewer, the reviews page at rest, a transit
 *  line's stops and Street View at full screen. The map draws nothing under it ([MapHidden]). A
 *  page that leaves some of the map in view (a landscape column, a pull to close) passes false. */
@Composable
internal fun CoversWholeMap(on: Boolean = true) {
    DisposableEffect(on) {
        if (!on) return@DisposableEffect onDispose { }
        val owner = Any()
        MapCover.set(owner, MapCover.WHOLE)
        MapCover.wholeCovers.intValue++
        onDispose {
            MapCover.set(owner, null)
            MapCover.wholeCovers.intValue--
        }
    }
}

private class CoversMapElement private constructor(val withOthersOnly: Boolean) : ModifierNodeElement<CoversMapNode>() {
    override fun create() = CoversMapNode(withOthersOnly)
    override fun update(node: CoversMapNode) { node.withOthersOnly = withOthersOnly }
    override fun equals(other: Any?) = other is CoversMapElement && other.withOthersOnly == withOthersOnly
    override fun hashCode() = withOthersOnly.hashCode()

    companion object {
        val ALWAYS = CoversMapElement(false)
        val WITH_OTHERS = CoversMapElement(true)
    }
}

private class CoversMapNode(var withOthersOnly: Boolean) : Modifier.Node(), GlobalPositionAwareModifierNode {
    override fun onGloballyPositioned(coordinates: LayoutCoordinates) =
        MapCover.set(this, MapCover.bounds(coordinates), withOthersOnly)
    override fun onDetach() = MapCover.set(this, null)
}
