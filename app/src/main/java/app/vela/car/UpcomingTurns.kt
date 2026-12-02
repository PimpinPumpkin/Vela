package app.vela.car

import android.text.TextUtils
import androidx.car.app.CarContext
import androidx.car.app.annotations.RequiresCarApi
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarText
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.Row
import androidx.car.app.navigation.model.MapController
import androidx.car.app.navigation.model.MapTemplate
import androidx.car.app.navigation.model.Step
import app.vela.R
import app.vela.core.model.Maneuver
import app.vela.core.model.Route
import app.vela.core.nav.NavSession

/** A window onto one route and live step. A tap from an old host template cannot select a
 *  maneuver on a replacement route, even when both routes have the same step index. */
internal class UpcomingTurns private constructor(
    private val route: Route,
    private val first: Int,
    val turns: List<Maneuver>,
) {
    fun isCurrent(s: NavSession.State): Boolean =
        s.route === route && s.nav.stepIndex == first && available(s)

    companion object {
        fun available(s: NavSession.State): Boolean = s.navigating && !s.arrived && !s.paused && !s.nav.offRoute

        fun open(s: NavSession.State, limit: Int): UpcomingTurns? {
            val route = s.route ?: return null
            if (!available(s) || limit <= 0) return null
            val first = s.nav.stepIndex
            val all = route.maneuvers
            if (first !in all.indices) return null
            val count = minOf(all.size - first, limit, 3)
            return UpcomingTurns(route, first, all.subList(first, first + count))
        }
    }
}

/** Bearing of the last heading-up drive frame posted before overview. The whole-route map and
 *  a different route or step never inherit it. */
internal class TurnPreviewBearing {
    private var route: Route? = null
    private var step = -1
    private var degrees = 0.0

    fun posted(drive: NavSession.State, bearing: Double) {
        route = drive.route
        step = drive.nav.stepIndex
        degrees = bearing
    }

    fun clear() { route = null }

    fun forTurn(drive: NavSession.State, northLock: Boolean): Double =
        if (!northLock && route != null && route === drive.route && step == drive.nav.stepIndex && UpcomingTurns.available(drive)) degrees
        else 0.0
}

internal fun UpcomingTurns.rows(ctx: CarContext, select: (Int) -> Unit): ItemList = ItemList.Builder().apply {
    turns.forEachIndexed { index, turn ->
        val number = index + 1
        val warning = if (turn.mayBeBanned) ctx.getString(R.string.nav_turn_may_be_banned_short) else null
        val step = ManeuverMapper.carStep(turn, lanes = false, bannedNote = "")
        val numbered = ctx.getString(R.string.car_numbered_turn, number, "^1")
        addItem(numberedTurnRow(step, numbered, ctx.getString(R.string.car_turn_number, number), warning) { select(index) })
    }
}.build()

/** Format the number first. Inserting each cue as styled text keeps its signs over the words
 *  that a host without inline images can still display. */
internal fun numberedTurnRow(step: Step, numbered: String, fallback: String, warning: String? = null, select: () -> Unit): Row {
    fun title(cue: CharSequence?): CharSequence =
        if (cue.isNullOrBlank()) fallback else TextUtils.expandTemplate(numbered, cue)

    val cue = step.cue
    return Row.Builder().apply {
        if (warning != null) {
            setTitle(title(warning))
            if (cue != null && cue.toCharSequence().isNotBlank()) addText(cue)
        } else {
            setTitle(CarText.Builder(title(cue?.toCharSequence())).apply {
                cue?.variants?.forEach { addVariant(title(it)) }
            }.build())
        }
        step.maneuver?.icon?.let { setImage(it, Row.IMAGE_TYPE_ICON) }
    }.setOnClickListener { select() }.build()
}

@RequiresCarApi(5)
internal fun upcomingTurnsTemplate(title: String, rows: ItemList, actions: ActionStrip, mapActions: ActionStrip): MapTemplate =
    MapTemplate.Builder()
        .setHeader(Header.Builder().setStartHeaderAction(Action.BACK).setTitle(title).build())
        .setItemList(rows)
        .setActionStrip(actions)
        .setMapController(MapController.Builder().setMapActionStrip(mapActions).build())
        .build()
