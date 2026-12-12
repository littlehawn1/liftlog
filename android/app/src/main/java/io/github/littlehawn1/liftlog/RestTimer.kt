package io.github.littlehawn1.liftlog

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

/**
 * Rest countdown in the notification shade (and, on Android 16+, as a live timer chip in the status bar), so the rest
 * timer is visible from any app. Lift Log opens  liftlog://rest?end=<epoch ms>&t=<title>&n=<next set>  when a rest
 * starts or changes, and  liftlog://rest?end=0  when it's skipped or the workout ends. When the rest runs out, a
 * "Rest is up" alert vibrates (no sound, so music isn't lowered) and replaces the countdown.
 */
object RestTimer {
    const val ID = 4711
    private const val CH_COUNT = "rest-countdown"
    private const val CH_UP = "rest-up"

    fun channels(c: Context) {
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_COUNT, "Rest timer", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "The rest countdown during a workout"
            setSound(null, null); enableVibration(false); setShowBadge(false)
        })
        nm.createNotificationChannel(NotificationChannel(CH_UP, "Rest is up", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Buzzes when your rest is over"
            setSound(null, null); enableVibration(true); vibrationPattern = longArrayOf(0, 300, 150, 300)
        })
    }

    private fun openApp(c: Context): PendingIntent {
        val i = c.packageManager.getLaunchIntentForPackage(c.packageName)!!.addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return PendingIntent.getActivity(c, 1, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun alarm(c: Context, title: String, next: String) = PendingIntent.getBroadcast(
        c, 2, Intent(c, RestUpReceiver::class.java).putExtra("t", title).putExtra("n", next),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    fun show(c: Context, end: Long, title: String, next: String) {
        channels(c)
        val nm = c.getSystemService(NotificationManager::class.java)
        val left = end - System.currentTimeMillis()
        val b = Notification.Builder(c, CH_COUNT)
            .setSmallIcon(R.drawable.ic_notification_icon)
            .setContentTitle(title.ifEmpty { "Resting" })
            .setContentText(next.ifEmpty { "Lift Log rest timer" })
            .setUsesChronometer(true).setChronometerCountDown(true).setWhen(end).setShowWhen(true)
            .setOngoing(true).setOnlyAlertOnce(true)
            .setTimeoutAfter(left + 1000)
            .setContentIntent(openApp(c))
            .setCategory(if (Build.VERSION.SDK_INT >= 31) Notification.CATEGORY_STOPWATCH else Notification.CATEGORY_PROGRESS)
        // Android 16+: ask for a "Live Update", which shows the countdown as a chip in the status bar
        // (Notification.EXTRA_REQUEST_PROMOTED_ONGOING; set by name so it builds against the current SDK).
        if (Build.VERSION.SDK_INT >= 36) b.addExtras(Bundle().apply { putBoolean("android.requestPromotedOngoing", true) })
        nm.notify(ID, b.build())
        // "Rest is up" exactly on time, even when Lift Log is in the background
        val am = c.getSystemService(AlarmManager::class.java)
        val pi = alarm(c, title, next)
        try {
            if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, end, pi)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, end, pi)
        } catch (_: SecurityException) { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, end, pi) }
    }

    fun cancel(c: Context) {
        c.getSystemService(NotificationManager::class.java).cancel(ID)
        c.getSystemService(AlarmManager::class.java).cancel(alarm(c, "", ""))
    }

    fun restUp(c: Context, next: String) {
        channels(c)
        val n = Notification.Builder(c, CH_UP)
            .setSmallIcon(R.drawable.ic_notification_icon)
            .setContentTitle("Rest is up")
            .setContentText(if (next.isNotEmpty()) "Next: $next" else "Next set")
            .setAutoCancel(true).setTimeoutAfter(5 * 60_000L)
            .setContentIntent(openApp(c))
            .setCategory(Notification.CATEGORY_REMINDER)
            .build()
        c.getSystemService(NotificationManager::class.java).notify(ID, n)
    }
}

class RestUpReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) { RestTimer.restUp(c, i.getStringExtra("n") ?: "") }
}

/** Invisible: takes the liftlog://rest link from the page, updates the notification and closes straight away. */
class RestActivity : ComponentActivity() {
    private var end = 0L; private var title = ""; private var next = ""
    private val ask = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) RestTimer.show(this, end, title, next); close() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val d = intent?.data
        end = d?.getQueryParameter("end")?.toLongOrNull() ?: 0L
        title = d?.getQueryParameter("t") ?: ""; next = d?.getQueryParameter("n") ?: ""
        if (end <= System.currentTimeMillis()) { RestTimer.cancel(this); close(); return }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            ask.launch(Manifest.permission.POST_NOTIFICATIONS); return
        }
        RestTimer.show(this, end, title, next); close()
    }

    @Suppress("DEPRECATION")
    private fun close() { finish(); overridePendingTransition(0, 0) }
}
