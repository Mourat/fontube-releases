package app.phonetube

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Base64
import android.webkit.WebResourceResponse
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream

/** The files of the saved videos and songs. The page decides what they are (src/android/offline.js), its list lies beside them. */
class Offline(context: Context, private val tell: (JSONObject) -> Unit) {
    companion object {
        const val ADDRESS = "${PAGES}offline/"
        private const val LIST = "list.json"
        private const val VIDEO = ".video.mp4"
        private val NAME = Regex("""[\w-]+\.[\w.]+""")

        /** Not in the backup of Android: a video is too large for it */
        private fun folder(context: Context) = File(context.noBackupFilesDir, "offline").apply { mkdirs() }

        fun file(context: Context, name: String): File {
            require(NAME.matches(name)) { "Not a name: $name" }
            return File(folder(context), name)
        }

        /** What the page has written last */
        fun list(context: Context) = file(context, LIST).takeIf(File::exists)?.let { JSONObject(it.readText()) }

        /** @param range the header of the request. The player asks for one piece after another */
        fun answer(context: Context, name: String, range: String?): WebResourceResponse {
            val file = runCatching { file(context, name) }.getOrNull()?.takeIf(File::exists)
                ?: return WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), ByteArrayInputStream(ByteArray(0)))
            val type = when (file.extension) { "jpg" -> "image/jpeg"; "mp3" -> "audio/mpeg"; else -> "video/mp4" }
            // Of a video only what was loaded, see Film.kt
            val (begin, last) = if (name.endsWith(VIDEO)) Film.video(file) else 0L to file.length()
            val size = last - begin
            val (from, to) = Regex("""bytes=(\d+)-(\d*)""").matchEntire(range ?: "")?.destructured
                ?: return WebResourceResponse(type, null, 200, "OK", mapOf("Accept-Ranges" to "bytes", "Content-Length" to "$size"),
                    Piece(FileInputStream(file).apply { channel.position(begin) }, size))
            val start = from.toLong()
            val end = minOf(to.toLongOrNull() ?: Long.MAX_VALUE, size - 1)
            if (start > end) return WebResourceResponse(type, null, 416, "Range Not Satisfiable", mapOf("Content-Range" to "bytes */$size"), ByteArrayInputStream(ByteArray(0)))
            return WebResourceResponse(type, null, 206, "Partial Content", mapOf(
                "Accept-Ranges" to "bytes", "Content-Range" to "bytes $start-$end/$size", "Content-Length" to "${end - start + 1}"
            ), Piece(FileInputStream(file).apply { channel.position(begin + start) }, end - start + 1, start))
        }
    }

    /**
     * The next bytes of a stream
     * @param start of the piece in the file. Some web views (149) want the whole file: they refuse a piece that begins behind what
     * is available, and skip to it themselves. Others (159) take the stream as it is. So it says that all is there, and is already at the place
     */
    private class Piece(private val source: InputStream, private var left: Long, private var start: Long = 0) : InputStream() {
        override fun read(): Int {
            start = 0
            return if (left <= 0) -1 else source.read().also { if (it >= 0) left-- }
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            start = 0
            if (left <= 0) return -1
            return source.read(buffer, offset, minOf(length.toLong(), left).toInt()).also { if (it > 0) left -= it }
        }
        override fun available() = minOf(start + left, Int.MAX_VALUE.toLong()).toInt()
        override fun skip(count: Long): Long {
            if (start == 0L) return super.skip(count)
            return minOf(count, start).also { start -= it }
        }
        override fun close() = source.close()
    }

    private val context = context.applicationContext
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private var network = JSONObject()

    private val watcher = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(changed: Network, now: NetworkCapabilities) =
            change(true, !now.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
        override fun onLost(lost: Network) = change(false, false)
    }

    private fun change(online: Boolean, metered: Boolean) {
        val now = JSONObject().put("online", online).put("metered", metered)
        if (now.toString() == network.toString()) return
        network = now
        tell(now)
    }

    init {
        connectivity.registerDefaultNetworkCallback(watcher)
        // Until 0.1.33 the files for other players were here
        File(this.context.cacheDir, "joined").deleteRecursively()
    }

    fun stop() = connectivity.unregisterNetworkCallback(watcher)

    /** The list, the sizes of the files, the videos that other players can open with all their tracks, and the network */
    fun read(): JSONObject {
        val sizes = JSONObject()
        folder(context).listFiles()?.filter { it.name != LIST }?.forEach { sizes.put(it.name, it.length()) }
        val films = sizes.keys().asSequence().filter { it.endsWith(VIDEO) }.map { it.removePrefix("video-").removeSuffix(VIDEO) }.filter { Dubbing.isReady(context, it) }
        val list = file(context, LIST)
        val now = connectivity.activeNetwork
        return JSONObject().put("list", if (list.exists()) list.readText() else JSONObject.NULL).put("sizes", sizes).put("films", JSONArray(films.toList()))
            .put("network", JSONObject().put("online", now != null).put("metered", now != null && connectivity.isActiveNetworkMetered))
    }

    /** The old list stays whole when the phone goes off in the middle */
    @Synchronized
    fun writeList(text: String) {
        val next = file(context, "$LIST.new")
        FileOutputStream(next).use { it.write(text.toByteArray()); it.fd.sync() }
        check(next.renameTo(file(context, LIST))) { "The list was not saved" }
        VideoFolder.tellOfChange(context)
    }

    fun append(name: String, data: String) {
        val file = file(context, name)
        if (name.endsWith(VIDEO) && !file.exists()) Film.start(file)
        FileOutputStream(file, true).use { it.write(Base64.decode(data, Base64.NO_WRAP)) }
    }

    /** A picture or the voice-over, small enough to load at once */
    fun load(name: String, url: String) {
        val answer = Net.fetch("GET", url, emptyMap(), null)
        check(answer.status == 200) { "Answer ${answer.status}" }
        file(context, name).writeBytes(answer.body)
    }

    fun remove(names: List<String>) {
        names.forEach { file(context, it).delete() }
    }
}
