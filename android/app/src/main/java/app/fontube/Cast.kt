package app.fontube

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** The Wi-Fi (or cable) itself, also while a VPN is on */
fun wifiOf(context: Context): Network? = context.getSystemService(ConnectivityManager::class.java).let { manager ->
    @Suppress("DEPRECATION")
    manager.allNetworks.find { network ->
        manager.getNetworkCapabilities(network)?.run { !hasTransport(NetworkCapabilities.TRANSPORT_VPN) && (hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) } == true
    }
}

/**
 * The phone as the remote of a TV, the way the YouTube app does it: the TV loads the video from YouTube itself.
 * A TV is found on the Wi-Fi (DIAL) or by the code on its screen. Both lead to its "lounge", a channel of YouTube that
 * carries the commands of the phone and the answers of the TV.
 * @param tell events for the page: "tvs" while searching, "cast" with the state of the TV, null when it is gone
 */
class Cast(private val context: Context, private val tell: (String, Any) -> Unit) {
    private class Tv(val id: String, val name: String, @Volatile var screenId: String?, @Volatile var apps: String? = null) {
        var token = ""
        var tokenEnd = 0L
    }

    private class Session(val tv: Tv) {
        val ready = CountDownLatch(1)
        @Volatile var isOpen = true
        @Volatile var sid = ""
        @Volatile var gsession = ""
        @Volatile var lastEvent = 0
        @Volatile var listening: HttpURLConnection? = null
        var request = 0
        var commands = 0

        var video = ""
        var wanted = ""
        var wantedUntil = 0L
        var state = 3
        var position = 0.0
        var duration = 0.0
        var volume = -1
    }

    private val saved = context.getSharedPreferences("cast", Context.MODE_PRIVATE)
    private val me = saved.getString("me", null) ?: UUID.randomUUID().toString().also { saved.edit().putString("me", it).apply() }
    private val tvs = ConcurrentHashMap<String, Tv>()
    private val commands = Executors.newSingleThreadExecutor()
    @Volatile private var session: Session? = null
    /** Android takes the network from an app in the background that plays nothing: the TV is not gone then */
    @Volatile var isShown = true

    init {
        val list = JSONArray(saved.getString("tvs", "[]"))
        for (i in 0 until list.length()) list.getJSONObject(i).let { tvs[it.getString("id")] = Tv(it.getString("id"), it.getString("name"), it.getString("screen")) }
    }

    // #region TVs

    /** Takes four seconds, the page hears of each TV at once */
    fun find() {
        tvs.values.forEach { it.apps = null }
        tellTvs()
        val seen = HashSet<String>()
        val text = "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: urn:dial-multiscreen-org:service:dial:1\r\n\r\n".toByteArray()
        val question = DatagramPacket(text, text.size, InetAddress.getByName("239.255.255.250"), 1900)
        // A VPN can forbid the way round it. Then the question goes where the VPN lets it
        val sockets = listOfNotNull(wifi()?.let { wifi -> DatagramSocket().takeIf { runCatching { wifi.bindSocket(it) }.isSuccess } }, DatagramSocket())
        try {
            sockets.forEach { it.soTimeout = 250 }
            val end = System.nanoTime() + 4_000_000_000
            var next = 0L
            while (System.nanoTime() < end) {
                if (System.nanoTime() > next) {
                    sockets.forEach { runCatching { it.send(question) } }
                    next = System.nanoTime() + 1_000_000_000
                }
                for (socket in sockets) {
                    val packet = DatagramPacket(ByteArray(2048), 2048)
                    try { socket.receive(packet) } catch (_: IOException) { continue }
                    val address = Regex("(?im)^location:\\s*(\\S+)").find(String(packet.data, 0, packet.length))?.groupValues?.get(1) ?: continue
                    // Only the device that answered may be asked
                    if (URI(address).host == packet.address.hostAddress && seen.add(address)) thread { runCatching { describe(address) } }
                }
            }
        } finally {
            sockets.forEach { it.close() }
        }
    }

    private fun describe(address: String) {
        val answer = lan("GET", address)
        val apps = answer.headers["application-url"] ?: return
        if (lan("GET", "${apps.trimEnd('/')}/YouTube").status != 200) return

        val id = tag(answer.body, "UDN") ?: address
        val name = tag(answer.body, "friendlyName") ?: "TV"
        tvs[id] = Tv(id, name, tvs[id]?.screenId, "${apps.trimEnd('/')}/YouTube")
        tellTvs()
    }

