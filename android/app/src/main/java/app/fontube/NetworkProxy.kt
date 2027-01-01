package app.fontube

import android.content.Context
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors

private const val PATIENCE = 10_000
private val LOCAL = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))

/** ByeDPI with one set of options, for connections that start in an unusual way. Without options the way is the usual one. */
class Engine(context: Context, val set: String) {
    private val port = if (set.isEmpty()) 0 else ServerSocket(0, 1, LOCAL).use { it.localPort }
    private val command = listOf("${context.applicationInfo.nativeLibraryDir}/libciadpi.so", "-i", "127.0.0.1", "-p", "$port", "-U", "-N") + set.split(' ')
    private var process: Process? = null

    private val way: Proxy = if (set.isEmpty()) Proxy.NO_PROXY else Proxy(Proxy.Type.SOCKS, InetSocketAddress(LOCAL, port))

    /** @return null when this is the usual way */
    fun around(): Proxy? = if (set.isEmpty()) null else way.also { start() }

    fun connect(target: InetSocketAddress): Socket {
        if (set.isNotEmpty()) start()
        return Socket(way).apply {
            tcpNoDelay = true
            try { connect(target, 6000) } catch (error: IOException) { close(); throw error }
        }
    }

    /** Android may stop the program while the app is in the background */
    @Synchronized
    private fun start() {
        if (process?.isAlive == true) return
        val started = ProcessBuilder(command).redirectErrorStream(true).redirectOutput(File("/dev/null")).start()
        process = started
        repeat(40) {
            if (runCatching { Socket(LOCAL, port).close() }.isSuccess) return
            if (!started.isAlive) throw IOException("These options do not work: $set")
            Thread.sleep(50)
        }
        throw IOException("ByeDPI did not start")
    }

    @Synchronized
    fun stop() { process?.destroy() }
}

/**
 * The proxy inside of the phone through which the pages and [Net] go.
 * @param open the connection to a server
 * @param onEnd how many bytes the server sent and after how many seconds the connection ended
 */
class NetworkProxy(private val open: (String) -> Socket, private val onEnd: (String, Long, Long) -> Unit) {
    private val server = ServerSocket(0, 50, LOCAL)
    private val threads = Executors.newCachedThreadPool()

    val port get() = server.localPort

    init {
        threads.execute {
            while (!server.isClosed) {
                val client = runCatching { server.accept() }.getOrNull() ?: break
                threads.execute { client.use { runCatching { serve(it) } } }
            }
        }
    }

    fun close() = server.close()

    private fun serve(client: Socket) {
        client.tcpNoDelay = true
        val (method, target) = line(client.getInputStream()).split(' ')
        while (line(client.getInputStream()).isNotEmpty()) { /* The headers are of no use here */ }
        val host = target.substringBeforeLast(':')
        if (method != "CONNECT" || !target.endsWith(":443")) return client.getOutputStream().write("HTTP/1.1 403 Forbidden\r\n\r\n".toByteArray())

        val start = System.nanoTime()
        val upstream = try { open(host) } catch (error: Exception) {
            onEnd(host, 0, seconds(start))
            return client.getOutputStream().write("HTTP/1.1 503 No connection\r\n\r\n".toByteArray())
        }
        upstream.use {
            client.getOutputStream().write("HTTP/1.1 200 OK\r\n\r\n".toByteArray())
            var asked = false
            threads.execute {
                runCatching { copy(client, upstream) { _ -> asked = true } }
                upstream.close()
            }
            var received = 0L
            // A filter keeps silent instead of closing the connection
            upstream.soTimeout = PATIENCE
            runCatching { copy(upstream, client) { size ->
                if (received == 0L) upstream.soTimeout = 0
                received += size
            } }
            if (asked) onEnd(host, received, seconds(start))
        }
    }

    private fun seconds(start: Long) = (System.nanoTime() - start) / 1_000_000_000

    private fun copy(from: Socket, to: Socket, onPiece: (Int) -> Unit) {
        val buffer = ByteArray(65536)
        while (true) {
            val size = from.getInputStream().read(buffer)
            if (size < 0) return
            onPiece(size)
            to.getOutputStream().write(buffer, 0, size)
        }
    }

    private fun line(input: InputStream): String {
        val text = StringBuilder()
        while (text.length < 8192) {
            when (val byte = input.read()) {
                -1 -> break
                '\n'.code -> return text.toString().trimEnd('\r')
                else -> text.append(byte.toChar())
            }
        }
        throw IOException("Not a question to a proxy")
    }
}
