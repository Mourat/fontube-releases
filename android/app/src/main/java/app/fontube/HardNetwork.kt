package app.fontube

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.telephony.TelephonyManager
import android.util.Log
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.URL
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocket

/**
 * The mode for networks that disturb the connections to YouTube, off by default. The connections to YouTube, and only these, go
 * through ByeDPI. Which of its options help depends on the provider: they are tried one after the other, and the ones that work are
 * kept for this network. The sets of options come from the repository of the releases, so they can change without a new version.
 */
object HardNetwork {
    /** GitHub itself answers at both */
    private val LISTS = listOf(
        "https://raw.githubusercontent.com/Mourat/fontube-releases/main/network-sets.json",
        "https://api.github.com/repos/Mourat/fontube-releases/contents/network-sets.json"
    )
    private val YOUTUBE_HOSTS = listOf("youtube.com", "youtu.be", "googlevideo.com", "ytimg.com", "ggpht.com", "googleusercontent.com",
        "youtubei.googleapis.com", "jnn-pa.googleapis.com")
    /** Letters of ByeDPI that name no file and no address of its own */
    private val OPTION = Regex("""-(?:[SFY]|[sdoqfrtnQAaMmOeRTL][\w.:,+*?#-]*)|[\w.:,+*?#][\w.:,+*?#-]*""")
    private const val AT_ONCE = 6

    /** What the list on GitHub holds */
    private class Sets(text: String) {
        private val json = JSONObject(text)
        val dns = strings("dns").filter { it.startsWith("https://") }
        val sets = strings("sets").map { it.replace("{sni}", json.getString("name")) }.filter { set -> set.split(' ').all(OPTION::matches) }
        init { require(sets.isNotEmpty()) }
        private fun strings(name: String) = json.getJSONArray(name).let { List(it.length(), it::getString) }
    }

    private lateinit var context: Context
    private val kept by lazy { context.getSharedPreferences("network", Context.MODE_PRIVATE) }
    private val connectivity by lazy { context.getSystemService(ConnectivityManager::class.java) }
    private val work = Executors.newSingleThreadExecutor()
    private val tests = Executors.newCachedThreadPool()

    private var proxy: NetworkProxy? = null
    @Volatile private var names = Names(emptyList())
    /** Done when it is known which options work here */
    @Volatile private var engine = CompletableFuture<Engine>()
    /** The network of the current options */
    @Volatile private var network: String? = null
    private val failures = AtomicInteger()
    @Volatile private var lastTuning = 0L
    private var offered = false

    /** For the page: `on`, `state` ("tuning", "ready", "failed", "noList" or none), `done` and `total` sets, and `offer` */
    var tell: (JSONObject) -> Unit = {}
    @Volatile private var state = JSONObject()

    private var isOn
        get() = kept.getBoolean("on", false)
        set(on) = kept.edit().putBoolean("on", on).apply()

    /** Checks of a debug build: `adb shell setprop debug.fontube.net 10.0.2.2:8443` leads all of YouTube there. Without it such a build does not leave the phone. */
    private val testTarget by lazy {
        if (!BuildConfig.DEBUG) null else ProcessBuilder("getprop", "debug.fontube.net").start().inputStream.bufferedReader().readText().trim().takeIf { it.isNotEmpty() }
            ?.let { InetSocketAddress(it.substringBefore(':'), it.substringAfter(':').toInt()) }
    }

    fun begin(context: Context) {
        if (this::context.isInitialized) return
        this.context = context.applicationContext
        if (isOn) start()
    }

    fun switch(on: Boolean) {
        if (on == isOn) return
        isOn = on
        if (on) start() else stop()
    }

