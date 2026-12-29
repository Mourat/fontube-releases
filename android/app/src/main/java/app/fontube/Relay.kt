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
    private class Request(val method: String, val path: String)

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
            try { serve(request, socket) } finally { lastUse = System.nanoTime(); open.decrementAndGet() }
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
        while (true) if ((line(input) ?: return null).isEmpty()) break
        return if (first.size == 3) Request(first[0], first[1].substringBefore('?')) else null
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
