package app.fontube

import android.util.Base64
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.InputStream
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * A small web server in the Wi-Fi, from which a TV takes the video. YouTube gives the pieces only to the app, so each question of
 * the TV goes to the page (src/android/relay.js), and its answer goes to the TV.
 * @param ask the page for a piece: the number of the question and the path
 */
class Relay(private val ask: (Int, String) -> Unit) {
    private class Request(val method: String, val path: String, val range: String?)

    /** Nobody else in the Wi-Fi knows the address */
    private val key = ByteArray(16).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
    private val server = ServerSocket(0)
    private val sockets = ConcurrentHashMap.newKeySet<Socket>()
    private val waiting = ConcurrentHashMap<Int, CompletableFuture<JSONObject>>()
    private val lastId = AtomicInteger()
    private val open = AtomicInteger()
    @Volatile private var lastUse = System.nanoTime()

    /** How long the TV has not asked for anything, in milliseconds. 0 while it waits for a piece */
    val quiet get() = if (open.get() > 0) 0 else (System.nanoTime() - lastUse) / 1_000_000

    init {
        thread(name = "relay") {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                sockets += socket
                thread(name = "relay-tv") {
                    runCatching { socket.use(::serve) }
                    sockets -= socket
                }
            }
        }
    }

    /** @param host of the phone as the TV sees it */
    fun address(host: String, path: String) = "http://$host:${server.localPort}/$key/$path"

    /** @param message of the page: `status`, or `type` and `body` in Base64 */
    fun answer(message: JSONObject) { waiting.remove(message.getInt("answer"))?.complete(message) }

    fun close() {
        runCatching { server.close() }
        sockets.forEach { runCatching { it.close() } }
    }

    private fun serve(socket: Socket) {
        socket.soTimeout = 60_000
        socket.tcpNoDelay = true
        val input = BufferedInputStream(socket.getInputStream())
        while (true) {
            val request = read(input) ?: return
            open.incrementAndGet()
            try {
                if (request.path.endsWith(".mp4")) return serveFile(request, socket)
                serve(request, socket)
            } finally { lastUse = System.nanoTime(); open.decrementAndGet() }
        }
    }

    private fun serve(request: Request, socket: Socket) {
        val answer = when {
            request.method == "OPTIONS" -> JSONObject().put("status", 204)
            request.method !in listOf("GET", "HEAD") || !request.path.startsWith("/$key/") -> JSONObject().put("status", 404)
            else -> piece(request.path.removePrefix("/$key/"))
        }
        val body = if (answer.has("body")) Base64.decode(answer.getString("body"), Base64.NO_WRAP) else ByteArray(0)
        val status = answer.optInt("status", 200)
        socket.getOutputStream().run {
            write(("HTTP/1.1 $status ${if (status < 300) "OK" else "Error"}\r\nContent-Length: ${body.size}\r\n" +
                (if (answer.has("type")) "Content-Type: ${answer.getString("type")}\r\n" else "") +
                // The player of the TV is a web page of Google
                "Access-Control-Allow-Origin: *\r\nAccess-Control-Allow-Headers: *\r\nAccess-Control-Allow-Methods: GET, HEAD\r\n" +
                "Cache-Control: no-store\r\n\r\n").toByteArray())
            if (request.method != "HEAD") write(body)
            flush()
        }
    }

    /**
     * A file that is nowhere as a whole. The page names its start and the exact size of each part behind it, and gives the parts one by one:
     * the TV takes them about as fast as it plays
     */
    private fun serveFile(request: Request, socket: Socket) {
        val path = request.path.removePrefix("/$key/")
        val output = socket.getOutputStream()
        val file = if (request.path.startsWith("/$key/") && request.method in listOf("GET", "HEAD")) piece(path) else JSONObject().put("status", 404)
        if (!file.has("parts")) return output.write("HTTP/1.1 ${file.optInt("status", 404)} Error\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())

        val head = Base64.decode(file.getString("body"), Base64.NO_WRAP)
        val sizes = file.getJSONArray("parts").let { list -> LongArray(list.length(), list::getLong) }
        val size = head.size + sizes.sum()
        val wanted = Regex("bytes=(\\d+)-(\\d*)").find(request.range.orEmpty())?.groupValues
        val from = wanted?.get(1)?.toLongOrNull() ?: 0L
        val last = minOf(wanted?.get(2)?.toLongOrNull() ?: size, size - 1)
        val status = when {
            from > last -> "416 Range Not Satisfiable"
            wanted == null -> "200 OK"
            else -> "206 Partial Content"
        }
        output.write(("HTTP/1.1 $status\r\nContent-Type: video/mp4\r\nContent-Length: ${(last - from + 1).coerceAtLeast(0)}\r\nAccept-Ranges: bytes\r\n" +
            (if (wanted != null) "Content-Range: bytes ${if (from > last) "*" else "$from-$last"}/$size\r\n" else "") +
            "transferMode.dlna.org: Streaming\r\ncontentFeatures.dlna.org: $FILE_FEATURES\r\nConnection: close\r\n\r\n").toByteArray())
        if (request.method == "HEAD") return

        var start = 0L
        for (number in -1 until sizes.size) {
            val end = start + if (number < 0) head.size.toLong() else sizes[number]
            if (start > last) break
            if (end > from) {
                val data = if (number < 0) head else Base64.decode(piece("$path/$number").optString("body"), Base64.NO_WRAP)
                // A wrong size would move everything behind it. So the TV rather loses the connection, and asks again
                if (data.size.toLong() != end - start) return
                val first = (from - start).coerceAtLeast(0).toInt()
                output.write(data, first, (minOf(last + 1, end) - start).toInt() - first)
            }
            start = end
        }
    }

    private fun piece(path: String): JSONObject {
        val id = lastId.incrementAndGet()
        val answer = CompletableFuture<JSONObject>()
        waiting[id] = answer
        ask(id, path)
        // YouTube lets the first piece wait as long as its advertising would take
        return runCatching { answer.get(40, TimeUnit.SECONDS) }.getOrElse {
            waiting.remove(id)
            JSONObject().put("status", 503)
        }
    }

    /** @return null at the end of the connection */
    private fun read(input: InputStream): Request? {
        val first = line(input)?.split(' ') ?: return null
        var range: String? = null
        while (true) {
            val line = line(input) ?: return null
            if (line.isEmpty()) break
            if (line.startsWith("range:", ignoreCase = true)) range = line.substringAfter(':').trim()
        }
        return if (first.size == 3) Request(first[0], first[1].substringBefore('?'), range) else null
    }

    private fun line(input: InputStream): String? {
        val text = StringBuilder()
        while (text.length < 8192) {
            when (val byte = input.read()) {
                -1 -> return null
                '\n'.code -> return text.toString().trimEnd('\r')
                else -> text.append(byte.toChar())
            }
        }
        return null
    }
}
