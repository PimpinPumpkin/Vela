package app.vela.diag

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import app.vela.core.data.MapLink
import app.vela.core.data.MapLinkParser
import app.vela.core.model.LatLng
import app.vela.core.nav.NavSession
import app.vela.core.voice.VoiceGuide
import app.vela.ui.map.MapViewModel
import java.lang.ref.WeakReference

/**
 * Developer commands over adb, for drive tests (SPEC 14.2, Developer commands):
 * `adb shell am broadcast -a app.vela.DEV -p app.vela --es cmd <name> [--es arg <text>]`, answered
 * with the line `am` prints. [DevCommandReceiver] takes them. A new command is one entry in
 * [COMMANDS].
 */
object DevCommands {
    const val ACTION = "app.vela.DEV"

    /** One command. A [usage] with a `<...>` part needs an argument. [run] gets the open map and
     *  the argument ("" for none) and returns the answer. */
    class Command<T>(val name: String, val usage: String, val does: String, val run: (T, String) -> String) {
        val needsArg: Boolean get() = '<' in usage
    }

    val COMMANDS: List<Command<DevMap>> = listOf(
        Command("say", "say <text>", "speak the text in the guidance voice, after the line playing") { m, a ->
            val ready = m.voice.interject(a)
            TripNote.add("dev: a developer line, ${a.length} letters")
            when {
                !ready -> "ok: queued, no voice is ready yet"
                m.voice.muted -> "ok: saying it (guidance is muted, this line is not)"
                else -> "ok: saying it"
            }
        },
        Command("state", "state", "one line: mode, drive, step, route source, last line, simulation") { m, _ -> m.stateLine() },
        Command("route", "route <lat,lng | place | maps link>", "open directions to it") { m, a ->
            val link = routeLink(a) ?: return@Command "error: not a place or a maps link"
            if (m.session.state.value.navigating) return@Command "error: a drive is on; end it first"
            m.vm.openDeepLink(link)
            "ok: opening directions"
        },
        Command("start", "start", "start the drive from the route preview") { m, _ ->
            val s = m.vm.state.value
            val demo = m.vm.demoDriveOn()
            when {
                m.session.state.value.navigating || s.replaying -> "error: a drive is already on"
                s.activeRoute == null -> "error: no route in the preview yet"
                !demo && !m.preciseLocation() -> "error: no precise location permission; start once by hand"
                else -> { m.vm.startNav(); if (demo) "ok: starting a simulated drive" else "ok: starting" }
            }
        },
        Command("end", "end", "end the drive, with no confirm") { m, _ ->
            val ns = m.session.state.value
            if (!ns.navigating && !ns.arrived && !m.vm.state.value.replaying) "error: no drive to end"
            else { m.vm.stopNav(); "ok: ended" }
        },
        Command("notice", "notice <json | clear>", "show a notice as remote settings would push it, in the app's language; clear removes them") { m, a ->
            if (a.equals("clear", ignoreCase = true)) {
                m.vm.clearPreviewNotices()
                return@Command "ok: preview notices cleared"
            }
            val n = app.vela.core.config.Notice.parse(a)
                ?: return@Command "error: not a notice: a JSON object with an id and a title"
            m.vm.previewNotice(n)
            "ok: showing the ${n.level} notice ${n.id}, ${n.text.size} other language(s)"
        },
        Command("sim", "sim <lat,lng | off>", "Settings > Diagnostics > Simulate my location") { m, a ->
            if (a.equals("off", ignoreCase = true)) {
                m.vm.stopSimulateLocation()
                return@Command "ok: simulated location off"
            }
            val at = point(a) ?: return@Command "error: usage: sim <lat,lng | off>"
            m.vm.simulateLocationAt(at)
            "ok: simulated location on"
        },
        Command("trip", "trip [n]", "copy the newest recorded trip (n: the nth newest) whole, untrimmed, into the app's own files folder for adb pull") { m, a ->
            m.copyTrip(a.toIntOrNull() ?: 1)
        },
    )

