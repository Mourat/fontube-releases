package app.fontube

import android.annotation.SuppressLint
import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager
import kotlin.concurrent.thread

private const val TYPE = "_googlecast._tcp"
/** The player that every such TV has, "Default Media Receiver" */
private const val PLAYER = "CC1AD845"
private const val ME = "sender-0"
private const val DEVICE = "receiver-0"
private const val SPACE = "urn:x-cast:com.google.cast."
/** Milliseconds */
private const val LEFT = 4000

/**
 * TVs with Google Cast built in (Android TV, Google TV, Chromecast). Nothing has to be installed there: the player of the TV takes the
 * video from the phone (Relay.kt), so the phone has to stay in the Wi-Fi. Spoken directly, without the services of Google Play.
 * @param tell events for the page, as in Cast.kt: "castTvs" while searching, "cast" with the state of the TV, null when it is gone
 * @param ask the page for a piece of the video
 */
class GoogleCast(private val context: Context, private val tell: (String, Any) -> Unit, private val ask: (Int, String) -> Unit) {
    private class Tv(val name: String, val address: InetAddress, val port: Int)

    private class Session(val tv: Tv, val socket: Socket, val relay: Relay) {
        val ready = CountDownLatch(1)
        @Volatile var isOpen = true
        /** The player on the TV: where its messages go, and its id for "stop" */
        @Volatile var player = ""
        var playerId = ""
        var requests = 0

        var video = ""
        /** The number that the TV gave this video, and the one before. A late message about that one is of no use */
        var media = -1
        var oldMedia = -1
        var loadRequest = -1
        @Volatile var state = "LOADING"
        @Volatile var stateSince = 0L
        var position = 0.0
        var duration = 0.0
        var volume = -1
    }

    private val tvs = ConcurrentHashMap<String, Tv>()
    private val commands = Executors.newSingleThreadExecutor()
    @Volatile private var session: Session? = null
    val isConnected get() = session != null

    // #region TVs

    fun knows(id: String) = tvs.containsKey(id)

