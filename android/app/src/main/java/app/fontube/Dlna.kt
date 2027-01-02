package app.fontube

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.concurrent.thread

private const val PLAYER = "urn:schemas-upnp-org:service:AVTransport:1"
private const val SOUND = "urn:schemas-upnp-org:service:RenderingControl:1"
/** What a TV of this kind may do with the file: jump by bytes, and take it as fast as it plays */
const val FILE_FEATURES = "DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000"
/** Seconds: a TV that has not begun by then cannot play it */
private const val PATIENCE = 45
/** Seconds: one that stops this near the end has played everything */
private const val NEAR_END = 10

/**
 * TVs of LG and Samsung, with nothing installed there: their own player for films from the home network (DLNA). It takes one file with
 * picture and sound from the phone (Relay.kt), and tells its state only when it is asked.
 * shortcut: other makers have the same player, but nobody has tried them. Take them in when somebody can
 * @param tell events for the page, as in GoogleCast.kt: "lanTvs" while searching, "cast" with the state of the TV, null when it is gone
 * @param ask the page for a piece of the video
 */
class Dlna(context: Context, private val tell: (String, Any) -> Unit, private val ask: (Int, String) -> Unit) {
    private class Tv(val name: String, val host: String, val player: String, val sound: String?)

    private class Session(val tv: Tv, val relay: Relay, val phone: String) {
        @Volatile var isOpen = true
        /** Nothing is on the TV: it ended, failed, or nothing was sent yet */
        var isIdle = true
        var hasPlayed = false
        var waited = 0
        var silent = 0
        var video = ""
        var state = "LOADING"
        /** Place in the video where the file begins. The TV counts from there */
        var start = 0.0
        var position = 0.0
        var duration = 0.0
        var volume = -1
    }

    private val lan = Lan(context)
    private val tvs = ConcurrentHashMap<String, Tv>()
    /** One question at a time: the order of stop, file and play matters */
    private val commands = Executors.newSingleThreadExecutor()
    @Volatile private var session: Session? = null
    val isConnected get() = session != null

    fun knows(id: String) = tvs.containsKey(id)

    /** Takes four seconds, the page hears of each TV at once */
    fun find() {
        tvs.clear()
        tellTvs()
        // The emulator is in no Wi-Fi: tests/offline/dlna-tv.mjs on its computer
        if (BuildConfig.DEBUG) thread { runCatching { describe("http://10.0.2.2:8010/tv.xml") } }
        lan.find("urn:schemas-upnp-org:device:MediaRenderer:1", ::describe)
    }

    private fun describe(address: String) {
        val answer = lan.ask("GET", address)
        val maker = tagOf(answer.body, "manufacturer").orEmpty()
        if (!Regex("\\bLG\\b|Samsung", RegexOption.IGNORE_CASE).containsMatchIn(maker)) return
        val base = URI(tagOf(answer.body, "URLBase") ?: address)
        val services = Regex("<service>(.*?)</service>", RegexOption.DOT_MATCHES_ALL).findAll(answer.body).map { it.groupValues[1] }.toList()
        // Only the TV itself may be asked, whatever its description says
        fun place(service: String) = services.find { tagOf(it, "serviceType") == service }?.let { tagOf(it, "controlURL") }
            ?.let { base.resolve(it) }?.takeIf { it.host == URI(address).host }?.toString()
        val player = place(PLAYER) ?: return
        tvs[tagOf(answer.body, "UDN") ?: address] = Tv(tagOf(answer.body, "friendlyName") ?: maker, URI(address).host, player, place(SOUND))
        tellTvs()
    }

    private fun tellTvs() = tell("lanTvs", JSONArray(tvs.entries.sortedBy { it.value.name }.map {
        JSONObject().put("id", it.key).put("name", it.value.name).put("host", it.value.host)
    }))

    /** Blocks until the TV has answered. @return its name */
    fun connectTo(id: String): String {
        stop()
        val tv = tvs[id] ?: throw IOException("Unknown TV")
        val s = Session(tv, Relay(ask), act(tv.player, PLAYER, "GetTransportInfo").phone)
        s.volume = readVolume(tv)
        session = s
        thread(name = "dlna") {
            while (s.isOpen) {
                Thread.sleep(1000)
                // Not while a command runs: what the TV says in between is of no use
                runCatching { commands.submit { look(s) }.get() }
            }
        }
        return tv.name
    }

    /** @param media of the page: video, path, start (of the file), position, duration, title */
    fun load(media: JSONObject) {
        val s = session ?: return
        commands.execute {
            s.video = media.getString("video")
            s.state = "LOADING"
            s.start = media.optDouble("start", 0.0)
            s.position = s.start
            s.duration = media.optDouble("duration", 0.0)
            s.isIdle = false
            s.hasPlayed = false
            s.waited = 0
            tellState(s)
            val address = s.relay.address(if (':' in s.phone) "[${s.phone.substringBefore('%')}]" else s.phone, media.getString("path"))
            val about = "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\" " +
                "xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\"><item id=\"0\" parentID=\"-1\" restricted=\"1\">" +
                "<dc:title>${escape(media.optString("title"))}</dc:title><upnp:class>object.item.videoItem</upnp:class>" +
                "<res protocolInfo=\"http-get:*:video/mp4:$FILE_FEATURES\" duration=\"${time(s.duration - s.start)}\">${escape(address)}</res></item></DIDL-Lite>"
            // Nothing may have played before
            runCatching { act(s.tv.player, PLAYER, "Stop") }
            runCatching {
                act(s.tv.player, PLAYER, "SetAVTransportURI", "<CurrentURI>${escape(address)}</CurrentURI><CurrentURIMetaData>${escape(about)}</CurrentURIMetaData>")
                act(s.tv.player, PLAYER, "Play", "<Speed>1</Speed>")
            }.onFailure { finish(s, "failed") }
        }
    }