    fun show() = tell(JSONObject(state.toString()).put("on", isOn).put("possible", WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)))

    /** The way for a request that does not come from a page */
    fun wayTo(url: URL): Proxy? = proxy?.takeIf { isYouTube(url.host) }?.let { Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", it.port)) }

    private fun isYouTube(host: String) = YOUTUBE_HOSTS.any { host == it || host.endsWith(".$it") }

    private fun setState(name: String, done: Int = 0, total: Int = 0) {
        state = JSONObject().put("state", name).put("done", done).put("total", total)
        show()
    }

    // #region On and off

    private val watcher = object : ConnectivityManager.NetworkCallback() {
        override fun onLinkPropertiesChanged(changed: Network, properties: LinkProperties) {
            val now = nameOf(changed, properties)
            if (now != network) work.execute { enter(now) }
        }
    }

    /** Good enough to know a network again, without the permission to see the name of the Wi-Fi */
    private fun nameOf(network: Network, properties: LinkProperties): String {
        val now = connectivity.getNetworkCapabilities(network)
        return when {
            now?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true -> "vpn"
            now?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true -> "mobile ${context.getSystemService(TelephonyManager::class.java).networkOperator}"
            else -> "wifi ${properties.routes.firstOrNull { it.isDefaultRoute && it.gateway?.isAnyLocalAddress == false }?.gateway?.hostAddress} ${properties.domains}"
        }
    }

    private fun start() {
        val started = NetworkProxy(::open, ::onEnd)
        proxy = started
        setState("")
        if (WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
            ProxyController.getInstance().setProxyOverride(ProxyConfig.Builder().addProxyRule("http://127.0.0.1:${started.port}").build(), context.mainExecutorOrHandler()) { }
        }
        connectivity.registerDefaultNetworkCallback(watcher)
    }

    private fun stop() {
        connectivity.unregisterNetworkCallback(watcher)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) ProxyController.getInstance().clearProxyOverride({ it.run() }) { }
        proxy?.close()
        proxy = null
        work.execute {
            engine.getNow(null)?.stop()
            engine = CompletableFuture()
            network = null
            setState("")
        }
    }

    /** The executor of the main thread is there only since Android 9 */
    private fun Context.mainExecutorOrHandler() = android.os.Handler(mainLooper).let { handler -> java.util.concurrent.Executor { handler.post(it) } }

    private fun enter(now: String) {
        if (!isOn) return
        network = now
        failures.set(0)
        val known = kept.getString("set $now", null)
        if (known == null) return tune(null)
        // The list may be gone or old, the options that worked here are tried first
        names = Names(runCatching { sets(TimeUnit.DAYS.toMillis(1)).dns }.getOrDefault(emptyList()))
        use(Engine(context, known))
        setState("ready")
    }

    private fun use(next: Engine) {
        val before = engine.getNow(null)
        if (before == null) engine.complete(next) else engine = CompletableFuture.completedFuture(next)
        before?.stop()
    }

    // #endregion
    // #region Connections

    private fun open(host: String): Socket {
        if (!isYouTube(host)) return Socket().apply { tcpNoDelay = true; connect(testTarget ?: InetSocketAddress(host, 443), 10_000) }
        return open(engine.get(25, TimeUnit.SECONDS), host)
    }

    private fun open(engine: Engine, host: String): Socket {
        if (BuildConfig.DEBUG) return engine.connect(testTarget ?: throw IOException("A debug build without debug.fontube.net"))
        var last: IOException? = null
        for (address in names.find(host, engine::around).take(2)) {
            try { return engine.connect(InetSocketAddress(address, 443)) } catch (error: IOException) { last = error }
        }
        throw last ?: IOException("No address of $host")
    }

    /** Providers change their filters: when nothing comes any more, the options are looked for again */
    private fun onEnd(host: String, answered: Boolean) {
        if (!isYouTube(host)) return
        if (answered) return failures.set(0)
        if (failures.incrementAndGet() < 3 || state.optString("state") !in listOf("ready", "failed") || System.currentTimeMillis() - lastTuning < TimeUnit.MINUTES.toMillis(10)) return
        // Whether Android calls the network a good one says nothing: it asks Google, which may be out of reach too
        if (connectivity.activeNetwork == null) return
        lastTuning = System.currentTimeMillis()
        work.execute { tune(engine.getNow(null)?.set) }
    }

    // #endregion
    // #region Which options work

    fun tuneAgain() = work.execute { if (isOn && network != null) tune(engine.getNow(null)?.set) }

    /** @param old options that do not help any more, they get their turn at the end */
    private fun tune(old: String?) {
        lastTuning = System.currentTimeMillis()
        setState("tuning")
        val list = try { sets(TimeUnit.HOURS.toMillis(1)) } catch (error: Exception) {
            Log.w("FonTube", "No list of the options", error)
            return setState("noList")
        }
        names = Names(list.dns)
        // Without options first: perhaps only the names are not known here
        val all = (listOf("") + list.sets).distinct().let { sets -> if (old == null) sets else sets - old + old }
        setState("tuning", 0, all.size)

        var best: Pair<Engine, Int>? = null
        var done = 0
        for (some in all.chunked(AT_ONCE)) {
            if (!isOn) return
            val tried = some.map { set -> CompletableFuture.supplyAsync({ attempt(set) }, tests) }.map { it.join() }
            val good = tried.filter { it.second > 0 }.maxByOrNull { it.second }
            tried.filter { it !== good }.forEach { it.first.stop() }
            done += some.size
            setState("tuning", done, all.size)
            if (good != null) {
                best = good
                break
            }
        }
        failures.set(0)
        if (best == null) {
            // Perhaps the whole network was down for a while
            if (old == null) use(Engine(context, ""))
            return setState("failed")
        }
        use(best.first)
        network?.let { kept.edit().putString("set $it", best.first.set).apply() }
        setState("ready")
    }

    /** @return how good the options are, 0 when a server does not answer. A second look, because a filter may let the first connection pass */
    private fun attempt(set: String): Pair<Engine, Int> {
        val engine = Engine(context, set)
        val start = System.nanoTime()
        val works = List(2) { listOf("www.youtube.com", "i.ytimg.com", "redirector.googlevideo.com") }.all { hosts ->
            hosts.map { host -> CompletableFuture.supplyAsync({ runCatching { greet(engine, host) }.isSuccess }, tests) }.map { it.join() }.all { it }
        }
        return engine to if (works) (Int.MAX_VALUE - (System.nanoTime() - start) / 1_000_000).toInt() else 0
    }

    // shortcut: the greeting of Android's own TLS, a page greets with a longer one. When that one does not pass, onEnd() looks for other options
    private fun greet(engine: Engine, host: String) = open(engine, host).use { plain ->
        plain.soTimeout = 4000
        val socket = HttpsURLConnection.getDefaultSSLSocketFactory().createSocket(plain, host, 443, true) as SSLSocket
        socket.startHandshake()
        if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, socket.session)) throw IOException("Another server answers")
        socket.outputStream.write("GET /generate_204 HTTP/1.1\r\nHost: $host\r\nConnection: close\r\n\r\n".toByteArray())
        if (socket.inputStream.read() < 0) throw IOException("No answer")
    }

    private fun sets(maxAge: Long): Sets {
        val old = kept.getString("list", null)
        if (old != null && System.currentTimeMillis() - kept.getLong("listTime", 0) < maxAge) return Sets(old)
        for (address in LISTS) {
            val text = runCatching {
                Net.fetch("GET", address, mapOf("Accept" to "application/vnd.github.raw+json"), null).also { check(it.status == 200) { "Answer ${it.status}" } }.body.decodeToString()
            }.onFailure { Log.w("FonTube", "No list from $address", it) }.getOrNull() ?: continue
            val list = runCatching { Sets(text) }.getOrNull() ?: continue
            kept.edit().putString("list", text).putLong("listTime", System.currentTimeMillis()).apply()
            return list
        }
        return Sets(old ?: throw IOException("GitHub does not answer"))
    }

    // #endregion

    /** YouTube did not answer the page. If it is only YouTube, the page may offer this mode, once for each start of the app */
    fun lookWhy() = work.execute {
        if (isOn || offered) return@execute
        if (runCatching { Net.fetch("GET", "https://www.youtube.com/generate_204", emptyMap(), null, 5000) }.isSuccess) return@execute
        if (runCatching { sets(0) }.isFailure) return@execute
        offered = true
        tell(JSONObject().put("on", false).put("offer", true))
    }
}
