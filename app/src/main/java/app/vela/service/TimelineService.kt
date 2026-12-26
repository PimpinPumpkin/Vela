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
import app.vela.core.model.LatLng
import app.vela.core.timeline.Motion
import app.vela.core.timeline.MotionEvent
import app.vela.core.timeline.RecorderAction
import app.vela.core.timeline.RecorderPolicy
import app.vela.core.timeline.TimelineHealth
import app.vela.core.timeline.TimelinePoint
import app.vela.ui.Timeline

/**
 * The timeline's recorder (SPEC 5.12). [RecorderPolicy] picks the sampling for how fast the phone goes and, once it has been still long
 * enough, the service writes a still-proof arrival anchor and asks for no location until the motion sensor fires. It stays up for that, with
 * its low-key notification: nothing else can start it again with Vela closed. Everything goes to [Timeline.store], on the phone only;
 * [TimelineHealth] keeps a log, without coordinates, of what it did.
 *
 * All recorder state lives on one handler thread; [onStartCommand] only posts to it.
 */
class TimelineService : Service() {
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var backend: RecorderSensors? = null
    private var policy: RecorderPolicy? = null
    private var last: TimelinePoint? = null
    private var written = 0
    private var confirming = false
    /** How often in a row the phone was still with no fix to say where. */
    private var blind = 0
    private val health by lazy { TimelineState.health(this) }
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
        if (intent == null && !Timeline.isOn(this)) { finish(); return START_NOT_STICKY }
        if (!TimelineState.has(this, Manifest.permission.ACCESS_FINE_LOCATION)) {
            health.log(TimelineHealth.PERM, "recorder not started: precise location not granted")
            finish()
            return START_NOT_STICKY
        }
        try {
            startForegroundCompat(buildNotification())
        } catch (t: Throwable) {
            // Android 12 and later refuse most starts from the background.
            health.log(TimelineHealth.START, "foreground refused: ${t.javaClass.simpleName}")
            finish()
            return START_NOT_STICKY
        }
        ensureLoop()
        val h = handler ?: return START_NOT_STICKY
        h.post { started() }
        // Killed for memory, it is started again. Android refuses the foreground part without "Allow all the time" and the battery
        // exemption; that is logged above, and opening Vela brings it back.
        return START_STICKY
    }

    private fun ensureLoop() {
        if (thread != null) return
        val t = HandlerThread("vela-timeline").also { it.start() }
        val h = Handler(t.looper)
        thread = t
        handler = h
        policy = RecorderPolicy(atStay = TimelineState.stay(this) != null, startMs = System.currentTimeMillis())
        backend = RecorderSensors(
            this, h, { record(it) },
            onMoved = { hint(System.currentTimeMillis()) },
            onStationary = { policy?.let { perform(it.onMotion(MotionEvent(Motion.STILL, true, System.currentTimeMillis()))) } },
        )
        health.log(TimelineHealth.START, "recorder up")
        running = true
    }

    private fun hint(tMs: Long) {
        val p = policy ?: return
        perform(p.onMovementHint(tMs))
    }

    /** The app opened, the phone restarted, or the timeline was turned on. */
    private fun started() {
        val p = policy ?: return
        if (p.recording) return
        val stay = TimelineState.stay(this)
        if (stay == null) perform(p.onMovementHint(System.currentTimeMillis())) // somewhere unknown: record until it proves still
        else backend?.watchStay(LatLng(stay.lat, stay.lng)) // idle until it moves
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
        val s = TimelineState.stay(this) ?: return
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
        TimelineState.clearStay(this)
        health.log(TimelineHealth.DEPART, "departure anchor written")
    }

    /**
     * The phone has been still: one fix, the arrival anchor (timed when it stopped), and
     * then no more location requests until the phone moves.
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
                b.watchStay(null)
                health.log(TimelineHealth.STAY, "still, and no fix to be had; no location requested until it moves")
                return@oneFix
            }
            blind = 0
            val (lat, lng, acc) = anchor
            val startMs = p.stayStartMs(now)
            runCatching { Timeline.store(this).append(TimelinePoint(startMs, lat, lng, acc, still = true)) }
            TimelineState.saveStay(this, Stay(startMs, lat, lng))
            p.onStayConfirmed(now)
            b.pause()
            b.watchStay(LatLng(lat, lng))
            health.log(TimelineHealth.STAY, "stay confirmed after $written fixes; no location requested until it moves")
            written = 0
        }
    }

    private fun finish() {
        running = false
        stopSelf()
    }

    override fun onDestroy() {
        // The fields stay set: a callback already running on the recorder thread must not meet a null.
        handler?.removeCallbacksAndMessages(null)
        runCatching { alarms.cancel(tick) }
        runCatching { backend?.close() }
        thread?.quitSafely()
        running = false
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

        /** Whether the recorder is up. */
        @Volatile var running = false
            private set
    }
}