    /** play, pause, setVolume (volume). For another place the page sends another file */
    fun command(name: String, values: JSONObject) {
        val s = session ?: return
        commands.execute {
            runCatching {
                when (name) {
                    "play" -> if (!s.isIdle) act(s.tv.player, PLAYER, "Play", "<Speed>1</Speed>")
                    "pause" -> if (!s.isIdle) act(s.tv.player, PLAYER, "Pause")
                    "setVolume" -> s.tv.sound?.let {
                        s.volume = values.getDouble("volume").toInt()
                        act(it, SOUND, "SetVolume", "<Channel>Master</Channel><DesiredVolume>${s.volume}</DesiredVolume>")
                    }
                }
            }
        }
    }

    fun answer(message: JSONObject) { session?.relay?.answer(message) }

    fun stop() {
        val s = session ?: return
        end(s)
        // The TV stops with the file anyway, when this does not reach it
        commands.execute { if (!s.isIdle) runCatching { act(s.tv.player, PLAYER, "Stop") } }
    }

    private fun end(s: Session) {
        s.isOpen = false
        if (session === s) session = null
        s.relay.close()
    }

    /** The TV went away by itself, or somebody stopped it with its remote */
    private fun lose(s: Session) {
        if (!s.isOpen) return
        end(s)
        tell("cast", JSONObject.NULL)
    }

    private fun finish(s: Session, event: String) {
        s.isIdle = true
        s.state = "IDLE"
        if (event == "ended") s.position = s.duration
        tellState(s, event)
    }

    /** Each second */
    private fun look(s: Session) {
        if (!s.isOpen) return
        val state = try {
            tagOf(act(s.tv.player, PLAYER, "GetTransportInfo").body, "CurrentTransportState").orEmpty().also { s.silent = 0 }
        } catch (_: IOException) {
            if (++s.silent >= 4) lose(s)
            return
        }
        if (s.isIdle) return
        s.waited++
        when (state) {
            "PLAYING", "PAUSED_PLAYBACK" -> {
                val place = runCatching { secondsOf(tagOf(act(s.tv.player, PLAYER, "GetPositionInfo").body, "RelTime")) }.getOrNull()
                if (place != null) s.position = (s.start + place).coerceAtMost(s.duration)
                // Some say that they play while they still load
                if (!s.hasPlayed && (place ?: 0) == 0 && state == "PLAYING" && s.waited < PATIENCE) { s.state = "LOADING" } else { s.hasPlayed = true; s.state = state }
                if (s.waited % 5 == 0) s.volume = readVolume(s.tv)
                tellState(s)
            }
            "STOPPED", "NO_MEDIA_PRESENT" -> when {
                s.hasPlayed && s.position >= s.duration - NEAR_END -> finish(s, "ended")
                s.hasPlayed -> lose(s)
                // It says so for a moment before it begins
                s.waited > 10 && s.relay.quiet > 5000 || s.waited > PATIENCE -> finish(s, "failed")
            }
            else -> if (s.waited > PATIENCE && !s.hasPlayed) finish(s, "failed") else { s.state = "LOADING"; tellState(s) }
        }
    }

    private fun readVolume(tv: Tv) = runCatching { tagOf(act(tv.sound!!, SOUND, "GetVolume", "<Channel>Master</Channel>").body, "CurrentVolume")!!.toInt() }.getOrDefault(-1)

    /** @param event "ended" or "failed" */
    private fun tellState(s: Session, event: String? = null) {
        if (session === s) tell("cast", JSONObject()
            .put("tv", s.tv.name).put("video", s.video).put("playing", s.state == "PLAYING").put("loading", s.state == "LOADING")
            .put("position", s.position).put("duration", s.duration).put("volume", s.volume).put("event", event ?: JSONObject.NULL))
    }

    /** @param values of the action, as XML */
    private fun act(address: String, service: String, action: String, values: String = ""): Lan.Answer {
        val body = "<?xml version=\"1.0\" encoding=\"utf-8\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">" +
            "<s:Body><u:$action xmlns:u=\"$service\"><InstanceID>0</InstanceID>$values</u:$action></s:Body></s:Envelope>"
        val answer = lan.ask("POST", address, body, mapOf("Content-Type" to "text/xml; charset=\"utf-8\"", "SOAPACTION" to "\"$service#$action\""))
        if (answer.status != 200) throw IOException("$action: the TV answered ${answer.status} ${tagOf(answer.body, "errorDescription").orEmpty()}")
        return answer
    }

    private fun escape(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun time(seconds: Double) = seconds.toInt().coerceAtLeast(0).let { "%d:%02d:%02d".format(java.util.Locale.ROOT, it / 3600, it / 60 % 60, it % 60) }

    /** @param text like 0:01:05 or 00:01:05.000. A TV that does not know it says NOT_IMPLEMENTED */
    private fun secondsOf(text: String?): Int? {
        val parts = text.orEmpty().split(':').map { it.toDoubleOrNull() }
        return if (parts.size == 3 && null !in parts) (parts[0]!! * 3600 + parts[1]!! * 60 + parts[2]!!).toInt() else null
    }
}
