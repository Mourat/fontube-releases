package app.phonetube

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import org.json.JSONObject

/** Keeps the app alive while Yandex translates a video: the page asks Yandex again and again, and Android stops an app without a service. */
class TranslationService : Service() {
    companion object {
        private var state = JSONObject()
        private var running: TranslationService? = null

        /** @param newState the title and the text of the notification, empty when nothing is being translated */
        fun show(context: Context, newState: JSONObject) {
            state = newState
            val service = running
            when {
                !newState.has("title") -> service?.end()
                service != null -> service.update()
                // Android allows the start only while the app is on the screen. Without it the page still waits as long as it lives
                else -> runCatching { context.startForegroundService(Intent(context, TranslationService::class.java)) }
            }
        }

        fun tellEnd(context: Context, message: JSONObject) {
            val url = Uri.parse(message.getString("url"))
            val open = Intent(Intent.ACTION_VIEW, url, context, MainActivity::class.java)
            channel(context, "translated", R.string.channel_translated, NotificationManager.IMPORTANCE_HIGH)
                .notify(url.toString(), 3, builder(context, "translated", message)
                    .setContentIntent(PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE)).setAutoCancel(true).build())
        }

        private fun channel(context: Context, id: String, name: Int, importance: Int) = context.getSystemService(NotificationManager::class.java).apply {
            createNotificationChannel(NotificationChannel(id, context.getString(name), importance).apply { setShowBadge(importance > NotificationManager.IMPORTANCE_LOW) })
        }

        private fun builder(context: Context, channel: String, message: JSONObject) = Notification.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_notification).setContentTitle(message.optString("title")).setContentText(message.optString("text"))
    }

    private lateinit var awake: PowerManager.WakeLock

    override fun onBind(intent: Intent) = null

    override fun onCreate() {
        super.onCreate()
        running = this
        channel(this, "translating", R.string.channel_translating, NotificationManager.IMPORTANCE_LOW)
        // As long as the page waits, see MAX_TIME in src/main/voice-over-orders.js
        awake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "phonetube:translation").apply { acquire(2 * 60 * 60 * 1000L) }
        // Already here, and end() as it is: see PlaybackService
        update()
    }

    private fun end() {
        if (running === this) running = null
        stopSelf()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        update()
        if (!state.has("title")) end()
        return START_NOT_STICKY
    }

    private fun update() {
        val notification = builder(this, "translating", state).setOngoing(true)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(2, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(2, notification)
    }

    /** Android ends this kind of service after some hours */
    override fun onTimeout(startId: Int, type: Int) = end()

    /** The app was swiped away, and the page that waited with it */
    override fun onTaskRemoved(intent: Intent?) = end()

    override fun onDestroy() {
        if (running === this) running = null
        if (awake.isHeld) awake.release()
        super.onDestroy()
    }
}