    private fun tag(xml: String, name: String) = Regex("<$name>(.*?)</$name>", RegexOption.DOT_MATCHES_ALL).find(xml)?.groupValues?.get(1)?.trim()
        ?.replace("&lt;", "<")?.replace("&gt;", ">")?.replace("&quot;", "\"")?.replace("&apos;", "'")?.replace("&amp;", "&")?.ifEmpty { null }

    private fun tellTvs() = tell("tvs", JSONArray(tvs.values.sortedBy { it.name }.map { JSONObject().put("id", it.id).put("name", it.name).put("near", it.apps != null) }))

    /** @return the id of the TV that shows this code in its settings */
    fun link(code: String): String {
        val screen = screenOf(code) ?: throw IOException("No TV with this code")
        val known = tvs.values.find { it.screenId == screen.getString("screenId") }
        val tv = known ?: Tv(screen.getString("screenId"), screen.optString("name").ifEmpty { "TV" }, screen.getString("screenId"))
        takeToken(tv, screen)
        tvs[tv.id] = tv
        save()
        return tv.id
    }

    private fun save() = saved.edit().putString("tvs", JSONArray(tvs.values.filter { it.screenId != null }.map {
        JSONObject().put("id", it.id).put("name", it.name).put("screen", it.screenId)
    }).toString()).apply()

    private fun wifi() = wifiOf(context)

    private class LanAnswer(val status: Int, val headers: Map<String, String>, val body: String)

