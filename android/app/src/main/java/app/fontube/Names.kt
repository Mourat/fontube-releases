package app.fontube

import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.Proxy
import java.net.URL
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Finds the addresses of YouTube's servers with encrypted questions, for networks whose own DNS does not know them (RFC 8484). */
class Names(private val servers: List<String>) {
    private class Known(val addresses: List<InetAddress>) { val until = System.nanoTime() + TimeUnit.MINUTES.toNanos(5) }

    private val known = ConcurrentHashMap<String, Known>()

    /** @param around the way to a server that does not answer directly */
    fun find(host: String, around: (() -> Proxy?)?): List<InetAddress> {
        known[host]?.takeIf { it.until > System.nanoTime() }?.let { return it.addresses }
        val found = ask(host, Proxy.NO_PROXY) ?: around?.invoke()?.let { ask(host, it) } ?: return InetAddress.getAllByName(host).toList()
        known[host] = Known(found)
        return found
    }

    fun askDirectly(host: String) = ask(host, Proxy.NO_PROXY)

    private fun ask(host: String, way: Proxy): List<InetAddress>? = runCatching {
        POOL.invokeAny(servers.map { Callable { ask(it, host, way) } }, 5, TimeUnit.SECONDS)
    }.getOrNull()

    private fun ask(server: String, host: String, way: Proxy): List<InetAddress> {
        val c = URL("$server?dns=${Base64.encodeToString(question(host), Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)}").openConnection(way) as HttpURLConnection
        c.connectTimeout = 3000
        c.readTimeout = 3000
        c.setRequestProperty("Accept", "application/dns-message")
        try {
            if (c.responseCode != 200) throw IOException("Answer ${c.responseCode}")
            return addresses(c.inputStream.use { it.readBytes() }).ifEmpty { throw IOException("No address of $host") }
        } finally {
            c.disconnect()
        }
    }

    companion object {
        private val POOL = Executors.newCachedThreadPool()

        /** One question for the IPv4 addresses of a name */
        fun question(host: String): ByteArray = ByteArrayOutputStream().apply {
            write(byteArrayOf(0, 0, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0))
            host.split('.').forEach { write(it.length); write(it.toByteArray(Charsets.US_ASCII)) }
            write(byteArrayOf(0, 0, 1, 0, 1))
        }.toByteArray()

        fun addresses(answer: ByteArray): List<InetAddress> {
            var at = 12
            fun byte() = answer[at++].toInt() and 255
            fun number() = byte() shl 8 or byte()
            fun skipName() {
                while (true) {
                    val length = byte()
                    // Two bytes that point to a name before
                    if (length >= 192) { at++; return }
                    if (length == 0) return
                    at += length
                }
            }
            val questions = (answer[4].toInt() and 255 shl 8) or (answer[5].toInt() and 255)
            val answers = (answer[6].toInt() and 255 shl 8) or (answer[7].toInt() and 255)
            repeat(questions) { skipName(); at += 4 }
            return (0 until answers).mapNotNull {
                skipName()
                val type = number()
                at += 6
                val size = number()
                val start = at
                at += size
                if (type == 1 && size == 4) InetAddress.getByAddress(answer.copyOfRange(start, at)) else null
            }
        }
    }
}
