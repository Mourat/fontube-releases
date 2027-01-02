package app.fontube

import android.content.Context
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import kotlin.concurrent.thread

/** The devices in the Wi-Fi: who is there (SSDP), and plain HTTP with them */
class Lan(private val context: Context) {
    /** @param phone the address of the phone, as the device sees it */
    class Answer(val status: Int, val headers: Map<String, String>, val body: String, val phone: String)

    /** Wi-Fi Direct: a TV that is in no network, connected to the phone alone in the settings of Android. It is no "network" for Android */
    private fun direct() = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && it.name.startsWith("p2p") }
            .flatMap { wifi -> wifi.inetAddresses.toList().filterIsInstance<Inet4Address>().map { wifi to it } }
    }.getOrDefault(emptyList())

    /**
     * Takes four seconds
     * @param kind of the devices that shall answer
     * @param describe gets the address of the description of each one, in a thread of its own
     */
    fun find(kind: String, describe: (String) -> Unit) {
        val seen = HashSet<String>()
        val text = "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: $kind\r\n\r\n".toByteArray()
        val question = DatagramPacket(text, text.size, InetAddress.getByName("239.255.255.250"), 1900)
        // A VPN can forbid the way round it. Then the question goes where the VPN lets it
        val sockets = listOfNotNull(wifiOf(context)?.let { wifi -> DatagramSocket().takeIf { runCatching { wifi.bindSocket(it) }.isSuccess } }, DatagramSocket()) +
            direct().mapNotNull { (wifi, phone) -> runCatching { MulticastSocket(InetSocketAddress(phone, 0)).apply { networkInterface = wifi } }.getOrNull() }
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
                    if (runCatching { URI(address).host }.getOrNull() == packet.address.hostAddress && seen.add(address)) thread { runCatching { describe(address) } }
                }
            }
        } finally {
            sockets.forEach { it.close() }
        }
    }

    /** TVs speak plain HTTP, which the app forbids for everything else: so this goes over a socket */
    fun ask(method: String, address: String, body: String = "", headers: Map<String, String> = emptyMap()): Answer {
        val uri = URI(address)
        val target = InetSocketAddress(uri.host, if (uri.port > 0) uri.port else 80)
        val near = direct().map { it.second }.find { it.hostAddress!!.substringBeforeLast('.') == uri.host.substringBeforeLast('.') }
        val socket = if (near != null) Socket().apply { bind(InetSocketAddress(near, 0)); connect(target, 3000) } else runCatching { wifiOf(context)!!.socketFactory.createSocket().apply { connect(target, 3000) } }.getOrElse { Socket().apply { connect(target, 3000) } }
        socket.use {
            it.soTimeout = 5000
            val data = body.toByteArray()
            val all = (if (method == "POST") mapOf("Content-Type" to "text/plain; charset=utf-8", "Content-Length" to "${data.size}") else emptyMap()) + headers
            val path = uri.rawPath.ifEmpty { "/" } + (uri.rawQuery?.let { query -> "?$query" } ?: "")
            it.getOutputStream().write(("$method $path HTTP/1.1\r\nHost: ${uri.host}:${target.port}\r\nConnection: close\r\n" +
                all.entries.joinToString("") { (name, value) -> "$name: $value\r\n" } + "\r\n").toByteArray() + data)
            val input = it.getInputStream()
            val bytes = ByteArrayOutputStream()
            // Some TVs keep the connection open: the length says where the answer ends
            fun parts() = bytes.toString("UTF-8").split("\r\n\r\n", limit = 2)
            fun names() = parts()[0].lines().drop(1).associate { line -> line.substringBefore(':').trim().lowercase() to line.substringAfter(':').trim() }
            val buffer = ByteArray(4096)
            try {
                while (bytes.size() < 200_000) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    bytes.write(buffer, 0, count)
                    val length = if (parts().size == 2) names()["content-length"]?.toIntOrNull() else null
                    if (length != null && parts()[1].toByteArray().size >= length) break
                }
            } catch (e: SocketTimeoutException) {
                if (parts().size < 2) throw e
            }
            return Answer(parts()[0].split(' ').getOrNull(1)?.toIntOrNull() ?: 0, names(), parts().getOrElse(1) { "" }, it.localAddress.hostAddress.orEmpty())
        }
    }
}

/** @return the text of the first element with this name, whatever stands before its colon */
fun tagOf(xml: String, name: String) = Regex("<(?:\\w+:)?$name(?:\\s[^>]*)?>(.*?)</(?:\\w+:)?$name>", RegexOption.DOT_MATCHES_ALL).find(xml)?.groupValues?.get(1)?.trim()
    ?.replace("&lt;", "<")?.replace("&gt;", ">")?.replace("&quot;", "\"")?.replace("&apos;", "'")?.replace("&amp;", "&")?.ifEmpty { null }