    /** TVs speak plain HTTP, which the app forbids for everything else: so this goes over a socket */
    private fun lan(method: String, address: String, body: String = ""): LanAnswer {
        val uri = URI(address)
        val target = InetSocketAddress(uri.host, if (uri.port > 0) uri.port else 80)
        val socket = runCatching { wifi()!!.socketFactory.createSocket().apply { connect(target, 3000) } }.getOrElse { Socket().apply { connect(target, 3000) } }
        socket.use {
            it.soTimeout = 5000
            val data = body.toByteArray()
            it.getOutputStream().write(("$method ${uri.rawPath.ifEmpty { "/" }} HTTP/1.1\r\nHost: ${uri.host}:${target.port}\r\nConnection: close\r\n" +
                (if (method == "POST") "Content-Type: text/plain; charset=utf-8\r\nContent-Length: ${data.size}\r\n" else "") + "\r\n").toByteArray() + data)
            val input = it.getInputStream()
            val bytes = java.io.ByteArrayOutputStream()
            // Some TVs keep the connection open: the length says where the answer ends
            fun parts() = bytes.toString("UTF-8").split("\r\n\r\n", limit = 2)
            fun headers() = parts()[0].lines().drop(1).associate { line -> line.substringBefore(':').trim().lowercase() to line.substringAfter(':').trim() }
            val buffer = ByteArray(4096)
            try {
                while (bytes.size() < 200_000) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    bytes.write(buffer, 0, count)
                    val length = if (parts().size == 2) headers()["content-length"]?.toIntOrNull() else null
                    if (length != null && parts()[1].toByteArray().size >= length) break
                }
            } catch (e: SocketTimeoutException) {
                if (parts().size < 2) throw e
            }
            return LanAnswer(parts()[0].split(' ').getOrNull(1)?.toIntOrNull() ?: 0, headers(), parts().getOrElse(1) { "" })
        }
    }

    // #endregion
    // #region The TV that plays

    /** Blocks until the TV is there. @return its name */
    fun connectTo(id: String): String {
        stop()
        val tv = tvs[id] ?: throw IOException("Unknown TV")
        if (tv.apps != null) openApp(tv) else renewToken(tv)

        val s = Session(tv)
        connect(s)
        session = s
        thread(name = "cast") { listen(s) }
        // A TV without an open app has nobody in its lounge
        if (!s.ready.await(20, TimeUnit.SECONDS) || !s.isOpen) {
            end(s)
            throw IOException("The TV does not answer")
        }
        save()
        return tv.name
    }

    fun play(video: String, position: Double) {
        val s = session ?: return
        synchronized(s) {
            s.video = video
            s.wanted = video
            s.wantedUntil = System.nanoTime() + 15_000_000_000
            s.state = 3
            s.position = position
            s.duration = 0.0
        }
        tellState(s)
        command("setPlaylist", mapOf(
            "videoId" to video, "videoIds" to video, "currentTime" to position.toInt().toString(), "currentIndex" to "0", "listId" to "",
            "audioOnly" to "false", "params" to "", "playerParams" to "", "prioritizeMobileSenderPlaybackStateOnConnection" to "true"
        ))
    }

    /** play, pause, seekTo (newTime), setVolume (volume) */
    fun command(name: String, values: Map<String, String> = emptyMap()) {
        val s = session ?: return
        commands.execute { runCatching { post(s, name, values) }.onFailure { if (s.isOpen) lose(s) } }
    }

    fun stop() {
        val s = session ?: return
        end(s)
        commands.execute {
            runCatching {
                send(s, mapOf("count" to "1", "ofs" to "${s.commands++}", "req0__sc" to "stopVideo"))
                send(s, mapOf("count" to "0"), "&TYPE=terminate")
            }
        }
    }

    private fun end(s: Session) {
        s.isOpen = false
        if (session === s) session = null
        // The connection waits in a read, and closing it may wait for that read
        s.listening?.let { thread { it.disconnect() } }
    }

    /** The TV went away by itself */
    private fun lose(s: Session) {
        if (!s.isOpen) return
        end(s)
        tell("cast", JSONObject.NULL)
    }

    private fun tellState(s: Session) = synchronized(s) {
        if (s.isOpen) tell("cast", JSONObject()
            .put("tv", s.tv.name).put("video", s.video).put("playing", s.state == 1).put("loading", s.state == 3)
            .put("position", s.position).put("duration", s.duration).put("volume", s.volume))
    }

    private fun hear(s: Session, name: String, data: JSONObject) {
        when (name) {
            "loungeStatus" -> {
                val devices = JSONArray(data.optString("devices", "[]"))
                val hasTv = (0 until devices.length()).any { devices.getJSONObject(it).optString("type") == "LOUNGE_SCREEN" }
                if (hasTv) s.ready.countDown() else if (s.ready.count == 0L) lose(s)
            }
            "loungeScreenConnected" -> s.ready.countDown()
            "loungeScreenDisconnected" -> if (s.ready.count == 0L) lose(s)
            "nowPlaying", "onStateChange" -> {
                synchronized(s) {
                    val video = data.optString("videoId")
                    val isWaiting = s.wanted.isNotEmpty() && System.nanoTime() < s.wantedUntil
                    // What the TV played before is on its way for a moment
                    if (isWaiting && video != s.wanted) return
                    if (video == s.wanted) s.wanted = ""
                    if (video.isNotEmpty()) s.video = video
                    if (data.has("state")) s.state = data.optInt("state", 3)
                    if (data.has("currentTime")) s.position = data.optDouble("currentTime", 0.0)
                    if (data.has("duration")) s.duration = data.optDouble("duration", 0.0)
                }
                tellState(s)
            }
            "onVolumeChanged" -> {
                synchronized(s) { s.volume = data.optInt("volume", -1) }
                tellState(s)
            }
        }
    }

    // #endregion
    // #region The lounge

    /** The TV opens its app and brings the code of the phone to YouTube, which then knows both */
    private fun openApp(tv: Tv) {
        val code = UUID.randomUUID().toString()
        val status = lan("POST", tv.apps!!, "pairingCode=$code&theme=cl").status
        if (status !in 200..299) throw IOException("The TV answered $status")
        repeat(25) {
            screenOf(code)?.let { screen ->
                tv.screenId = screen.getString("screenId")
                return takeToken(tv, screen)
            }
            Thread.sleep(800)
        }
        throw IOException("The TV does not answer")
    }

    private fun screenOf(code: String): JSONObject? {
        val answer = request("pairing/get_screen", mapOf("pairing_code" to code))
        return if (answer.first == 200) JSONObject(answer.second).optJSONObject("screen") else null
    }

    private fun takeToken(tv: Tv, screen: JSONObject) {
        tv.token = screen.getString("loungeToken")
        tv.tokenEnd = screen.optLong("expiration", System.currentTimeMillis() + 3_600_000)
    }

    private fun renewToken(tv: Tv) {
        val (status, text) = request("pairing/get_lounge_token_batch", mapOf("screen_ids" to tv.screenId!!))
        if (status != 200) throw IOException("YouTube answered $status")
        takeToken(tv, JSONObject(text).getJSONArray("screens").getJSONObject(0))
    }

    private fun connect(s: Session) {
        if (s.tv.tokenEnd < System.currentTimeMillis() + 60_000) renewToken(s.tv)
        s.request = (10_000..90_000).random()
        s.commands = 0
        s.lastEvent = 0
        val (status, text) = request("bc/bind?RID=${s.request}&VER=8&CVER=1&auth_failure_option=send_error", mapOf(
            "app" to "android-phone-13.14.55", "mdx-version" to "3", "name" to "FonTube", "id" to me, "device" to "REMOTE_CONTROL",
            "capabilities" to "que,dsdtr,atp", "pairing_type" to "cast", "ui" to "false", "theme" to "cl", "loungeIdToken" to s.tv.token
        ))
        if (status != 200) throw IOException("YouTube answered $status")
        text.lineSequence().fold("") { buffer, line -> take(s, buffer, line) }
        if (s.sid.isEmpty()) throw IOException("No session")
    }

    /** The answers are JSON arrays, each after a line with its length. @return what is still not a whole array */
    private fun take(s: Session, buffer: String, line: String): String {
        if (line.isEmpty() || line.all(Char::isDigit)) return ""
        val text = buffer + line
        val events = try { JSONArray(text) } catch (_: JSONException) { return text }
        for (i in 0 until events.length()) {
            val event = events.getJSONArray(i)
            s.lastEvent = event.getInt(0)
            val content = event.getJSONArray(1)
            when (val name = content.getString(0)) {
                "c" -> s.sid = content.getString(1)
                "S" -> s.gsession = content.getString(1)
                else -> runCatching { hear(s, name, content.optJSONObject(1) ?: JSONObject()) }
            }
        }
        return ""
    }

    private fun listen(s: Session) {
        var failures = 0
        while (s.isOpen) {
            val sid = s.sid
            try {
                val c = open("bc/bind?RID=rpc&CI=0&TYPE=xmlhttp&AID=${s.lastEvent}&${ids(s)}")
                c.readTimeout = 100_000
                s.listening = c
                val status = c.responseCode
                if (status == 200) {
                    c.inputStream.bufferedReader().useLines { lines ->
                        var buffer = ""
                        for (line in lines) {
                            if (!s.isOpen) return
                            buffer = take(s, buffer, line)
                            failures = 0
                        }
                    }
                } else {
                    c.disconnect()
                    if (status in listOf(400, 401, 403, 404, 410) && failures < 3) reconnect(s, sid, status)
                    throw IOException("YouTube answered $status")
                }
            } catch (_: SocketTimeoutException) {
                // Nothing was said for a while
            } catch (_: Exception) {
                if (!s.isOpen) return
                failures = if (isShown) failures + 1 else 1
                if (failures > 5) return lose(s)
                Thread.sleep(if (isShown) 1000L * failures else 3000)
            }
        }
    }

    /** Two threads can find out at once that the session is over */
    private fun reconnect(s: Session, sid: String, status: Int) = synchronized(s.tv) {
        if (s.sid != sid) return@synchronized
        if (status in 401..403) s.tv.tokenEnd = 0
        connect(s)
    }

    private fun post(s: Session, name: String, values: Map<String, String>) {
        repeat(2) { attempt ->
            val sid = s.sid
            val status = send(s, mapOf("count" to "1", "ofs" to "${s.commands++}", "req0__sc" to name) + values.mapKeys { "req0_${it.key}" })
            if (status == 200) return
            if (attempt == 1) throw IOException("YouTube answered $status")
            reconnect(s, sid, status)
        }
    }

    private fun send(s: Session, body: Map<String, String>, more: String = "") = request("bc/bind?RID=${++s.request}&${ids(s)}$more", body).first

    private fun ids(s: Session) = "VER=8&CVER=1&SID=${encode(s.sid)}&gsessionid=${encode(s.gsession)}&loungeIdToken=${encode(s.tv.token)}"

    private fun open(path: String) = URL("https://www.youtube.com/api/lounge/$path").let { url ->
        (HardNetwork.wayTo(url)?.let(url::openConnection) ?: url.openConnection()) as HttpURLConnection
    }.apply {
        connectTimeout = 10_000
        readTimeout = 15_000
        useCaches = false
        // Packed answers would come late: the packer waits for more
        setRequestProperty("Accept-Encoding", "identity")
    }

    private fun request(path: String, body: Map<String, String>): Pair<Int, String> {
        val c = open(path)
        try {
            c.requestMethod = "POST"
            c.doOutput = true
            c.outputStream.use { it.write(body.entries.joinToString("&") { (key, value) -> "$key=${encode(value)}" }.toByteArray()) }
            val status = c.responseCode
            return status to ((if (status >= 400) c.errorStream else c.inputStream)?.bufferedReader()?.use { it.readText() } ?: "")
        } finally {
            c.disconnect()
        }
    }

    private fun encode(text: String) = URLEncoder.encode(text, "UTF-8")

    // #endregion
}
