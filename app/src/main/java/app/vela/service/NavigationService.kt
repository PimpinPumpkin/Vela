package app.vela.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import app.vela.MainActivity
import app.vela.R
import android.graphics.Bitmap
import app.vela.core.model.ManeuverType
import app.vela.core.nav.NavSession
import app.vela.ui.theme.DynamicColor
import app.vela.ui.formatDistance
import app.vela.ui.formatDuration
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import java.text.DateFormat
import java.util.Date
import javax.inject.Inject

/**
 * Keeps navigation alive while the app is backgrounded or the screen is off: a
 * foreground service that mirrors the shared [NavSession]'s state into an ongoing
 * notification and holds the process up so the nav loop keeps running with the
 * screen off.
 *
 * **Location is fed by the ViewModel, not here** — deliberately. Promoting to a
 * `location`-typed foreground service can *throw* on Android 14+ (the runtime
 * location grant has to be in the exact state the type demands; GrapheneOS is
 * especially strict), and an uncaught throw in `onStartCommand` crashes the whole
 * app. So this start is wrapped and, if it fails, the app simply falls back to
 * in-app (foreground) navigation — the [app.vela.ui.map.MapViewModel] drives
 * `NavSession.onLocation` from its own location collector independently of this
 * service. The service is best-effort polish (background continuation +
 * notification), never a hard dependency of navigation.
 *
 * It also runs while a car screen is up with no drive, showing the car card ([NavServiceMode.CAR],
 * [holdForCar]): the foreground service is what keeps the car map's fixes coming with the phone
 * locked. It adds no location request of its own; the car session's and the map's collectors share
 * the provider's one registration.
 */
@AndroidEntryPoint
class NavigationService : Service() {

    @Inject lateinit var navSession: NavSession
    @Inject lateinit var voice: app.vela.core.voice.VoiceGuide

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observing = false

    /** The live update's tracker puck, drawn once per process. */
    private var cachedPuck: android.graphics.Bitmap? = null
    private var cachedPuckKey = "" // PuckStyle.key(): the icon can change mid-drive (PuckPicker)
    // One-entry glyph cache (state ticks ~1 Hz; the type changes only at each turn).
    // Keyed on the accent too, so flipping Material You mid-drive recolors the arrow.
    private var cachedGlyph: Bitmap? = null
    private var cachedGlyphType: ManeuverType? = null
    private var cachedGlyphAccent: Int = 0

    /** What the notification shows now ([NavServiceMode]). */
    private var mode = NavServiceMode.OFF
    /** The service is in the foreground with its card up. */
    private var foreground = false
    /** The newest start delivered. The service stops only with this id, so a start already on its
     *  way (a car connecting as the last drive ends) is not dropped before it calls
     *  `startForeground`, which Android punishes by ending the app. */
    private var lastStartId = 0

    /** The notification's text in the app language: a service's own context is in the phone's. */
    override fun getResources(): android.content.res.Resources = app.vela.ui.AppLocale.appResources ?: super.getResources()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        if (intent?.action == ACTION_STOP) {
            navSession.stop()
            // With a car screen up the card goes back to the car card and the service stays.
            if (foreground) render(navSession.state.value, app.vela.car.CarBridge.live) else teardown()
            return if (foreground) START_STICKY else START_NOT_STICKY
        }
        // Pause/resume from the notification: the phone is usually in a cradle and the stop you
        // are pulling into is decided from behind the wheel, so the hold has to be reachable
        // without unlocking and finding the map (user 2026-09-18). It toggles the same session
        // state the map's Pause button does, and the card re-renders on the next state tick.
        if (intent?.action == ACTION_PAUSE) {
            navSession.setPaused(!navSession.state.value.paused)
            return START_STICKY
        }

