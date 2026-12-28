package app.vela.service

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import app.vela.MainActivity
import app.vela.R
import app.vela.core.timeline.Motion
import app.vela.core.timeline.MotionEvent
import app.vela.core.timeline.RecorderAction
import app.vela.core.timeline.RecorderPolicy
import app.vela.core.timeline.TimelineHealth
import app.vela.core.timeline.TimelinePoint
import app.vela.ui.Timeline

/**
 * The offline timeline's recorder (rewritten 2026-11-28, TL-2). It runs only while the phone MOVES:
 * a movement event (Play services' activity transition, a geofence exit, or the AOSP significant-motion
 * sensor) starts it with its low-key notification; [RecorderPolicy] picks the sampling for the mode
 * and, once the phone has been still long enough, the service writes a still-proof arrival anchor,
 * sets the stay geofence, stops asking for location and (with Play services) stops itself. While the
 * phone is still nothing here runs and no location is requested. Everything goes to [Timeline.store],
 * on the phone only; [TimelineHealth] keeps a log (no coordinates) of what it did.
 *
 * All recorder state lives on one handler thread; [onStartCommand] and the receivers only post to it.
 */
class TimelineService : Service() {
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var backend: RecorderBackend? = null
    private var policy: RecorderPolicy? = null
    private var play = false
    private var last: TimelinePoint? = null
    private var written = 0
    private var confirming = false
    /** How often in a row the phone was still with no fix to say where. */
    private var blind = 0
    private val health by lazy { TimelineMotion.health(this) }
    // The policy check runs on a wake-up alarm, never Handler.postDelayed: a handler delay counts only
    // awake time, so with the screen off and the fixes batched it could take an hour of real time to see
    // a stop, with GPS on all along. Only while recording; idle at a stay nothing is scheduled.
    private val alarms by lazy { getSystemService(ALARM_SERVICE) as AlarmManager }
    private val tick = AlarmManager.OnAlarmListener {
        val p = policy
        if (p != null) {
            perform(p.onTick(System.currentTimeMillis()))
            if (p.recording) {
                backend?.keepWatching() // a one-shot sensor trigger that already fired must be asked for again
                scheduleTick()
            }
        }
    }

