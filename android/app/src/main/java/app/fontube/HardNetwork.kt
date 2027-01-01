package app.fontube

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.telephony.TelephonyManager
import android.util.Log
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import java.io.IOException
import java.net.InetAddress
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
 * kept for this network, for the site, the pictures and the videos apart. The sets of options are in the app, and a newer
 * list comes from the repository of the releases, so they can change without a new version.
 */
object HardNetwork {
    /** GitHub itself answers at the first two */
    private val LISTS = listOf(
        "https://raw.githubusercontent.com/Mourat/fontube-releases/main/network-sets.json",
        "https://api.github.com/repos/Mourat/fontube-releases/contents/network-sets.json",
        "https://cdn.jsdelivr.net/gh/Mourat/fontube-releases@main/network-sets.json"
    )

    /** @param tests the servers that have to answer */
    private enum class Part(val hosts: List<String>, val tests: List<String>) {
        SITE(listOf("youtube.com", "youtu.be", "youtubei.googleapis.com", "jnn-pa.googleapis.com"), listOf("www.youtube.com")),
        PICTURES(listOf("ytimg.com", "ggpht.com", "googleusercontent.com"), listOf("i.ytimg.com", "yt3.ggpht.com")),
        VIDEOS(listOf("googlevideo.com"), listOf("redirector.googlevideo.com", "manifest.googlevideo.com"));
        companion object { fun of(host: String) = values().find { part -> part.hosts.any { host == it || host.endsWith(".$it") } } }
    }
    /** Letters of ByeDPI that name no file and no address of its own */
    private val OPTION = Regex("""-(?:[SFY]|[sdoqfrtnQAaMmOeRTL][\w.:,+*?#-]*)|[\w.:,+*?#][\w.:,+*?#-]*""")
    private const val AT_ONCE = 6
    private const val QUESTIONS = 30

    /** network-sets.json */
    private class Sets(text: String) {
        private val json = JSONObject(text)
        val version = json.optInt("version")
        val dns = strings("dns").filter { it.startsWith("https://") }
        val sets = strings("sets").map { it.replace("{sni}", json.getString("name")) }.filter { set -> set.split(' ').all(OPTION::matches) }
        init { require(sets.isNotEmpty()) }
        private fun strings(name: String) = json.getJSONArray(name).let { List(it.length(), it::getString) }
    }

    private lateinit var context: Context
    private val kept by lazy { context.getSharedPreferences("network", Context.MODE_PRIVATE) }
    private val connectivity by lazy { context.getSystemService(ConnectivityManager::class.java) }
    private val work = Executors.newSingleThreadExecutor()
    private val pool = Executors.newCachedThreadPool()

    private var proxy: NetworkProxy? = null
    @Volatile private var names = Names(emptyList())
    /** Done when it is known which options work here */
    @Volatile private var engines = CompletableFuture<Map<Part, Engine>>()
    /** The network of the current options */
    @Volatile private var network: String? = null
    private val failures = AtomicInteger()
    /** The last connections, for the report */
    private val ends = mutableListOf<String>()
    @Volatile private var lastTuning = 0L
    private var offered = false

    /** For the page: `on`, `state` ("tuning", "ready", "partly", "failed" or none), `done` and `total` sets, and `offer` */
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
    fun wayTo(url: URL): Proxy? = proxy?.takeIf { Part.of(url.host) != null }?.let { Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", it.port)) }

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
            engines.getNow(null)?.values?.forEach { it.stop() }
            engines = CompletableFuture()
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
        val known = kept.getString("sets $now", null)?.let(::JSONObject)
        if (known == null) return tune(null)
        names = Names(sets().dns)
        val all = Part.values().map { known.getString(it.name) }.distinct().associateWith { Engine(context, it) }
        use(Part.values().associateWith { all.getValue(known.getString(it.name)) })
        setState("ready")
    }

    private fun use(next: Map<Part, Engine>) {
        val before = engines.getNow(null)
        if (before == null) engines.complete(next) else engines = CompletableFuture.completedFuture(next)
        before?.values?.filter { it !in next.values }?.forEach { it.stop() }
    }

    // #endregion
    // #region Connections