    /**
     * The answer to [cmd] with [arg] from [table], or null when [enabled] is false: the receiver
     * then sets no result, so a command sent without the switch learns nothing. [cmd] may carry
     * the argument after a space (`--es cmd 'say hello'`). [map] is null when the map is not open;
     * only `help` answers then.
     */
    fun <T> answer(enabled: Boolean, cmd: String?, arg: String?, map: T?, table: List<Command<T>>): String? {
        if (!enabled) return null
        val (name, a) = parse(cmd, arg)
        if (name.isEmpty() || name == "help") return help(table)
        val c = table.firstOrNull { it.name == name } ?: return "error: unknown command $name; try help"
        if (c.needsArg && a.isEmpty()) return "error: usage: ${c.usage}"
        if (map == null) return "error: the map is not open; open Vela first"
        // The exception's type only: its message can quote the argument.
        return runCatching { c.run(map, a) }.getOrElse { "error: ${it.javaClass.simpleName}" }
    }

    /** The command's name, lowercased, and its argument, trimmed ("" for none). */
    fun parse(cmd: String?, arg: String?): Pair<String, String> {
        val c = cmd?.trim().orEmpty()
        if (arg != null) return c.lowercase() to arg.trim()
        val cut = c.indexOfFirst { it.isWhitespace() }
        return if (cut < 0) c.lowercase() to "" else c.substring(0, cut).lowercase() to c.substring(cut).trim()
    }

    /** [arg] as a directions link, parsed as a link opened from another app is
     *  ([MapLinkParser.parse]): a maps or `geo:` link as it is, anything else (a coordinate, a
     *  name, an address) as the destination of a Maps URLs directions link. Null when it names
     *  nothing. */
    fun routeLink(arg: String): MapLink? {
        val a = arg.trim()
        if (a.isEmpty()) return null
        if (LINK.containsMatchIn(a)) return MapLinkParser.parse(a)?.copy(directions = true, streetView = false)
        return MapLinkParser.parse("https://www.google.com/maps/dir/?api=1&destination=" + java.net.URLEncoder.encode(a, "UTF-8"))
    }

    /** A typed coordinate ("38.5449,-121.7405"), or null. */
    fun point(arg: String): LatLng? {
        val p = MapLinkParser.parseBareCoordinate(arg) ?: return null
        return LatLng(p.lat ?: return null, p.lng ?: return null)
    }

    fun <T> help(table: List<Command<T>>): String =
        (listOf("help: list the commands") + table.map { "${it.usage}: ${it.does}" }).joinToString("\n")

    private val LINK = Regex("""^(?:https?://|geo:|google\.navigation:)""", RegexOption.IGNORE_CASE)

    /** The map's view model while its activity lives, and that activity. */
    @Volatile private var model: Pair<WeakReference<Any>, WeakReference<MapViewModel>>? = null

    fun attach(owner: Any, vm: MapViewModel) { model = WeakReference(owner) to WeakReference(vm) }
    fun detach(owner: Any) { if (model?.first?.get() === owner) model = null }
    fun mapModel(): MapViewModel? = model?.second?.get()
}

/**
 * Takes [DevCommands.ACTION]. Exported with `android.permission.DUMP` (AndroidManifest), which the
 * adb shell holds and an installed app gets only from adb or the system image, and silent unless
 * the adb-only switch `devCommands` is on (SPEC 11.5).
 */
class DevCommandReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != DevCommands.ACTION) return
        val enabled = app.vela.ui.AppTune.localOn("devCommands")
        val map = if (enabled) DevCommands.mapModel()?.let { DevMap(context.applicationContext, it) } else null
        val answer = DevCommands.answer(enabled, intent.getStringExtra("cmd"), intent.getStringExtra("arg"), map, DevCommands.COMMANDS)
            ?: return
        // Printed by `am broadcast`. Never logged: it can quote the argument.
        runCatching { resultData = answer }
    }
}