        // Foreground promotion can throw on Android 14+ (e.g. ForegroundServiceStart-
        // NotAllowed, or a SecurityException when the location grant isn't in the state
        // the FGS-location type requires). Never let that crash the app — nav keeps
        // working in the foreground because the ViewModel feeds NavSession itself.
        val s = navSession.state.value
        val car = app.vela.car.CarBridge.live
        val target = NavServiceMode.next(mode, car, s.navigating, s.arrived)
        try {
            startForegroundCompat(if (target == NavServiceMode.CAR) carNotification() else buildNotification())
            foreground = true
        } catch (t: Throwable) {
            Log.w(TAG, "foreground start failed; continuing without the nav service", t)
            // A card already up (a start asked again while the car is connected) stays as it was.
            if (foreground) return START_STICKY
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (target == NavServiceMode.CAR || target == NavServiceMode.DRIVE) {
            mode = target
            if (target == NavServiceMode.DRIVE) lastNotifKey = notifKey(s)
        }

        // A turn the voice says while the app is not on screen drops down as a banner. The banner is
        // the drive's own card, moved to the turn channel (HIGH) for [ALERT_HOLD_MS] and posted to
        // alert again, then moved back: one notification, never a second card beside it. Held
        // that long because the system takes a heads-up down as soon as its channel drops below
        // HIGH. Post-mute hook, so a muted drive pops nothing. Only the drive's card drops down:
        // the car card stays put whatever the voice says.
        voice.onPromptAlert = {
            if (mode == NavServiceMode.DRIVE && !app.vela.ui.AppVisibility.foreground.value && turnChannelOn()) {
                alertUntilMs = android.os.SystemClock.elapsedRealtime() + ALERT_HOLD_MS
                runCatching { notificationManager().notify(NOTIF_ID, buildNotification(alert = true)) }
                alertEnd?.cancel()
                alertEnd = scope.launch {
                    kotlinx.coroutines.delay(ALERT_HOLD_MS)
                    val st = navSession.state.value
                    if (mode == NavServiceMode.DRIVE && st.navigating && !st.arrived) runCatching { notificationManager().notify(NOTIF_ID, buildNotification()) }
                }
            }
        }
        // The per-turn second card older builds posted, in case one is still up.
        runCatching { notificationManager().cancel(OLD_TURN_ALERT_ID) }

        if (!observing) {
            observing = true
            // The step sensor only while the session is parked near its destination (WalkAwayArrival):
            // getting out and walking off ends the drive as arrived, the screen off and the phone in
            // a pocket included. Off again the moment the car drives or the drive ends.
            @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
            navSession.walkWatch
                .flatMapLatest { on -> if (on) app.vela.core.location.WalkSense.steps(this) else emptyFlow() }
                .onEach { navSession.onWalkStep(it.tSec) }
                .launchIn(scope)
            // The drive's state and the car screen together decide the card ([NavServiceMode]).
            combine(navSession.state, app.vela.car.CarBridge.liveState) { st, carUp -> st to carUp }
                .onEach { (st, carUp) -> render(st, carUp) }
                .launchIn(scope)
        }
        // A start that found nothing to show (no drive and no car, or an arrival) ends here and
        // does not wait for the next state change.
        if (target == NavServiceMode.OFF || target == NavServiceMode.ARRIVED) render(s, car)
        return if (foreground) START_STICKY else START_NOT_STICKY
    }

    private var lastNotifKey: String? = null

    /** Moves the notification to what [NavServiceMode.next] says for this state. */
    private fun render(s: NavSession.State, car: Boolean) {
        val was = mode
        mode = NavServiceMode.next(was, car, s.navigating, s.arrived)
        when (mode) {
            NavServiceMode.OFF -> if (foreground) teardown()
            NavServiceMode.ARRIVED -> if (foreground) arrive()
            NavServiceMode.CAR -> if (was != NavServiceMode.CAR) {
                runCatching { notificationManager().notify(NOTIF_ID, carNotification()) }
            }
            // Only when something it SHOWS changed: the session emits on every fix and more, and
            // each post rebuilt the glyph and puck bitmaps and made the system redraw the row, the
            // lock-screen live update and the status chip.
            NavServiceMode.DRIVE -> {
                val key = notifKey(s)
                if (was != NavServiceMode.DRIVE || key != lastNotifKey) {
                    lastNotifKey = key
                    runCatching { notificationManager().notify(NOTIF_ID, buildNotification()) }
                }
            }
        }
    }

