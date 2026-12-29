package app.phonetube

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.VolumeProvider
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import androidx.core.content.ContextCompat
import org.json.JSONObject
import kotlin.concurrent.thread

/** Keeps the app alive while a video plays, and shows it on the lock screen and in the notifications. */
class PlaybackService : Service() {
    companion object {
        /** From the buttons of Android to the page: the action and the second for "seekto" */
        var onAction: ((String, Double) -> Unit)? = null
        private var state: JSONObject? = null
        private var running: PlaybackService? = null

        /** A TV plays, and the volume in the state is that of the TV */
        val hasRemoteVolume get() = (state?.optInt("volume", -1) ?: -1) >= 0

        /** @param step 1 or -1 */
        fun turnRemoteVolume(step: Int) {
            val volume = ((state ?: return).optInt("volume") + step * 5).coerceIn(0, 100)
            state?.put("volume", volume)
            running?.update()
            onAction?.invoke("volume", volume.toDouble())
        }

        /** @param newState as src/android/media.js sends it, null when no video is open */
        fun show(context: Context, newState: JSONObject?) {
            state = newState
            val service = running
            when {
                newState == null -> service?.end()
                service != null -> service.update()
                // Android allows the start only while the app is on the screen. It is there when a video starts
                newState.optBoolean("playing") -> runCatching { context.startForegroundService(Intent(context, PlaybackService::class.java)) }
            }
        }
    }

    private lateinit var session: MediaSession
    private lateinit var awake: PowerManager.WakeLock
    private lateinit var wifi: WifiManager.WifiLock
    private var pictureUrl = ""
    private var picture: Bitmap? = null
    private var remoteVolume: VolumeProvider? = null