    /** Takes five seconds, the page hears of each TV at once */
    fun find() {
        tvs.clear()
        // The emulator is in no Wi-Fi: tests/offline/google-tv.mjs on its computer
        // Only while it runs: the one of LG has the same address
        if (BuildConfig.DEBUG && runCatching { Socket().use { it.connect(InetSocketAddress("10.0.2.2", 8009), 500) } }.isSuccess) tvs["test"] = Tv("Test TV", InetAddress.getByName("10.0.2.2"), 8009)
        tellTvs()
        val manager = context.getSystemService(NsdManager::class.java)
        val found = LinkedBlockingQueue<NsdServiceInfo>()
        val search = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(service: NsdServiceInfo) { found += service }
            override fun onServiceLost(service: NsdServiceInfo) = Unit
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onStartDiscoveryFailed(type: String, code: Int) = Unit
            override fun onStopDiscoveryFailed(type: String, code: Int) = Unit
        }
        val end = System.nanoTime() + 5_000_000_000
        manager.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, search)
        try {
            while (true) {
                val service = found.poll(end - System.nanoTime(), TimeUnit.NANOSECONDS) ?: break
                resolve(manager, service)?.let(::add)
            }
        } finally {
            runCatching { manager.stopServiceDiscovery(search) }
        }
    }

    /** One at a time: older Androids refuse a second question */
    private fun resolve(manager: NsdManager, service: NsdServiceInfo): NsdServiceInfo? {
        val answer = LinkedBlockingQueue<Result<NsdServiceInfo>>()
        @Suppress("DEPRECATION")
        manager.resolveService(service, object : NsdManager.ResolveListener {
            override fun onServiceResolved(info: NsdServiceInfo) { answer += Result.success(info) }
            override fun onResolveFailed(info: NsdServiceInfo, code: Int) { answer += Result.failure(IOException("$code")) }
        })
        return answer.poll(3, TimeUnit.SECONDS)?.getOrNull()
    }

    private fun add(info: NsdServiceInfo) {
        @Suppress("DEPRECATION")
        val address = info.host ?: return
        fun text(name: String) = info.attributes[name]?.let { String(it) }.orEmpty()
        // Bit 0: it has a screen. Speakers have none
        if ((text("ca").toIntOrNull() ?: 1) and 1 == 0) return
        tvs[text("id").ifEmpty { info.serviceName }] = Tv(text("fn").ifEmpty { info.serviceName }, address, info.port)
        tellTvs()
    }

    private fun tellTvs() = tell("castTvs", JSONArray(tvs.entries.sortedBy { it.value.name }.map { JSONObject().put("id", it.key).put("name", it.value.name).put("host", it.value.address.hostAddress) }))

    // #endregion
    // #region The TV that plays

    /** Blocks until the player is open on the TV. @return its name */
    fun connectTo(id: String): String {
        stop()
        val tv = tvs[id] ?: throw IOException("Unknown TV")
        val s = Session(tv, open(tv), Relay(ask))
        session = s
        thread(name = "google-cast") { listen(s) }
        try {
            send(s, DEVICE, "tp.connection", JSONObject().put("type", "CONNECT"))
            send(s, DEVICE, "receiver", JSONObject().put("type", "LAUNCH").put("appId", PLAYER), numbered = true)
            if (!s.ready.await(20, TimeUnit.SECONDS) || !s.isOpen) throw IOException("The TV does not answer")
        } catch (e: IOException) {
            end(s)
            throw e
        }
        thread(name = "google-cast-ping") {
            var second = 0
            while (s.isOpen) {
                if (second++ % 5 == 0) runCatching { send(s, DEVICE, "tp.heartbeat", JSONObject().put("type", "PING")) }
                if (hasLeft(s)) leave(s)
                Thread.sleep(1000)
            }
        }
        return tv.name
    }

    /** A TV has a certificate that it signed itself, so there is nothing to check. It hears only which video plays */
    private fun open(tv: Tv): Socket {
        @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
        val trust = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, type: String?) = Unit
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, type: String?) = Unit
            override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
        }
        val target = InetSocketAddress(tv.address, tv.port)
        // A VPN can forbid the way round it. Then the connection goes where the VPN lets it
        val plain = runCatching { wifiOf(context)!!.socketFactory.createSocket().apply { connect(target, 4000) } }
            .getOrElse { Socket().apply { connect(target, 4000) } }
        return runCatching {
            val factory = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), SecureRandom()) }.socketFactory
            (factory.createSocket(plain, tv.address.hostAddress, tv.port, true) as SSLSocket).apply { soTimeout = 20_000; startHandshake() }
        }.getOrElse { plain.close(); throw it }
    }

    /** @param media of the page: video, path, position, duration, title, artist, picture */
    fun load(media: JSONObject) {
        val s = session ?: return
        synchronized(s) {
            s.video = media.getString("video")
            if (s.media >= 0) s.oldMedia = s.media
            s.media = -1
            s.state = "LOADING"
            s.position = media.optDouble("position", 0.0)
            s.duration = media.optDouble("duration", 0.0)
        }
        tellState(s)
        val host = s.socket.localAddress.hostAddress.orEmpty().substringBefore('%').let { if (':' in it) "[$it]" else it }
        command(s, s.player, "media", JSONObject().put("type", "LOAD").put("autoplay", true).put("currentTime", s.position).put("media", JSONObject()
            .put("contentId", s.relay.address(host, media.getString("path")))
            .put("contentType", "application/dash+xml").put("streamType", "BUFFERED").put("duration", s.duration)
            .put("metadata", JSONObject().put("metadataType", 0).put("title", media.optString("title")).put("subtitle", media.optString("artist"))
                .put("images", JSONArray().put(JSONObject().put("url", media.optString("picture")))))))
    }

    /** The same names as in Cast.kt: play, pause, seekTo (newTime), setVolume (volume) */
    fun command(name: String, values: JSONObject) {
        val s = session ?: return
        if (name == "setVolume") {
            command(s, DEVICE, "receiver", JSONObject().put("type", "SET_VOLUME").put("volume", JSONObject().put("level", values.getDouble("volume") / 100)))
            return
        }
        if (s.media < 0) return
        val message = JSONObject().put("mediaSessionId", s.media)
        when (name) {
            "play" -> message.put("type", "PLAY")
            "pause" -> message.put("type", "PAUSE")
            "seekTo" -> message.put("type", "SEEK").put("currentTime", values.getDouble("newTime"))
            else -> return
        }
        command(s, s.player, "media", message)
    }

    private fun command(s: Session, to: String, space: String, message: JSONObject) = commands.execute {
        runCatching { send(s, to, space, message, numbered = true) }.onFailure { lose(s) }
    }

    fun answer(message: JSONObject) { session?.relay?.answer(message) }

    fun stop() {
        val s = session ?: return
        session = null
        commands.execute {
            runCatching { send(s, DEVICE, "receiver", JSONObject().put("type", "STOP").put("sessionId", s.playerId), numbered = true) }
            end(s)
        }
    }

    private fun end(s: Session) {
        s.isOpen = false
        if (session === s) session = null
        s.ready.countDown()
        s.relay.close()
        runCatching { s.socket.close() }
    }

    /**
     * "Back" or "Home" on the remote of the TV closes the picture and nobody hears of it (Shield, 2026-12-30): the player stays, says
     * "BUFFERING" from then on and asks for nothing. One that really waits has a question open.
     * shortcut: not seen when the video was paused before. Then only "play" on the phone shows it
     */
    private fun hasLeft(s: Session) = s.state == "BUFFERING" && (System.nanoTime() - s.stateSince) / 1_000_000 > LEFT && s.relay.quiet > LEFT

    private fun leave(s: Session) {
        runCatching { send(s, DEVICE, "receiver", JSONObject().put("type", "STOP").put("sessionId", s.playerId), numbered = true) }
        lose(s)
    }

    /** The TV went away by itself */
    private fun lose(s: Session) {
        if (!s.isOpen) return
        val wasPlaying = session === s && s.ready.count == 0L
        end(s)
        if (wasPlaying) tell("cast", JSONObject.NULL)
    }

    /** @param event "ended" or "failed" */
    private fun tellState(s: Session, event: String? = null) = synchronized(s) {
        if (session === s) tell("cast", JSONObject()
            .put("tv", s.tv.name).put("video", s.video).put("playing", s.state == "PLAYING").put("loading", s.state == "LOADING" || s.state == "BUFFERING")
            .put("position", s.position).put("duration", s.duration).put("volume", s.volume).put("event", event ?: JSONObject.NULL))
    }

    private fun send(s: Session, to: String, space: String, message: JSONObject, numbered: Boolean = false) = synchronized(s.socket) {
        if (numbered) {
            message.put("requestId", ++s.requests)
            if (message.getString("type") == "LOAD") s.loadRequest = s.requests
        }
        CastMessage(ME, to, SPACE + space, message.toString()).write(s.socket.getOutputStream())
    }

    private fun listen(s: Session) {
        val input = DataInputStream(s.socket.getInputStream().buffered())
        // It answers each "ping", so 20 seconds of silence mean that it is gone
        runCatching { while (s.isOpen) hear(s, CastMessage.read(input)) }
        lose(s)
    }

    private fun hear(s: Session, message: CastMessage) {
        val data = runCatching { JSONObject(message.text) }.getOrNull() ?: return
        when (data.optString("type")) {
            "PING" -> send(s, message.from, "tp.heartbeat", JSONObject().put("type", "PONG"))
            "CLOSE" -> if (message.from == s.player) lose(s)
            "LAUNCH_ERROR" -> lose(s)
            "RECEIVER_STATUS" -> hearDevice(s, data.getJSONObject("status"))
            "MEDIA_STATUS" -> data.optJSONArray("status")?.optJSONObject(0)?.let { hearPlayer(s, it) }
            "LOAD_FAILED" -> if (data.optInt("requestId") == s.loadRequest) fail(s)
        }
    }

    private fun hearDevice(s: Session, status: JSONObject) {
        status.optJSONObject("volume")?.let { if (it.has("level")) s.volume = Math.round(it.getDouble("level") * 100).toInt() }
        val apps = status.optJSONArray("applications") ?: JSONArray()
        val player = (0 until apps.length()).map(apps::getJSONObject).find { it.optString("appId") == PLAYER }
        if (player == null) {
            // Somebody opened another app on the TV
            if (s.ready.count == 0L) lose(s)
            return
        }
        if (s.player != player.getString("transportId")) {
            s.player = player.getString("transportId")
            s.playerId = player.getString("sessionId")
            send(s, s.player, "tp.connection", JSONObject().put("type", "CONNECT"))
            s.ready.countDown()
        }
        tellState(s)
    }

    private fun hearPlayer(s: Session, status: JSONObject) {
        val media = status.optInt("mediaSessionId", -1)
        val state = status.optString("playerState")
        synchronized(s) {
            if (media == s.oldMedia || s.video.isEmpty()) return
            if (state == "IDLE" && media != s.media) return
            s.media = media
            s.position = status.optDouble("currentTime", s.position)
            status.optJSONObject("media")?.optDouble("duration", 0.0)?.takeIf { it > 0 }?.let { s.duration = it }
            if (s.state != state) s.stateSince = System.nanoTime()
            s.state = state
        }
        when {
            state != "IDLE" -> tellState(s)
            status.optString("idleReason") == "FINISHED" -> { s.position = s.duration; tellState(s, "ended") }
            status.optString("idleReason") == "ERROR" -> fail(s)
        }
    }

    private fun fail(s: Session) {
        s.state = "IDLE"
        tellState(s, "failed")
    }

    // #endregion
}
