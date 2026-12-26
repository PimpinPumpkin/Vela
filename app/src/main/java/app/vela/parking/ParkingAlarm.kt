package app.vela.parking

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import app.vela.MainActivity
import app.vela.R
import app.vela.core.data.ParkingStore

/**
 * The alarm of the parking timer (SPEC 5.7): exact while Android grants it, else one it may hold
 * back for some minutes to save battery. One at a time; setting it replaces the one before.
 */
object ParkingAlarm {
    internal const val ACTION_OVER = "app.vela.parking.TIMER_OVER"
    private const val CHANNEL = "parking"
    private const val NOTIF_ID = 41

    /** Whether the alarm comes on the minute. Android 12 and later let the user decide. */
    fun exact(context: Context): Boolean =
        Build.VERSION.SDK_INT < 31 || context.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() == true

    fun set(context: Context, endsAtMs: Long) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        val pi = pending(context)
        // The grant can go between the question and the call, so the exact one is caught too.
        val done = exact(context) && runCatching { am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, endsAtMs, pi) }.isSuccess
        if (!done) runCatching { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, endsAtMs, pi) }
    }

    /** Takes the alarm back, and its notification when it has already come. */
    fun cancel(context: Context) {
        runCatching { context.getSystemService(AlarmManager::class.java)?.cancel(pending(context)) }
        runCatching { context.getSystemService(NotificationManager::class.java)?.cancel(NOTIF_ID) }
    }

    private fun pending(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, 0, Intent(context, ParkingAlarmReceiver::class.java).setAction(ACTION_OVER),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    internal fun show(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.parking_timer_title), NotificationManager.IMPORTANCE_HIGH),
        )
        val open = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_parking)
            .setContentTitle(context.getString(R.string.parking_timer_over))
            .setContentText(context.getString(R.string.parking_timer_over_text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        runCatching { nm.notify(NOTIF_ID, notification) }
    }
}

/** The end of the timer, and the start of the phone, which has forgotten its alarms: a timer that
 *  still runs is set again, and one that ended while the phone was off is told now. */
class ParkingAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ParkingAlarm.ACTION_OVER && intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        val store = ParkingStore(context.applicationContext)
        val timer = store.timer() ?: return
        if (timer.minutesLeft(System.currentTimeMillis()) != null) {
            ParkingAlarm.set(context, timer.endsAtMs)
        } else if (!timer.alerted) {
            store.saveTimer(timer.copy(alerted = true))
            ParkingAlarm.show(context)
        }
    }
}
