package app.fontube

import android.annotation.SuppressLint
import android.app.Activity
import android.app.PictureInPictureParams
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Base64
import android.util.Rational
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.widget.FrameLayout
import android.window.OnBackInvokedDispatcher
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewCompat
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import kotlin.concurrent.thread

private const val LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"

/** The one screen: the pages of FonTube, and what they need from Android. The other side of the messages is src/android/bridge.js. */
class MainActivity : Activity() {
    private lateinit var root: FrameLayout
    private lateinit var page: PageView
    private lateinit var tokens: TokenMaker
    private lateinit var updater: Updater
    @Volatile private var tvVoice: TvVoice? = null
    private val requests = Executors.newFixedThreadPool(6)

    private var toPage: JavaScriptReplyProxy? = null
    private var fullscreen: Pair<View, WebChromeClient.CustomViewCallback>? = null
    private var insets = JSONObject()
    /** Where the scroll bar begins and ends, and the height of what stays under the header */
    private var barEnds = 0 to 0
    private var pinned = 0
    private var address: String? = null
    private var playing = false
    /** Also into the small window, unless it is switched off in the settings */
    private var canShrink = false
    private var shape = Rational(16, 9)
    private lateinit var turning: Turning
    private lateinit var cast: Cast
    private lateinit var googleCast: GoogleCast
    private lateinit var dlna: Dlna
    private lateinit var offline: Offline
    /** The search for TVs that waits for the answer to Android's question */
    private var search: Int? = null
    private val microphone = Microphone()
    /** The message that waits for the permission */
    private var hearing: Int? = null
    /** The page waits for a file from the user */
    private var choosing: ValueCallback<Array<Uri>>? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        CookieManager.getInstance().setAcceptCookie(false)
        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)
        HardNetwork.tell = { runOnUiThread { tell("hardNetwork", it) } }
        HardNetwork.begin(this)

        root = FrameLayout(this)
        page = PageView(this)
        tokens = TokenMaker(this)
        updater = Updater(this)
        turning = Turning(this)
        cast = Cast(this) { event, data -> runOnUiThread { tell(event, data) } }
        val tellPage = { event: String, data: Any -> runOnUiThread { tell(event, data) } }
        val askPage = { id: Int, path: String -> runOnUiThread { tell("piece", JSONObject().put("id", id).put("path", path)) } }
        googleCast = GoogleCast(this, tellPage, askPage)
        dlna = Dlna(this, tellPage, askPage)
        offline = Offline(this) { runOnUiThread { tell("network", it) } }
        root.addView(page)
        setContentView(root)

        if (Build.VERSION.SDK_INT >= 30) window.setDecorFitsSystemWindows(false)
        else @Suppress("DEPRECATION") {
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }
        root.setOnApplyWindowInsetsListener { _, all -> applyInsets(all); all }

        page.setBackgroundColor(getColor(R.color.background))
        page.webViewClient = object : PageClient(this) {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (request.url.toString().startsWith(PAGES)) return false
                if (request.isForMainFrame) openOutside(request.url)
                return true
            }
        }
        page.webChromeClient = Chrome()
        WebViewCompat.addWebMessageListener(page, "fontubeAndroid", setOf(YOUTUBE)) { _, message, _, isMainFrame, reply ->
            if (isMainFrame) {
                toPage = reply
                receive(JSONObject(message.data!!))
            }
        }

        if (Build.VERSION.SDK_INT >= 33) onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, ::goBack)

        address = addressOf(intent)
        page.loadUrl("${PAGES}index.html")
        PlaybackService.onAction = { name, seconds -> tell("media", JSONObject().put("action", name).put("seconds", seconds)) }
    }

    // The page itself always counts as visible, see PageView
    override fun onStart() {
        super.onStart()
        cast.isShown = true
        tell("shown", true)
    }

    override fun onStop() {
        super.onStop()
        cast.isShown = false
        tell("shown", false)
    }

    override fun onDestroy() {
        HardNetwork.tell = {}
        PlaybackService.onAction = null
        PlaybackService.show(this, null)
        googleCast.stop()
        dlna.stop()
        tvVoice?.close()
        listOf("translating", "saving").forEach { WorkService.show(this, it, JSONObject()) }
        offline.stop()
        turning.disable()
        page.destroy()
        microphone.stop()
        requests.shutdownNow()
        super.onDestroy()
    }

    // #region Messages

    private fun receive(message: JSONObject) {
        val id = message.optInt("id")
        when (message.getString("name")) {
            "ready" -> {
                tell("insets", insets)
                tellTheme(resources.configuration)
                address?.let { tell("address", it) }
                address = null
                tokens.prepare()
            }
            "fetch" -> inBackground(id) {
                val headers = message.getJSONObject("headers")
                val answer = Net.fetch(
                    message.getString("method"), message.getString("url"), headers.keys().asSequence().associateWith(headers::getString),
                    if (message.has("body")) Base64.decode(message.getString("body"), Base64.NO_WRAP) else null
                )
                JSONObject().put("status", answer.status).put("type", answer.type).put("body", Base64.encodeToString(answer.body, Base64.NO_WRAP))
            }
            "token" -> tokens.make(message.getString("script")) { answer(id, it) }
            "mint" -> tokens.mint(message.getString("video")) { answer(id, it) }
            "open" -> openOutside(Uri.parse(message.getString("url")))
            "share" -> share(message.getString("text"))
            "awake" -> if (message.getBoolean("on")) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            "pinned" -> { pinned = (message.getInt("size") * resources.displayMetrics.density).toInt(); placeScrollBar() }
            "bars" -> showBarIcons(dark = message.getBoolean("darkIcons"))
            "playback" -> showPlayback(message.optJSONObject("state"))
            "pip" -> startPip()
            "translating", "saving" -> {
                if (message.has("title")) askForNotifications()
                WorkService.show(this, message.getString("name"), message)
            }
            "translated" -> WorkService.tellEnd(this, message)
            "offlineRead" -> inBackground(id, offline::read)
            "offlineList" -> inBackground(id) { offline.writeList(message.getString("list")) }
            "offlineAppend" -> inBackground(id) { offline.append(message.getString("file"), message.getString("data")) }
            "offlineLoad" -> inBackground(id) { offline.load(message.getString("file"), message.getString("url")) }
            "offlineFilm" -> message.getString("video").let { video ->
                Dubbing.prepare(applicationContext, video, message.optDouble("seconds", 0.0), message.getString("language"), { runOnUiThread { tell("film", JSONObject().put("video", video).put("percent", it)) } }) {
                    val isReady = Dubbing.isReady(this, video)
                    runOnUiThread { answer(id, Result.success(isReady)) }
                }
            }
            "offlineFolder" -> answer(id, runCatching { VideoFolder.open(this) })
            "offlinePlay" -> answer(id, runCatching { VideoFolder.play(this, message.getString("video")) })
            "offlineRemove" -> inBackground(id) { message.getJSONArray("files").let { files -> offline.remove(List(files.length(), files::getString)) } }
            "listen" -> if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) startListening(id) else {
                hearing = id
                requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), 3)
            }
            "heard" -> inBackground(id) { microphone.read(message.getInt("seconds")) }
            "listenEnd" -> microphone.stop()
            "linkSettings" -> openLinkSettings()
            "hardNetwork" -> if (message.has("on")) HardNetwork.switch(message.getBoolean("on")) else HardNetwork.show()
            "hardNetworkAgain" -> HardNetwork.tuneAgain()
            "hardNetworkWhy" -> HardNetwork.lookWhy()
            "hardNetworkReport" -> HardNetwork.report { runOnUiThread { share(it) } }
            "castFind" -> findTvs(id)
            "castLink" -> inBackground(id) { cast.link(message.getString("code")) }
            "castConnect" -> inBackground(id) {
                val tv = message.getString("tv")
                val isGoogle = googleCast.knows(tv)
                val isLan = dlna.knows(tv)
                cast.stop()
                googleCast.stop()
                dlna.stop()
                JSONObject().put("name", when { isGoogle -> googleCast.connectTo(tv); isLan -> dlna.connectTo(tv); else -> cast.connectTo(tv) }).put("relay", isGoogle || isLan)
            }
            "castLoad" -> if (dlna.isConnected) dlna.load(message) else googleCast.load(message)
            "castScreen" -> castScreen()
            "castVoice" -> inBackground(id) {
                val file = File.createTempFile("fortv", ".mp3", cacheDir)
                if (message.has("data")) file.writeBytes(Base64.decode(message.getString("data"), Base64.NO_WRAP)) else Net.fetch("GET", message.getString("url"), emptyMap(), null).let {
                    check(it.status == 200) { "Answer ${it.status}" }
                    file.writeBytes(it.body)
                }
                val old = tvVoice
                tvVoice = TvVoice(file, message.getDouble("original").toFloat(), message.getDouble("spoken").toFloat())
                old?.close()
            }
            "castMix" -> inBackground(id) {
                val piece = File.createTempFile("fortv", ".mp4", cacheDir)
                try {
                    piece.writeBytes(Base64.decode(message.getString("data"), Base64.NO_WRAP))
                    Base64.encodeToString(tvVoice!!.mix(piece, message.getDouble("from"), message.getDouble("to"), message.getBoolean("last")), Base64.NO_WRAP)
                } finally {
                    piece.delete()
                }
            }
            "piece" -> if (dlna.isConnected) dlna.answer(message) else googleCast.answer(message)
            "castPlay" -> cast.play(message.getString("video"), message.optDouble("position", 0.0))
            "castCommand" -> message.getJSONObject("values").let { values ->
                if (googleCast.isConnected) googleCast.command(message.getString("command"), values)
                else if (dlna.isConnected) dlna.command(message.getString("command"), values)
                else cast.command(message.getString("command"), values.keys().asSequence().associateWith(values::getString))
            }
            "castStop" -> { cast.stop(); googleCast.stop(); dlna.stop() }
            "turn" -> turning.videoOpen = message.getBoolean("on")
            "update" -> inBackground(id) { updater.install(message.getString("url")) }
        }
    }

    private fun inBackground(id: Int, work: () -> Any?) = requests.execute {
        val result = runCatching(work)
        runOnUiThread { answer(id, result) }
    }

    private fun answer(id: Int, result: Result<Any?>) {
        val message = JSONObject().put("id", id)
        result.fold({ message.put("result", if (it == null || it == Unit) JSONObject.NULL else it) }, { message.put("error", it.message ?: it.javaClass.simpleName) })
        toPage?.postMessage(message.toString())
    }

    private fun share(text: String) =
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))

    private fun tell(event: String, data: Any) {
        toPage?.postMessage(JSONObject().put("event", event).put("data", data).toString())
    }

    /** Since Android 17 an app has to ask before it may look round in the Wi-Fi */
    private fun findTvs(id: Int) {
        if (Build.VERSION.SDK_INT >= 37 && checkSelfPermission(LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED) {
            search = id
            requestPermissions(arrayOf(LOCAL_NETWORK), 2)
        } else inBackground(id, ::findBoth)
    }

    private fun findBoth() {
        val others = listOf(thread { runCatching { googleCast.find() } }, thread { runCatching { dlna.find() } })
        try { cast.find() } finally { others.forEach(Thread::join) }
    }

    /**
     * A TV in no network takes the screen of the phone over a Wi-Fi connection of their own (Miracast). Only Android itself can begin
     * that, so this opens its list: the one of Samsung, for which there is no documentation, or else the ordinary one
     */
    private fun castScreen() {
        listOf(Intent("com.samsung.wfd.LAUNCH_WFD_PICKER_DLG"), Intent(Settings.ACTION_CAST_SETTINGS)).any { runCatching { startActivity(it) }.isSuccess }
    }

    override fun onRequestPermissionsResult(code: Int, names: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, names, results)
        if (code == 2) search?.let { id -> inBackground(id, ::findBoth) }.also { search = null }
        if (code == 3) hearing?.let { id ->
            if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED) startListening(id) else answer(id, Result.success(false))
        }.also { hearing = null }
    }

    /** Answers false when the user does not allow the microphone */
    private fun startListening(id: Int) = inBackground(id) { microphone.start(); true }

    // #endregion
    // #region Screen

    private fun applyInsets(all: WindowInsets) {
        val scale = resources.displayMetrics.density
        val sides: List<Int>
        val keyboard: Int
        if (Build.VERSION.SDK_INT >= 30) {
            val bars = all.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            sides = listOf(bars.top, bars.right, bars.bottom, bars.left)
            keyboard = all.getInsets(WindowInsets.Type.ime()).bottom
        } else @Suppress("DEPRECATION") {
            sides = listOf(all.systemWindowInsetTop, all.systemWindowInsetRight, all.stableInsetBottom, all.systemWindowInsetLeft)
            keyboard = all.systemWindowInsetBottom.takeIf { it > all.stableInsetBottom } ?: 0
        }

        // The page ends above the keyboard, so that the field in it stays visible
        (page.layoutParams as FrameLayout.LayoutParams).let {
            if (it.bottomMargin != keyboard) { it.bottomMargin = keyboard; page.requestLayout() }
        }
        // The header and the bar of buttons, --bar-size and --nav-size in phone.css
        val bar = (48 * scale).toInt()
        barEnds = sides[0] + bar to if (keyboard > 0) 0 else sides[2] + bar
        placeScrollBar()
        insets = JSONObject()
            .put("top", sides[0] / scale).put("right", sides[1] / scale)
            .put("bottom", if (keyboard > 0) 0 else sides[2] / scale).put("left", sides[3] / scale)
            .put("keyboard", keyboard > 0)
        tell("insets", insets)
    }

    /** The padding of a WebView moves only its scroll bar */
    private fun placeScrollBar() = page.setPadding(0, barEnds.first + pinned, 0, barEnds.second)

    private fun tellTheme(configuration: Configuration) =
        tell("theme", if (configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES) "dark" else "light")

    private fun showBarIcons(dark: Boolean) {
        if (Build.VERSION.SDK_INT >= 30) {
            val both = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(if (dark) both else 0, both)
        } else @Suppress("DEPRECATION") {
            val both = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            window.decorView.systemUiVisibility = window.decorView.systemUiVisibility.let { if (dark) it or both else it and both.inv() }
        }
    }

    override fun onConfigurationChanged(configuration: Configuration) {
        super.onConfigurationChanged(configuration)
        tellTheme(configuration)
    }

    private inner class Chrome : WebChromeClient() {
        override fun onShowCustomView(view: View, callback: CustomViewCallback) {
            if (fullscreen != null) return callback.onCustomViewHidden()
            fullscreen = view to callback
            root.addView(view)
            turning.onFullscreen(true)
            showBars(false)
        }

        override fun onHideCustomView() {
            fullscreen?.let { root.removeView(it.first) } ?: return
            fullscreen = null
            turning.onFullscreen(false)
            showBars(true)
        }

        /** For the import and export of data. Android does not know the types of these files and would not let the user choose them. */
        override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
            val intent = params.createIntent()
            val saves = intent.action == Intent.ACTION_CREATE_DOCUMENT
            intent.type = if (saves) "application/octet-stream" else "*/*"
            if (saves) intent.putExtra(Intent.EXTRA_TITLE, params.filenameHint)
            intent.removeExtra(Intent.EXTRA_MIME_TYPES)
            @Suppress("DEPRECATION")
            runCatching { startActivityForResult(intent, 4) }.onFailure { return false }
            choosing = callback
            return true
        }
    }

    @Deprecated("Only the activities of androidx have another way")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(code, result, data)
        if (code == 4) choosing?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result, data)).also { choosing = null }
    }

    private fun showBars(shown: Boolean) {
        if (Build.VERSION.SDK_INT >= 30) window.insetsController?.run {
            systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (shown) show(WindowInsets.Type.systemBars()) else hide(WindowInsets.Type.systemBars())
        } else @Suppress("DEPRECATION") {
            val hidden = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            window.decorView.systemUiVisibility = window.decorView.systemUiVisibility.let { if (shown) it and hidden.inv() else it or hidden }
        }
    }

    /** The page closes what is open or goes back. Without anything left there the app goes to the background, where the sound goes on. */
    private fun goBack() {
        fullscreen?.let { return it.second.onCustomViewHidden() }
        page.evaluateJavascript("window.fontubeBack?.() ?? false") { if (it != "true") moveTaskToBack(true) }
    }

    @Deprecated("Used before Android 13")
    @SuppressLint("GestureBackNavigation", "MissingSuperCall")
    override fun onBackPressed() = goBack()

    /** The volume buttons of the phone turn the TV up and down */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val step = when (event.keyCode) { KeyEvent.KEYCODE_VOLUME_UP -> 1; KeyEvent.KEYCODE_VOLUME_DOWN -> -1; else -> 0 }
        if (step == 0 || !PlaybackService.hasRemoteVolume) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN) PlaybackService.turnRemoteVolume(step)
        return true
    }

    // #endregion
    // #region Playback

    private fun showPlayback(state: JSONObject?) {
        // A TV and a song show nothing that could go into a small window
        playing = state?.optBoolean("playing") == true && !state.has("volume") && !state.has("sound")
        canShrink = playing && state?.optBoolean("smallWindow", true) == true
        val width = state?.optInt("width") ?: 0
        val height = state?.optInt("height") ?: 0
        // Android takes only shapes between these two
        if (width > 0 && height > 0) shape = (width.toFloat() / height).let { if (it > 2.39f) Rational(239, 100) else if (it < 0.42f) Rational(42, 100) else Rational(width, height) }
        turning.wide = width > height

        if (Build.VERSION.SDK_INT >= 31) setPictureInPictureParams(pipParams().setAutoEnterEnabled(canShrink).build())
        val asked = getPreferences(MODE_PRIVATE)
        if ((playing || state?.has("sound") == true) && !asked.getBoolean("askedNotifications", false)) {
            asked.edit().putBoolean("askedNotifications", true).apply()
            askForNotifications()
        }
        PlaybackService.show(this, state)
    }

    /** Android itself stops asking after the second refusal */
    private fun askForNotifications() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    private fun pipParams() = PictureInPictureParams.Builder().setAspectRatio(shape)

    private fun startPip() = runCatching { enterPictureInPictureMode(pipParams().build()) }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (canShrink && Build.VERSION.SDK_INT < 31) startPip()
    }

    override fun onPictureInPictureModeChanged(active: Boolean, configuration: Configuration) {
        super.onPictureInPictureModeChanged(active, configuration)
        tell("pip", active)
    }

    // #endregion
    // #region Addresses

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        addressOf(intent)?.let { tell("address", it) }
    }

    /** A link that was opened with this app, or a shared text with a link in it */
    private fun addressOf(intent: Intent): String? = when (intent.action) {
        Intent.ACTION_VIEW -> intent.dataString
        Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)?.let { Regex("""https://\S+""").find(it)?.value }
        else -> null
    }

    /** Only the user may let an app open the links of a site that is not its own */
    private fun openLinkSettings() {
        val app = Uri.fromParts("package", packageName, null)
        if (Build.VERSION.SDK_INT >= 31 && runCatching { startActivity(Intent(Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS, app)) }.isSuccess) return
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, app))
    }

    private fun openOutside(url: Uri) {
        if (url.scheme !in listOf("https", "http", "mailto")) return
        val intent = Intent(Intent.ACTION_VIEW, url)
        // A link to YouTube would come back to this app
        if (Build.VERSION.SDK_INT >= 24 && url.host?.endsWith("youtube.com") == true) {
            startActivity(Intent.createChooser(intent, null).putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(componentName)))
            return
        }
        try { startActivity(intent) } catch (_: ActivityNotFoundException) { }
    }

    // #endregion
}