    /** The next policy check in about [RecorderPolicy.TICK_MS] (inexact: no exact-alarm permission needed); replaces a pending one. */
    private fun scheduleTick() {
        val h = handler ?: return
        runCatching { alarms.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + RecorderPolicy.TICK_MS, "vela:timeline", tick, h) }
    }

    /** The notification's text in the app language: a service's own context is in the phone's. */
    override fun getResources(): android.content.res.Resources = app.vela.ui.AppLocale.appResources ?: super.getResources()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            Timeline.set(this, false)
            finish()
            return START_NOT_STICKY
        }
        if (!TimelineMotion.has(this, Manifest.permission.ACCESS_FINE_LOCATION)) {
            health.log(TimelineHealth.PERM, "recorder not started: precise location not granted")
            finish()
            return START_NOT_STICKY
        }
        try {
            startForegroundCompat(buildNotification())
        } catch (t: Throwable) {
            // Android 12+ refuses a start from the background that no event allowed; Android 14 also
            // needs "Allow all the time" for a location service started that way.
            health.log(TimelineHealth.START, "foreground refused: ${t.javaClass.simpleName}")
            finish()
            return START_NOT_STICKY
        }
        ensureLoop()
        val h = handler ?: return START_NOT_STICKY
        when (intent?.action) {
            TimelineMotion.ACTION_EVENTS -> {
                val events = intent?.let { TimelineMotion.decode(it) }.orEmpty()
                h.post { handle(events) }
            }
            TimelineMotion.ACTION_HINT -> {
                val t = intent?.getLongExtra(TimelineMotion.EXTRA_T, System.currentTimeMillis()) ?: System.currentTimeMillis()
                h.post { hint(t) }
            }
            else -> h.post { startedByApp() }
        }
        // Not sticky: a restart from the background may not start a location service (Android 14);
        // the next transition, geofence exit or app start brings it back.
        return START_NOT_STICKY
    }

    /** Called by the receivers when this service is already running. */
    fun post(events: List<MotionEvent>) {
        handler?.post { handle(events) }
    }

    fun postHint(tMs: Long) {
        handler?.post { hint(tMs) }
    }

    private fun ensureLoop() {
        if (thread != null) return
        val t = HandlerThread("vela-timeline").also { it.start() }
        val h = Handler(t.looper)
        thread = t
        handler = h
        play = TimelineMotion.playAvailable(this)
        policy = RecorderPolicy(atStay = TimelineMotion.stay(this) != null, startMs = System.currentTimeMillis())
        backend = if (play) {
            FusedBackend(this, h) { record(it) }
        } else {
            AospBackend(
                this, h, { record(it) },
                onMoved = { hint(System.currentTimeMillis()) },
                onStationary = { handle(listOf(MotionEvent(Motion.STILL, true, System.currentTimeMillis()))) },
            )
        }
        health.log(TimelineHealth.START, "recorder up (" + (if (play) "Play services" else "motion sensors") + ")")
        instance = this // last: a receiver that sees it can post to a handler that exists
    }

    private fun handle(events: List<MotionEvent>) {
        val p = policy ?: return
        for (e in events) perform(p.onMotion(e))
    }

    private fun hint(tMs: Long) {
        val p = policy ?: return
        perform(p.onMovementHint(tMs))
    }

    /** Started with no event: the app opened, or the user turned the timeline on. */
    private fun startedByApp() {
        val p = policy ?: return
        if (p.recording) return
        val stay = TimelineMotion.stay(this)
        if (stay == null) {
            perform(p.onMovementHint(System.currentTimeMillis())) // somewhere unknown: record until it proves still
        } else if (play) {
            finish() // at a stay: the transition or the geofence wakes us, nothing runs meanwhile
        } else {
            backend?.watchStay(stay.lat, stay.lng) // no Play services: stay up, idle, with the motion trigger armed
        }
    }

    private fun perform(actions: List<RecorderAction>) {
        val b = backend ?: return
        for (a in actions) {
            when (a) {
                is RecorderAction.Sample -> {
                    b.sample(a.plan)
                    scheduleTick()
                    health.log(TimelineHealth.START, "sampling every ${a.plan.intervalMs / 1000} s / ${a.plan.minDistanceM.toInt()} m, batched ${a.plan.maxDelayMs / 1000} s")
                }
                is RecorderAction.Departure -> departure(a.tMs)
                RecorderAction.ConfirmStay -> confirmStay()
            }
        }
    }

    private fun record(loc: Location) {
        val p = TimelinePoint(
            t = if (loc.time > 0) loc.time else System.currentTimeMillis(),
            lat = loc.latitude, lng = loc.longitude,
            acc = if (loc.hasAccuracy()) loc.accuracy.toDouble() else Double.NaN,
        )
        if (!RecorderPolicy.shouldStore(last, p)) return
        runCatching { Timeline.store(this).append(p) }
        last = p
        written++
        policy?.let { perform(it.onFix(p, if (loc.hasSpeed()) loc.speed else null)) }
    }

    /** Leaving a stay: a still-proof anchor at the stay's own coordinates, timed by the movement event. */
    private fun departure(tMs: Long) {
        val s = TimelineMotion.stay(this) ?: return
        backend?.unwatchStay()
        val t = maxOf(tMs, s.tMs + 1)
        val store = Timeline.store(this)
        // The day view reads one day file at a time: a stay over midnight gets an anchor pair at each
        // midnight it spans (one ms before, and at), or the evening and the morning are no visit at all.
        val zone = java.time.ZoneId.systemDefault()
        var day = java.time.Instant.ofEpochMilli(s.tMs).atZone(zone).toLocalDate()
        val lastDay = java.time.Instant.ofEpochMilli(t).atZone(zone).toLocalDate()
        var n = 0
        while (day.isBefore(lastDay) && n++ < MAX_STAY_DAYS) {
            day = day.plusDays(1)
            val midnight = day.atStartOfDay(zone).toInstant().toEpochMilli()
            runCatching { store.append(TimelinePoint(midnight - 1, s.lat, s.lng, Double.NaN, still = true)) }
            if (midnight < t) runCatching { store.append(TimelinePoint(midnight, s.lat, s.lng, Double.NaN, still = true)) }
        }
        runCatching { store.append(TimelinePoint(t, s.lat, s.lng, Double.NaN, still = true)) }
        TimelineMotion.clearStay(this)
        health.log(TimelineHealth.DEPART, "departure anchor written")
    }

    /**
     * The phone has been still: one balanced fix, the arrival anchor (timed when it stopped), the
     * stay geofence, then no more location requests. With Play services the service ends here.
     */
    private fun confirmStay() {
        if (confirming) return
        val b = backend ?: return
        confirming = true
        b.oneFix { loc ->
            confirming = false
            val p = policy ?: return@oneFix
            val now = System.currentTimeMillis()
            // The wait can outlast the stay: movement, a switch-off, or the policy no longer agreeing.
            if (!Timeline.isOn(this) || RecorderAction.ConfirmStay !in p.onTick(now)) {
                health.log(TimelineHealth.STAY, "stay not confirmed: it moved or was switched off meanwhile")
                return@oneFix
            }
            val recent = last?.takeIf { now - it.t < 10 * 60_000L }
            val here = loc?.takeIf { !it.hasAccuracy() || it.accuracy <= 150f }
            val hereAcc = if (here != null && here.hasAccuracy()) here.accuracy.toDouble() else Double.NaN
            // The fresh fix, unless the last stored one (just before it stopped) is the more accurate.
            val useHere = here != null && (recent == null || recent.acc.isNaN() || (!hereAcc.isNaN() && hereAcc <= recent.acc))
            val anchor = if (useHere && here != null) Triple(here.latitude, here.longitude, hereAcc)
                else if (recent != null) Triple(recent.lat, recent.lng, recent.acc) else null
            if (anchor == null) {
                if (++blind < MAX_BLIND) {
                    health.log(TimelineHealth.STAY, "still, but no fix to anchor on; retrying")
                    return@oneFix
                }
                // Indoors with nothing to say where: GPS must not run on until someone goes out. Nothing is written, and the next move records again.
                blind = 0
                p.onStayConfirmed(now)
                b.pause()
                health.log(TimelineHealth.STAY, "still, and no fix to be had; no location requested until it moves")
                return@oneFix
            }
            blind = 0
            val (lat, lng, acc) = anchor
            val startMs = p.stayStartMs(now)
            runCatching { Timeline.store(this).append(TimelinePoint(startMs, lat, lng, acc, still = true)) }
            TimelineMotion.saveStay(this, Stay(startMs, lat, lng))
            p.onStayConfirmed(now)
            b.pause()
            val wakes = b.watchStay(lat, lng)
            health.log(TimelineHealth.STAY, "stay confirmed after $written fixes; no location requested until it moves")
            written = 0
            // Without a wake trigger (no Allow all the time, no motion sensor) stopping would end the
            // recording for good, so stay up idle: still no location request, only the notification.
            if (play && wakes) finish()
            else health.log(TimelineHealth.STAY, "staying up idle: nothing could wake the recorder after a stop")
        }
    }

    /** Stops the service and stops handing it events at once (stopSelf is not instant; events queued meanwhile would be lost). */
    private fun finish() {
        if (instance === this) instance = null
        stopSelf()
    }

    override fun onDestroy() {
        // The fields stay set: a callback already running on the recorder thread must not meet a null.
        handler?.removeCallbacksAndMessages(null)
        runCatching { alarms.cancel(tick) }
        runCatching { backend?.close() }
        thread?.quitSafely()
        if (instance === this) instance = null
        runCatching { health.log(TimelineHealth.STOP, "recorder stopped") }
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, getString(R.string.timeline_channel), NotificationManager.IMPORTANCE_LOW).apply {
                    setShowBadge(false)
                },
            )
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, TimelineService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_nav)
            .setContentTitle(getString(R.string.timeline_notif_title))
            .setContentText(getString(R.string.timeline_notif_text))
            .setContentIntent(open)
            .addAction(0, getString(R.string.timeline_stop), stop)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun startForegroundCompat(n: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        else startForeground(NOTIF_ID, n)
    }

    companion object {
        const val ACTION_STOP = "app.vela.timeline.STOP"
        private const val CHANNEL_ID = "vela_timeline"
        private const val NOTIF_ID = 4711
        /** A stay older than this many days (a departure missed for weeks) gets no more midnight anchors. */
        private const val MAX_STAY_DAYS = 31

        /** About five minutes of asking every [RecorderPolicy.TICK_MS]. */
        private const val MAX_BLIND = 10

        /** The running recorder, so a receiver can hand events to it without starting anything. */
        @Volatile var instance: TimelineService? = null
    }
}
