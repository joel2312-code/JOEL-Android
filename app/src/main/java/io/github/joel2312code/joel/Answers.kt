package io.github.joel2312code.joel

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper

/**
 * You ask something and leave the app before the answer is there. Android would put the app to sleep, so while JOEL is
 * working a small service keeps it awake (three minutes at most), and the answer comes as a notification.
 */
object Answers {
    @Volatile var busy = false
        private set
    private var away = false                     // only touched on the main thread, like the service
    internal var service: AnswerService? = null
    private val main = Handler(Looper.getMainLooper())

    private fun manager(context: Context) = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    fun working(context: Context, on: Boolean) {
        busy = on
        main.post { if (!on) service?.finish() else if (away) start(context) }
    }

    fun left(activity: Activity) { away = true; if (busy) start(activity) }

    fun back(activity: Activity) {
        away = false
        service?.finish()
        manager(activity).cancel("answer", 1)
    }

    private fun start(context: Context) {
        if (service != null) return
        try { context.startForegroundService(Intent(context, AnswerService::class.java)) }
        catch (e: IllegalStateException) { /* Android won't allow it right now: the answer waits in the app */ }
    }

    fun show(context: Context, title: String, text: String) {
        if (!Alarms.canNotify(context) || text.isBlank()) return
        manager(context).createNotificationChannel(NotificationChannel("answers", "Answers", NotificationManager.IMPORTANCE_HIGH))
        manager(context).notify("answer", 1, Notification.Builder(context, "answers")
            .setSmallIcon(R.drawable.ic_notify).setColor(Widgets.accent(context))
            .setContentTitle(title).setContentText(text).setStyle(Notification.BigTextStyle().bigText(text))
            .setCategory(Notification.CATEGORY_MESSAGE).setShowWhen(true)
            .setContentIntent(Alarms.openApp(context)).setAutoCancel(true).build())
    }

    internal fun needed() = busy && away

    internal fun workingNotification(context: Context): Notification {
        manager(context).createNotificationChannel(NotificationChannel("working", "While he works", NotificationManager.IMPORTANCE_LOW))
        return Notification.Builder(context, "working").setSmallIcon(R.drawable.ic_notify).setColor(Widgets.accent(context))
            .setContentTitle("Working on it").setContentText("I'll tell you when it's done.").setProgress(0, 0, true)
            .setContentIntent(Alarms.openApp(context)).setOngoing(true).build()
    }
}

class AnswerService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // always shown first, also when the answer has just come: Android insists on it once the service was asked for
        val note = Answers.workingNotification(this)
        if (Build.VERSION.SDK_INT >= 34) startForeground(7, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE) else startForeground(7, note)
        Answers.service = this
        if (!Answers.needed()) finish()
        return START_NOT_STICKY
    }

    fun finish() {
        Answers.service = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onTimeout(startId: Int) = finish()

    override fun onDestroy() {
        if (Answers.service === this) Answers.service = null
        super.onDestroy()
    }
}