    /**
     * An arrival with no car screen up is TERMINAL for the service: the old `!navigating &&
     * !arrived` condition kept the location-typed FGS, the ongoing notification and 1 Hz GPS alive
     * INDEFINITELY if the driver pocketed the phone without tapping Done. DETACH FIRST, then post
     * the dismissable arrival notification: posting before the detach lets the system re-stamp
     * FLAG_FOREGROUND_SERVICE onto the record and it stays non-swipeable on older APIs.
     */
    private fun arrive() {
        foreground = false
        runCatching { stopForeground(STOP_FOREGROUND_DETACH) }
        runCatching {
            notificationManager().notify(
                NOTIF_ID,
                buildNotification().also {
                    it.flags = it.flags and
                        (Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE).inv()
                },
            )
        }
        stopSelf(lastStartId)
    }

    /** Material You (issue #15): the notifications' accent and the arrow tile follow the system
     *  accent when the user opted into dynamic color; Vela teal otherwise (the in-app theme). */
    private fun accent(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && DynamicColor.isOn(this)) {
            getColor(android.R.color.system_accent1_600)
        } else {
            NavGlyphs.TEAL
        }

    /** The car card: a car screen is up and no drive runs. Quiet and on its own channel, so it can
     *  be hidden in Android's settings without hiding the drive. Tapping it opens Vela. With
     *  location allowed only while in use, it asks for all the time ([app.vela.ui.CarAllTime]). */
    private fun carNotification(): Notification {
        ensureChannel()
        val ask = app.vela.car.CarLocationAccess.wantsAllTheTime(this)
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).apply { if (ask) action = app.vela.ui.CarAllTime.ACTION },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CAR_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_car_drive)
            .setContentTitle(getString(R.string.navservice_car_title))
            .apply {
                if (ask) {
                    val text = getString(R.string.navservice_car_all_time)
                    setContentText(text)
                    setStyle(NotificationCompat.BigTextStyle().bigText(text))
                    addAction(0, getString(R.string.navservice_car_all_time_action), open)
                }
            }
            .setColor(accent())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setContentIntent(open)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    /** What the ongoing notification shows, as text: equal keys draw the same notification. */
    private fun notifKey(s: NavSession.State): String {
        val total = s.route?.distanceMeters ?: 0.0
        val pct = if (total > 0.0) (s.nav.traveledM * 100.0 / total).toInt() else 0
        return listOf(
            notifTitle(s), formatDistance(s.nav.distanceToNextManeuver), formatDuration(s.remainingDuration),
            formatDistance(s.remainingDistance), s.fasterRoute != null, s.fasterSavingSeconds.toInt() / 60,
            s.paused, s.nav.stepIndex, pct, System.currentTimeMillis() / 60_000,
            s.nextStop?.let { formatDuration(it.seconds) + formatDistance(it.distanceM) + it.label }.orEmpty(),
        ).joinToString("|")
    }

    /** The notification's title ([NavNotifText.title]). */
    private fun notifTitle(s: NavSession.State): String {
        val latin = app.vela.ui.nav.DriveNames.dict(voice.roadNameLatin, s.route)
        return NavNotifText.title(s, { id, args -> getString(id, *args) }, ::formatDistance) { app.vela.ui.nav.DriveNames.text(it, latin) }
    }

    /** Off when the user turned the turn channel off: the drive's card would vanish while on it. */
    private fun turnChannelOn(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            (notificationManager().getNotificationChannel(TURN_CHANNEL_ID)?.importance ?: NotificationManager.IMPORTANCE_NONE) >=
            NotificationManager.IMPORTANCE_HIGH

    private var alertUntilMs = 0L
    private var alertEnd: kotlinx.coroutines.Job? = null

    /** The drive's card. [alert] posts it to drop down as a banner (a spoken turn in the
     *  background); while [alertUntilMs] runs, updates stay on the turn channel without alerting. */
    private fun buildNotification(alert: Boolean = false): Notification {
        ensureChannel()
        val s = navSession.state.value
        // Google-style: lead with the distance to the next turn ("In 500 ft · Turn right
        // onto Main St") when we have it, so the collapsed notification reads at a glance.
        val title = notifTitle(s)
        val text = if (s.arrived) {
            ""
        } else {
            // "12 min · 3.4 mi · Arrive 12:45" - the ETA clock is what a passenger glancing at
            // the shade actually wants, same line Google puts there.
            // With a stop ahead the figures are the stop's, as on the app's own bar, and say so.
            val toStop = s.nextStop
            val seconds = toStop?.seconds ?: s.remainingDuration
            val eta = DateFormat.getTimeInstance(DateFormat.SHORT)
                .format(Date(System.currentTimeMillis() + (seconds * 1000).toLong()))
            getString(
                R.string.navservice_notif_text_remaining,
                formatDuration(seconds),
                formatDistance(toStop?.distanceM ?: s.remainingDistance),
            ) + " · " + getString(R.string.navservice_notif_eta, eta) +
                (toStop?.let { " · " + getString(R.string.nav_bar_to_stop, it.label.ifBlank { getString(R.string.nav_bar_your_stop) }) } ?: "") +
                when {
                    s.fasterRoute != null && s.fasterPoliceAvoided > 0 ->
                        getString(R.string.navservice_notif_text_police_bypass)
                    s.fasterRoute != null && s.fasterSavingSeconds > 0 ->
                        getString(
                            R.string.navservice_notif_text_faster_saving,
                            formatDuration(s.fasterSavingSeconds),
                        )
                    s.fasterRoute != null -> getString(R.string.navservice_notif_text_faster_available)
                    else -> ""
                }
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, NavigationService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val pause = PendingIntent.getService(
            this, 2, Intent(this, NavigationService::class.java).setAction(ACTION_PAUSE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val paused = navSession.state.value.paused
        // The big left-hand arrow: the CURRENT maneuver's glyph (white on Vela teal), so the
        // notification shows WHAT to do, not just how far. Cached per type - state ticks every
        // second and re-rasterizing an identical bitmap each tick is waste.
        val maneuverType = NavNotifText.glyph(s)
        val accent = accent()
        val largeIcon = maneuverType?.let { t ->
            cachedGlyph?.takeIf { cachedGlyphType == t && cachedGlyphAccent == accent } ?: NavGlyphs.bitmap(
                t,
                resources.getDimensionPixelSize(android.R.dimen.notification_large_icon_width).coerceAtLeast(96),
                background = accent,
            ).also { cachedGlyph = it; cachedGlyphType = t; cachedGlyphAccent = accent }
        }
        val turnChannel = alert || android.os.SystemClock.elapsedRealtime() < alertUntilMs
        val b = NotificationCompat.Builder(this, if (turnChannel) TURN_CHANNEL_ID else CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_nav)
            .setContentTitle(title)
            .setContentText(text)
            .setLargeIcon(largeIcon)
            .setColor(accent) // dynamic accent when Material You is on, VelaTeal otherwise
            .setOngoing(true)
            .setOnlyAlertOnce(!alert)
            .setShowWhen(false) // the post time is noise on a continuously-updating nav card
            .setContentIntent(open)
            .addAction(
                0,
                getString(if (paused) R.string.navservice_notif_action_resume else R.string.navservice_notif_action_pause),
                pause,
            )
            .addAction(0, getString(R.string.navservice_notif_action_end), stop)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC) // full turn info on the lock screen
        // The live update's TRACKER is the puck, the thing that moves along the bar (Google's own
        // card draws its blue arrow dot there and keeps the turn glyph as the large icon on the
        // right, user 2026-09-22); it used to be the maneuver glyph, which changed shape at every
        // turn and read as the next action rather than the car.
        val puckKey = app.vela.ui.PuckStyle.key()
        val puck = cachedPuck?.takeIf { cachedPuckKey == puckKey }
            ?: app.vela.ui.map.navPuckBitmap(scale = 1f).also { cachedPuck = it; cachedPuckKey = puckKey }
        promoteToLiveUpdate(b, s, puck)
        return b.build()
    }

    /**
     * Android 16's live update: the drive gets the status bar chip and a progress bar on the lock
     * screen, instead of living only in the shade (issue #595).
     *
     * The bar is the ROUTE, not a download: its scale is the route's length in meters and the
     * tracker sits where the car is. The segments are the traffic Vela already knows about, so the
     * jam ahead is visible without unlocking the phone, and each remaining stop is a point on the
     * bar. The chip's critical text is the distance to the next turn, because that is the one
     * number worth a glance while moving.
     *
     * Everything here is additive: below API 36, or with no route, the notification is exactly what
     * it was. A live update is a REQUEST - the system decides whether to promote it - so nothing
     * depends on it being granted.
     */
    private fun promoteToLiveUpdate(
        b: NotificationCompat.Builder,
        s: app.vela.core.nav.NavSession.State,
        tracker: android.graphics.Bitmap?,
    ) {
        if (Build.VERSION.SDK_INT < 36) return
        val route = s.route ?: return
        val total = route.distanceMeters
        if (total <= 0 || s.arrived) return
        runCatching {
            val traveled = (total - s.remainingDistance).coerceIn(0.0, total)
            val style = NotificationCompat.ProgressStyle()
                .setProgress(traveled.toInt())
                .setProgressTrackerIcon(tracker?.let { IconCompat.createWithBitmap(it) })
            // One segment per traffic span so the bar is colored the way the route line is, and a
            // plain one for whatever the spans do not cover. A route with no traffic data gets a
            // single segment, which is the same bar Google draws before it knows anything.
            val segments = ArrayList<NotificationCompat.ProgressStyle.Segment>()
            var at = 0.0
            for (span in route.trafficSpans.sortedBy { it.startMeters }) {
                if (span.lengthMeters <= 0) continue
                if (span.startMeters > at) {
                    segments += NotificationCompat.ProgressStyle.Segment((span.startMeters - at).toInt())
                        .setColor(TRAFFIC_CLEAR)
                }
                segments += NotificationCompat.ProgressStyle.Segment(span.lengthMeters.toInt())
                    .setColor(trafficColor(span.level))
                at = span.startMeters + span.lengthMeters
            }
            if (at < total) segments += NotificationCompat.ProgressStyle.Segment((total - at).toInt()).setColor(TRAFFIC_CLEAR)
            if (segments.isNotEmpty()) style.setProgressSegments(segments)
            // Stops still ahead: one point each, so a multi-stop trip reads as a trip rather than
            // one long bar. The final destination is the end of the bar and needs no point.
            var legStart = 0.0
            val points = ArrayList<NotificationCompat.ProgressStyle.Point>()
            for (leg in route.legs.dropLast(1)) {
                legStart += leg.distanceMeters
                if (legStart > traveled) points += NotificationCompat.ProgressStyle.Point(legStart.toInt())
            }
            if (points.isNotEmpty()) style.setProgressPoints(points)
            b.setStyle(style)
            b.setRequestPromotedOngoing(true)
            NavNotifText.chipMeters(s)?.let { b.setShortCriticalText(formatDistance(it)) }
        }.onFailure { android.util.Log.d("VelaNav", "live update not applied: ${it.javaClass.simpleName}") }
    }

    private fun trafficColor(level: Int): Int = when {
        level >= 3 -> 0xFFD93025.toInt()  // stopped, the route line's red
        level == 2 -> 0xFFE8A33D.toInt()  // slow, its amber
        else -> TRAFFIC_CLEAR
    }


    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun teardown() {
        voice.onPromptAlert = null
        foreground = false
        mode = NavServiceMode.OFF
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        // Also clear a DETACHED arrival notification (the arrived branch posts one dismissable —
        // tapping Done in-app must not leave it stranded in the shade).
        runCatching { notificationManager().cancel(NOTIF_ID) }
        stopSelf(lastStartId)
    }

    private fun ensureChannel() = ensureNavChannels(this)

    private fun notificationManager(): NotificationManager = getSystemService()!!

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        /** The drive's notification channels, also used by transit guidance ([TransitGuideService]). */
        fun ensureNavChannels(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                // DEFAULT importance with no sound and no buzz, which is what Google Maps' own
                // navigation channel is. LOW would be quieter still, but the system files a LOW channel
                // as "silent" and a phone set to hide silent notifications on the lock screen then hides
                // the drive - which is the one place a live update is worth having. A foreground
                // notification with ONLY_ALERT_ONCE and no sound makes no noise at DEFAULT either.
                // (A channel's importance is fixed once it exists, so this is a new id; the old one is
                // removed so it does not sit in Settings doing nothing.)
                nm.deleteNotificationChannel(OLD_CHANNEL_ID)
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        context.getString(R.string.navservice_channel_name),
                        NotificationManager.IMPORTANCE_DEFAULT,
                    ).apply {
                        setSound(null, null)
                        enableVibration(false)
                    },
                )
                // HIGH so a spoken turn's card drops down as a banner (and transit's "get off at the
                // next stop"), but soundless and buzz-free: the voice is the sound.
                nm.createNotificationChannel(
                    NotificationChannel(
                        TURN_CHANNEL_ID,
                        context.getString(R.string.navservice_channel_turns_name),
                        NotificationManager.IMPORTANCE_HIGH,
                    ).apply {
                        setSound(null, null)
                        enableVibration(false)
                    },
                )
                // The car card's own channel, LOW (silent): it says only that a car is connected.
                nm.createNotificationChannel(
                    NotificationChannel(
                        CAR_CHANNEL_ID,
                        context.getString(R.string.navservice_channel_car_name),
                        NotificationManager.IMPORTANCE_LOW,
                    ).apply {
                        setSound(null, null)
                        enableVibration(false)
                        setShowBadge(false)
                    },
                )
            }
        }

        private const val TAG = "VelaNavService"
        private const val ACTION_STOP = "app.vela.service.NAV_STOP"
        private const val ACTION_PAUSE = "app.vela.service.NAV_PAUSE"
        internal const val CHANNEL_ID = "vela_nav_drive"
        /** The LOW-importance channel the drive used to live on, deleted on first run. */
        private const val OLD_CHANNEL_ID = "vela_nav"
        internal const val TURN_CHANNEL_ID = "vela_nav_turns"
        /** The car card's channel ([carNotification]). */
        internal const val CAR_CHANNEL_ID = "vela_car"
        private const val NOTIF_ID = 42

        /** The live-update bar's color for road that is not congested: the route line's own blue,
         *  so the notification and the map agree about what the drive looks like. */
        private const val TRAFFIC_CLEAR = 0xFF1F6FEB.toInt()
        /** The per-turn second card older builds posted beside this one. */
        private const val OLD_TURN_ALERT_ID = 43
        /** How long a turn's banner keeps the card on the turn channel. The system's heads-up
         *  lasts about 5 s; moving back sooner takes it down early. */
        private const val ALERT_HOLD_MS = 8_000L

        /** Best-effort: start the background nav service. A failure here (background
         *  start not allowed, OEM restriction) is swallowed — foreground nav, driven
         *  by the ViewModel, does not depend on it. */
        fun start(context: Context) {
            runCatching {
                ContextCompat.startForegroundService(context, Intent(context, NavigationService::class.java))
            }.onFailure { Log.w(TAG, "could not start nav service", it) }
        }

        fun stop(context: Context) {
            runCatching {
                context.startService(
                    Intent(context, NavigationService::class.java).setAction(ACTION_STOP),
                )
            }
        }

        /**
         * The car card while a car screen is up (issue #1099). Android counts an app whose only
         * screen is the car's as in the background, and once the phone locks it stops that app's
         * location unless a location foreground service runs; the Car App Library says to run one.
         * Asked when the car session gets location and each time the phone app comes on screen:
         * from Android 11 a service started with the app in the background gets no location
         * unless Vela may use location all the time, and one started again from the foreground
         * gets it. A start Android refuses is dropped ([start]).
         */
        fun holdForCar(context: Context) {
            if (!app.vela.car.CarBridge.live) return
            val granted = app.vela.car.CarLocationAccess.PERMISSIONS.any {
                ContextCompat.checkSelfPermission(context, it) == android.content.pm.PackageManager.PERMISSION_GRANTED
            }
            if (granted) start(context)
        }
    }
}
