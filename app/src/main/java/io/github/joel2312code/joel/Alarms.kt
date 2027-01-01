package io.github.joel2312code.joel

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
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject

/**
 * Reminders and timers that ring even when the app is closed or the phone was restarted. The page sends the whole
 * list each time it changes ([{id, text, due (ms), kind "reminder" | "timer" | "focus" | "pc" | "habits"}]); it's kept here so it can be set
 * again after a restart, and the widgets read it too.
 */
object Alarms {
    private const val LATE = 24 * 60 * 60 * 1000L
    private fun store(context: Context) = context.getSharedPreferences("alarms", Context.MODE_PRIVATE)

    fun list(context: Context): List<JSONObject> = try {
        val all = JSONArray(store(context).getString("list", "[]"))
        (0 until all.length()).mapNotNull { all.optJSONObject(it) }.filter { it.optString("id").isNotEmpty() && it.optLong("due") > 0 }
    } catch (e: Exception) {
        emptyList()
    }

    private fun save(context: Context, list: List<JSONObject>) = store(context).edit().putString("list", JSONArray(list).toString()).commit()

    private fun ring(context: Context, id: String): PendingIntent = PendingIntent.getBroadcast(context, 0,
        Intent(context, AlarmReceiver::class.java).setData(Uri.fromParts("joel-alarm", id, null)).addFlags(Intent.FLAG_RECEIVER_FOREGROUND),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(context, 0,
        Intent(context, MainActivity::class.java).setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    @Synchronized
    fun replace(context: Context, json: String) {
        val alarms = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        list(context).forEach { alarms.cancel(ring(context, it.optString("id"))) }
        val fresh = try { JSONArray(json) } catch (e: Exception) { return }
        val coming = (0 until fresh.length()).mapNotNull { fresh.optJSONObject(it) }
        if (coming.none { it.optString("kind") == "focus" } && list(context).any { it.optString("kind") == "focus" }) Widgets.setQuiet(context, false)
        save(context, coming)
        setAll(context)
    }

    private fun setAll(context: Context) {
        val alarms = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val exact = Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()
        for (one in list(context)) {
            val due = one.optLong("due")
            val ring = ring(context, one.optString("id"))
            when {
                !exact -> alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, due, ring)
                // Android lets a sleeping phone ring an ordinary alarm only every few minutes, which is too coarse for a timer
                one.optString("kind") in listOf("timer", "focus") -> alarms.setAlarmClock(AlarmManager.AlarmClockInfo(due, openApp(context)), ring)
                else -> alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, due, ring)
            }
        }
    }

    /** After a restart or an update: ring what was missed, set the rest again. */
    @Synchronized
    fun restore(context: Context) {
        val now = System.currentTimeMillis()
        val (missed, coming) = list(context).partition { it.optLong("due") <= now }
        save(context, coming)
        missed.filter { it.optLong("due") > now - if (it.optString("kind") == "habits") LATE / 8 else LATE }.forEach { show(context, it) }
        setAll(context)
    }

    @Synchronized
    fun fired(context: Context, id: String) {
        val all = list(context)
        val one = all.firstOrNull { it.optString("id") == id } ?: return
        save(context, all - one)
        show(context, one)
    }

    fun canNotify(context: Context): Boolean {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        return manager.areNotificationsEnabled() &&
            (Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)
    }

    private fun show(context: Context, one: JSONObject) {
        val kind = one.optString("kind")
        val focus = kind == "focus"
        val timer = focus || kind == "timer"
        if (focus) Widgets.setQuiet(context, false)
        if (!canNotify(context)) return
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = if (timer) "timers" else if (kind == "habits") "habits" else "reminders"
        manager.createNotificationChannel(NotificationChannel(channel, if (timer) "Timers" else if (kind == "habits") "Habits" else "Reminders",
            if (kind == "habits") NotificationManager.IMPORTANCE_DEFAULT else NotificationManager.IMPORTANCE_HIGH).apply {
            enableVibration(true)
            if (timer) setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM), AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
        })
        val text = one.optString("text")
        manager.notify(one.optString("id"), 1, Notification.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_notify)
            .setColor(Widgets.accent(context))
            .setContentTitle(if (timer) "Time's up" else if (kind == "habits") "Habits still open today" else text)
            .setContentText(if (focus) "Focus is done. Take a break." else if (timer) (if (text == "Timer") "Your timer is done" else text) else if (kind == "habits") text else if (kind == "pc") "Reminder from your PC" else "Reminder from JOEL")
            .setCategory(if (timer) Notification.CATEGORY_ALARM else Notification.CATEGORY_REMINDER)
            .setWhen(one.optLong("due")).setShowWhen(true)
            .setContentIntent(openApp(context)).setAutoCancel(true).build())
    }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Alarms.fired(context, intent.data?.schemeSpecificPart ?: return)
        Widgets.background { Widgets.showAll(context) }
    }
}

/** The phone restarted, its clock changed, or the app was updated: Android has forgotten the alarms. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action in listOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_TIME_CHANGED)) Alarms.restore(context)
    }
}