@dagger.hilt.EntryPoint
@dagger.hilt.InstallIn(dagger.hilt.components.SingletonComponent::class)
internal interface DevCommandsEntry {
    fun voice(): VoiceGuide
    fun navSession(): NavSession
    fun tripStore(): app.vela.replay.TripStore
}

/** What a command acts on: the map's view model, the guidance voice and the drive. */
class DevMap(private val context: Context, val vm: MapViewModel) {
    private val entry = dagger.hilt.android.EntryPointAccessors.fromApplication(context, DevCommandsEntry::class.java)
    val voice: VoiceGuide = entry.voice()
    val session: NavSession = entry.navSession()
    private val trips: app.vela.replay.TripStore = entry.tripStore()

    /**
     * The [n]th newest recorded trip, copied whole (the full trace, nothing trimmed) to
     * `files/dev/` in the app's external folder, which adb can pull and other apps cannot read.
     * The answer names the file by the trip's id, never its label.
     */
    fun copyTrip(n: Int): String {
        val list = vm.recordedTrips()
        if (list.isEmpty()) return "error: no recorded trips (Settings > Diagnostics, record trips)"
        val t = list.getOrNull(n - 1) ?: return "error: ${list.size} trip(s) recorded; n is 1 to ${list.size}"
        val csv = trips.rawCsv(t.id) ?: return "error: that trip could not be read"
        val dir = java.io.File(context.getExternalFilesDir(null) ?: return "error: no app files folder", "dev")
        dir.mkdirs()
        val f = java.io.File(dir, "trip-${t.id}.csv")
        f.writeText(csv)
        return "ok: ${f.absolutePath} (${t.fixCount} fixes, ${(t.distanceM / 100).toInt() / 10.0} km); remove it when done"
    }

    fun preciseLocation(): Boolean = androidx.core.content.ContextCompat.checkSelfPermission(
        context, android.Manifest.permission.ACCESS_FINE_LOCATION,
    ) == android.content.pm.PackageManager.PERMISSION_GRANTED

    /** `state`'s line: words and counts, never a place, a name or a coordinate. */
    fun stateLine(): String {
        val s = vm.state.value
        val ns = session.state.value
        val mode = when {
            s.demoDriving -> "sim-drive"
            s.replaying -> "replay"
            ns.navigating -> "drive"
            ns.arrived -> "arrived"
            s.directionsOpen -> "preview"
            else -> "browse"
        }
        val driving = ns.navigating || ns.arrived
        val route = (if (driving) ns.route else null) ?: s.activeRoute
        val steps = route?.maneuvers.orEmpty()
        val i = ns.nav.stepIndex
        val lineAt = voice.lastLineAt
        return listOf(
            "mode=$mode",
            "travel=${s.travelMode.name.lowercase()}",
            "nav=${if (ns.navigating) "on" else "off"}",
            "paused=${if (ns.paused) "yes" else "no"}",
            "step=${if (driving) "$i/${steps.size}" else "-"}",
            "kind=${(if (driving) steps.getOrNull(i)?.type?.name else null) ?: "-"}",
            "next_m=${if (ns.navigating) ns.nav.distanceToNextManeuver.toInt().toString() else "-"}",
            "source=${route?.source?.name ?: "-"}",
            "last_line=${if (lineAt == 0L) "none" else "${(SystemClock.elapsedRealtime() - lineAt) / 1000}s_ago"}",
            "sim=${if (app.vela.ui.SimLocation.on) "on" else "off"}",
            "sim_drive=${if (vm.demoDriveOn()) "on" else "off"}",
            "voice=${if (!voice.muted) "on" else if (voice.alertsOnly) "alerts" else "muted"}",
            "app=${if (app.vela.ui.AppVisibility.foreground.value) "front" else "back"}",
        ).joinToString(" ")
    }
}