    private fun open(host: String): Socket {
        val part = Part.of(host) ?: return Socket().apply { tcpNoDelay = true; connect(testTarget ?: InetSocketAddress(host, 443), 10_000) }
        return open(engines.get(25, TimeUnit.SECONDS).getValue(part), host)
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
    private fun onEnd(host: String, received: Long, seconds: Long) {
        if (Part.of(host) == null) return
        synchronized(ends) {
            ends.add("$host ${received / 1000} KB in $seconds s")
            if (ends.size > 40) ends.removeAt(0)
        }
        if (received > 0) return failures.set(0)
        if (failures.incrementAndGet() < 3 || state.optString("state") !in listOf("ready", "partly", "failed") || System.currentTimeMillis() - lastTuning < TimeUnit.MINUTES.toMillis(10)) return
        // Whether Android calls the network a good one says nothing: it asks Google, which may be out of reach too
        if (connectivity.activeNetwork == null) return
        lastTuning = System.currentTimeMillis()
        work.execute { tune(engines.getNow(null)) }
    }

    // #endregion
    // #region Which options work

    fun tuneAgain() = work.execute { if (isOn && network != null) tune(engines.getNow(null)) }

    /** @param old options that do not help any more, they get their turn at the end */
    private fun tune(old: Map<Part, Engine>?) {
        lastTuning = System.currentTimeMillis()
        setState("tuning")
        // GitHub may be out of reach too, so nothing waits for it
        pool.execute { loadSets() }
        val list = sets()
        names = Names(list.dns)
        val before = old?.values?.map { it.set }.orEmpty().toSet()
        // Without options first: perhaps only the names are not known here
        val all = (listOf("") + list.sets).distinct().let { sets -> sets - before + sets.filter { it in before } }
        setState("tuning", 0, all.size)

        // A filter may treat the site, the pictures and the videos in different ways, so each of them gets the options that suit it
        val found = mutableMapOf<Part, Engine>()
        /** What happened, and the numbers of the sets with which it did */
        val tests = mutableMapOf<String, MutableList<Int>>()
        for ((number, some) in all.chunked(AT_ONCE).withIndex()) {
            if (!isOn) return
            val open = Part.values().filter { it !in found }
            val tried = some.map { set -> CompletableFuture.supplyAsync({ Attempt(Engine(context, set), open) }, pool) }.map { it.join() }
            for (part in open) tried.filter { part in it.times }.minByOrNull { it.times.getValue(part) }?.let { found[part] = it.engine }
            tried.filter { it.engine !in found.values }.forEach { it.engine.stop() }
            tried.forEach { tests.getOrPut(it.text) { mutableListOf() }.add(list.sets.indexOf(it.engine.set) + 1) }
            setState("tuning", minOf((number + 1) * AT_ONCE, all.size), all.size)
            if (found.size == Part.values().size) break
        }
        failures.set(0)
        kept.edit().putString("tests", (tests.map { (text, numbers) -> "${numbers.joinToString(",")}: $text" } + found.map { (part, engine) -> "$part: ${engine.set.ifEmpty { "no options" }}" }).joinToString("\n")).apply()
        // Perhaps the whole network was down for a while
        if (found.isNotEmpty() || old == null) use(Part.values().associateWith { found[it] ?: old?.get(it) ?: Engine(context, "") })
        if (found.size < Part.values().size && sets().version > list.version) return tune(engines.getNow(null))
        if (found.isEmpty()) return setState("failed")
        if (found.size < Part.values().size) return setState("partly")
        network?.let { kept.edit().putString("sets $it", JSONObject(found.map { (part, engine) -> part.name to engine.set }.toMap()).toString()).apply() }
        setState("ready")
    }

    /** One set of options, tried with the servers of some parts */
    private class Attempt(val engine: Engine, parts: List<Part>) {
        /** In milliseconds, only the parts whose servers answer */
        val times = mutableMapOf<Part, Long>()
        /** For the report */
        val text: String

        init {
            val results = parts.map { part ->
                part to CompletableFuture.supplyAsync({
                    val start = System.nanoTime()
                    // A second look, because a filter may let the first connection pass
                    val problem = part.tests.firstNotNullOfOrNull { greet(engine, it, 1, false) ?: greet(engine, it, QUESTIONS, true) }
                    problem to (System.nanoTime() - start) / 1_000_000
                }, pool)
            }.map { (part, result) -> part to result.join() }
            for ((part, result) in results) if (result.first == null) times[part] = result.second
            text = results.joinToString { (part, result) -> "$part ${result.first ?: "ok ${result.second} ms"}" }
        }
    }

    /**
     * @param questions a filter may also stop a connection after about 25 packets, so the second look goes on for longer
     * @param isLong the page greets with more than one packet, unlike Android: names that nobody knows fill the greeting up
     * @return what went wrong
     */
    private fun greet(engine: Engine, host: String, questions: Int, isLong: Boolean): String? {
        var stage = "connection"
        return try {
            open(engine, host).use { plain ->
                plain.soTimeout = 4000
                stage = "greeting"
                val socket = HttpsURLConnection.getDefaultSSLSocketFactory().createSocket(plain, host, 443, true) as SSLSocket
                if (isLong && Build.VERSION.SDK_INT >= 29) {
                    socket.sslParameters = socket.sslParameters.apply { applicationProtocols = arrayOf("http/1.1") + List(6) { "$it".repeat(200) } }
                }
                socket.startHandshake()
                if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, socket.session)) throw IOException("another server")
                val answers = socket.inputStream.bufferedReader(Charsets.ISO_8859_1)
                repeat(questions) { number ->
                    stage = "answer ${number + 1}"
                    socket.outputStream.write("HEAD /generate_204 HTTP/1.1\r\nHost: $host\r\n\r\n".toByteArray())
                    val lines = generateSequence { answers.readLine() ?: throw IOException("the end") }.takeWhile { it.isNotEmpty() }.toList()
                    if (lines.any { it.equals("connection: close", true) }) return null
                }
                null
            }
        } catch (error: Exception) {
            "$stage ${if (error.javaClass == IOException::class.java) error.message else error.javaClass.simpleName}"
        }
    }

    /** The newer one of the list in the app and the last one from GitHub */
    private fun sets() = listOfNotNull(Sets(BuildConfig.NETWORK_SETS), kept.getString("list", null)?.let { runCatching { Sets(it) }.getOrNull() }).maxByOrNull { it.version }!!

    /** @return whether GitHub answers */
    private fun loadSets(): Boolean {
        for (address in LISTS) {
            val text = runCatching {
                Net.fetch("GET", address, mapOf("Accept" to "application/vnd.github.raw+json"), null).also { check(it.status == 200) { "Answer ${it.status}" } }.body.decodeToString().also(::Sets)
            }.onFailure { Log.w("FonTube", "No list from $address", it) }.getOrNull() ?: continue
            kept.edit().putString("list", text).putLong("listTime", System.currentTimeMillis()).apply()
            return true
        }
        return false
    }

    // #endregion

    /** What a user can send to us when the mode does not help. It names no address and no account. */
    fun report(then: (String) -> Unit) = pool.execute {
        val own = Part.values().flatMap { it.tests }.map { host ->
            CompletableFuture.supplyAsync({
                val usual = runCatching { InetAddress.getAllByName(host).size }.getOrDefault(0)
                "$host: $usual addresses, encrypted ${names.askDirectly(host)?.size ?: 0}"
            }, pool)
        }.joinToString("\n") { it.join() }
        val operator = context.getSystemService(TelephonyManager::class.java).networkOperatorName
        then("""
            |FonTube ${BuildConfig.VERSION_NAME}, Android ${Build.VERSION.RELEASE}, ${Build.MANUFACTURER} ${Build.MODEL}
            |${network?.substringBefore(' ')}, mobile operator: $operator, on: $isOn, state: ${state.optString("state")}
            |List: ${sets().version}, from GitHub: ${if (kept.contains("list")) "${(System.currentTimeMillis() - kept.getLong("listTime", 0)) / 3_600_000} h ago" else "never"}
            |
            |$own
            |
            |${kept.getString("tests", "No tests yet")}
            |
            |${synchronized(ends) { ends.joinToString("\n") }}
        """.trimMargin())
    }

    /** YouTube did not answer the page. If it is only YouTube, the page may offer this mode, once for each start of the app */
    fun lookWhy() = work.execute {
        if (isOn || offered) return@execute
        if (runCatching { Net.fetch("GET", "https://www.youtube.com/generate_204", emptyMap(), null, 5000) }.isSuccess) return@execute
        if (!loadSets()) return@execute
        offered = true
        tell(JSONObject().put("on", false).put("offer", true))
    }
}