    private val unplugged = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) { onAction?.invoke("pause", 0.0) }
    }

    override fun onBind(intent: Intent) = null

    override fun onCreate() {
        super.onCreate()
        running = this
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("playback", getString(R.string.channel_playback), NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) }
        )
        awake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "phonetube:playback").apply { setReferenceCounted(false) }
        @Suppress("DEPRECATION")
        wifi = applicationContext.getSystemService(WifiManager::class.java).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "phonetube:relay").apply { setReferenceCounted(false) }
        registerReceiver(unplugged, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        session = MediaSession(this, "PhoneTube").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = send("play")
                override fun onPause() = send("pause")
                override fun onStop() = send("pause")
                override fun onSkipToNext() = send("nexttrack")
                override fun onSkipToPrevious() = send("previoustrack")
                override fun onSeekTo(position: Long) = send("seekto", position / 1000.0)
            })
            setSessionActivity(PendingIntent.getActivity(this@PlaybackService, 0, Intent(this@PlaybackService, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            isActive = true
        }
        // Already here: a stop may come before onStartCommand, and Android closes the app when a service ends without its notification
        update()
    }

    /** At once not the running one: a video that starts before onDestroy needs a new service */
    private fun end() {
        if (running === this) running = null
        stopSelf()
    }

    private fun send(action: String, seconds: Double = 0.0) { onAction?.invoke(action, seconds) }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        intent?.action?.let(::send)
        update()
        if (state == null) end()
        return START_NOT_STICKY
    }

    private fun update() {
        val s = state ?: JSONObject()
        val playing = s.optBoolean("playing")
        val actions = s.optJSONArray("actions")?.let { list -> List(list.length(), list::getString) } ?: emptyList()

        val onTv = s.has("volume")
        // Most TVs play without the phone, but one with Google Cast takes the video from it (Relay.kt), also ahead while it is paused
        val relays = s.optBoolean("relay")
        if (relays) wifi.acquire() else wifi.release()
        if (relays || (playing && !onTv)) awake.acquire(6 * 60 * 60 * 1000L) else awake.release()
        loadPicture(s.optString("picture"))
        updateVolume(if (hasRemoteVolume) s.optInt("volume") else null)

        session.setMetadata(MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, s.optString("title"))
            .putString(MediaMetadata.METADATA_KEY_ARTIST, s.optString("artist"))
            .putLong(MediaMetadata.METADATA_KEY_DURATION, if (s.has("duration")) (s.getDouble("duration") * 1000).toLong() else -1)
            .putBitmap(MediaMetadata.METADATA_KEY_ART, picture).build())
        var allowed = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE
        if ("seekto" in actions && s.has("duration")) allowed = allowed or PlaybackState.ACTION_SEEK_TO
        if ("nexttrack" in actions) allowed = allowed or PlaybackState.ACTION_SKIP_TO_NEXT
        if ("previoustrack" in actions) allowed = allowed or PlaybackState.ACTION_SKIP_TO_PREVIOUS
        session.setPlaybackState(PlaybackState.Builder().setActions(allowed).setState(
            if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
            (s.optDouble("position", 0.0) * 1000).toLong(), if (playing) s.optDouble("speed", 1.0).toFloat() else 0f
        ).build())

        val buttons = listOfNotNull(
            if ("previoustrack" in actions) button("previoustrack", android.R.drawable.ic_media_previous, R.string.previous) else null,
            if (playing) button("pause", android.R.drawable.ic_media_pause, R.string.pause) else button("play", android.R.drawable.ic_media_play, R.string.play),
            if ("nexttrack" in actions) button("nexttrack", android.R.drawable.ic_media_next, R.string.next) else null,
            if ("stopcast" in actions) button("stopcast", android.R.drawable.ic_menu_close_clear_cancel, R.string.stop_casting) else null
        )
        val notification = Notification.Builder(this, "playback")
            .setSmallIcon(R.drawable.ic_notification).setLargeIcon(picture)
            .setContentTitle(s.optString("title")).setContentText(s.optString("artist"))
            .setContentIntent(session.controller.sessionActivity).setOngoing(playing)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(*buttons.indices.take(3).toIntArray()))
            .apply { buttons.forEach(::addAction) }.build()

        if (Build.VERSION.SDK_INT >= 29) startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        else startForeground(1, notification)
    }

    /** @param volume of the TV, null: the sound is on the phone */
    private fun updateVolume(volume: Int?) {
        if (volume == null) {
            if (remoteVolume != null) session.setPlaybackToLocal(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
            remoteVolume = null
            return
        }
        val provider = remoteVolume ?: object : VolumeProvider(VOLUME_CONTROL_ABSOLUTE, 100, volume) {
            override fun onSetVolumeTo(volume: Int) = send("volume", volume.toDouble())
            override fun onAdjustVolume(direction: Int) { if (direction != 0) turnRemoteVolume(direction) }
        }.also { remoteVolume = it; session.setPlaybackToRemote(it) }
        if (provider.currentVolume != volume) provider.currentVolume = volume
    }

    private fun button(action: String, icon: Int, label: Int) = Notification.Action.Builder(
        Icon.createWithResource(this, icon), getString(label),
        PendingIntent.getService(this, 0, Intent(this, PlaybackService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE)
    ).build()

    private fun loadPicture(url: String) {
        if (url == pictureUrl) return
        pictureUrl = url
        picture = null
        if (!url.startsWith("https://")) return
        thread {
            val loaded = runCatching {
                if (url.startsWith(Offline.ADDRESS)) BitmapFactory.decodeFile(Offline.file(this, url.substringAfterLast('/')).path)
                else Net.fetch("GET", url, emptyMap(), null).body.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
            }.getOrNull() ?: return@thread
            ContextCompat.getMainExecutor(this).execute { if (url == pictureUrl && running === this) { picture = loaded; update() } }
        }
    }

    /** The app was swiped away: its page is gone, so nothing plays any more */
    override fun onTaskRemoved(intent: Intent?) = end()

    override fun onDestroy() {
        if (running === this) running = null
        unregisterReceiver(unplugged)
        awake.release()
        wifi.release()
        session.release()
        super.onDestroy()
    }
}
