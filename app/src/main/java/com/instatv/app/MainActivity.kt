package com.instatv.app

import android.content.pm.ApplicationInfo
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.inputmethod.InputMethodManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi

@OptIn(UnstableApi::class)
class MainActivity : AppCompatActivity(), IgApi.Listener, NativeMode.Ui {

    private lateinit var web: WebView
    private var deadLogin = false
    private lateinit var profiles: TvProfiles
    private var chooser: LinkedProfiles? = null
    private var linkedNames: List<String>? = null
    private var lookupFinished = false
    private var changingAccount = false
    private lateinit var options: ViewingOptions
    private lateinit var hud: PlaybackHud
    private lateinit var releases: ReleaseCheck
    private lateinit var installer: UpdateInstaller
    private val development get() = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    private lateinit var history: WatchHistory
    private var ignoreHistoryPk: String? = null
    private val version by lazy { packageManager.getPackageInfo(packageName, 0).versionName.orEmpty() }
    private enum class Screen { HOME, HISTORY, SETTINGS, SEARCH, PROFILES }
    private var screen = Screen.HOME
    private var searchResults: List<SearchUser>? = null
    private var searchQuery = ""
    private var searchGeneration = 0
    private var seeking = false
    private var foreground = false
    private var lastCheckpoint = 0L
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private var pendingTap: Runnable? = null
    private var dialog: android.app.AlertDialog? = null
    private val sleep = Runnable {
        options.resetTimer()
        native?.let { if (it.playing) it.togglePlay() }
        showToast("Sleep timer ended")
        finish()
    }

    private lateinit var pointer: PointerController
    private lateinit var menuPanel: View
    private lateinit var commentsPanel: View
    private lateinit var menuList: RecyclerView
    private lateinit var comments: CommentsPanel
    private lateinit var btnLike: View
    private lateinit var btnSave: TextView
    private lateinit var legend: TextView
    private lateinit var imm: InputMethodManager

    private val menuAdapter = PanelAdapter(::onMenuRow)
    private val pickAdapter = PanelAdapter(::onPickRow)   // "Save to...": named collections under the buttons
    private lateinit var commentsList: RecyclerView
    private var picking = false

    private var state = UiState()
    private var okDown = false
    private var okLongFired = false
    private var textEntryLeft = false
    private var toast: Toast? = null
    private var column: ColumnGeometry? = null
    private lateinit var ambient: AmbientController
    private var lowEnd = false                // low-RAM device (Fire TV Stick): lighter background work
    private var hintHide: Runnable? = null
    private var lastAdvance = 0L
    private var lastKeyTime = 0L

    private enum class Mode { LOGIN, NATIVE }
    private var mode = Mode.LOGIN
    private var api: IgApi? = null
    private var native: NativeMode? = null
    private lateinit var playerHost: FrameLayout
    private lateinit var spinner: View
    private val spinnerShow = Runnable { spinner.visibility = View.VISIBLE }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            WebView.setWebContentsDebuggingEnabled(true)
        }
        setContentView(R.layout.activity_main)
        imm = getSystemService(InputMethodManager::class.java)

        menuPanel = findViewById(R.id.menuPanel)
        commentsPanel = findViewById(R.id.commentsPanel)
        menuList = findViewById(R.id.menuList)
        comments = CommentsPanel(
            this, findViewById(R.id.commentsEmpty), { state.panel == Panel.COMMENTS }, { picking },
            { renderNativeButtons(it) }, { hud.captionFits() }, ::onCommentRow,
        )
        btnLike = findViewById(R.id.btnLike)
        legend = findViewById(R.id.legend)
        val prefs = getPreferences(MODE_PRIVATE)
        profiles = TvProfiles(prefs)
        web = createColumnWebView()
        options = ViewingOptions(prefs)
        releases = ReleaseCheck(prefs, version)
        installer = UpdateInstaller(this)
        hud = PlaybackHud(this, column!!)

        menuList.layoutManager = LinearLayoutManager(this)
        menuList.adapter = menuAdapter
        commentsList = findViewById<RecyclerView>(R.id.commentsList).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = comments.adapter
        }
        btnLike.setOnClickListener { nativeLike() }
        btnSave = findViewById(R.id.btnSave)
        btnSave.setOnClickListener { nativeSave() }
        playerHost = findViewById(R.id.playerHost)
        spinner = findViewById(R.id.spinner)
        findViewById<View>(R.id.btnSaveTo).setOnClickListener { showPicker() }

        setupWebView()
        pointer = PointerController(findViewById(R.id.cursor), web) { column }
        lowEnd = DeviceTier.isLowEnd(this)
        ambient = AmbientController(
            findViewById(R.id.ambientLeft), findViewById(R.id.ambientRight),
            playing = { native?.playing == true }, light = lowEnd,
            surface = { native?.takeIf { it.hasVideo }?.surface },
            diagnostics = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0,
        )
        applyOptions()
        setState(UiState())
        showHint()
        if (profiles.signedIn()) enterNative() else login()
        if (options.automaticUpdates) handler.postDelayed({ checkUpdates(false) }, 12_000)
    }

    private fun login() {
        mode = Mode.LOGIN
        hud.clear()
        playerHost.visibility = View.GONE
        web.visibility = View.VISIBLE
        web.onResume()
        web.loadUrl("https://www.instagram.com/accounts/login/?next=%2Freels%2F")
        setPointer(true)
        if (profiles.supported && profiles.signedIn(profiles.other)) {
            legend.text = "Use the other Instagram username\nBack returns to your signed-in profile"
        }
    }

    private fun enterNative() {
        if (deadLogin || isDestroyed) return
        if (state.pointer) setPointer(false)
        closePanel()
        mode = Mode.NATIVE
        dialog?.dismiss()
        handler.removeCallbacks(checkLogin)
        profiles.cookies.flush()
        web.stopLoading()
        web.loadUrl("about:blank")
        web.visibility = View.GONE
        web.onPause()
        playerHost.visibility = View.VISIBLE
        val owner = profiles.owner()
        // If Instagram does not expose the account id, keep this session's history in memory only.
        val prefs = owner?.let { getSharedPreferences("history_$it", MODE_PRIVATE) }
        history = WatchHistory(prefs?.getString("recent", null)) {
            prefs?.edit()?.putString("recent", it)?.apply()
        }
        val a = IgApi(this, findViewById(R.id.webHost), { profiles.bind(it); applySettings(it) }, this)
        api = a
        val n = NativeMode(this, a, playerHost, column!!, lowEnd, USER_AGENT, this)
        native = n
        n.setQuality(options.quality)
        val previous = history.items.firstOrNull()?.takeIf { options.history && it.position >= 1000 }
        n.start(previous)
        scheduleProgress()
    }

    override fun onApiRefused(hard: Boolean) {
        if (isFinishing || isDestroyed) return
        native?.stop()
        ambient.refresh()
        closePanel()
        hud.clear()
        onSpinner(false)
        if (!profiles.signedIn()) {
            recreate()
            return
        }
        val reason = api?.refusalReason
        val explanation = when (reason) {
            ApiBreaker.Refusal.LOGIN_REQUIRED -> "Your session expired. Sign in to keep watching."
            ApiBreaker.Refusal.CHALLENGE_REQUIRED -> "Instagram needs confirmation. Check your account before retrying."
            ApiBreaker.Refusal.RATE_LIMITED -> "Instagram asked InstaTV to wait. Try again later."
            ApiBreaker.Refusal.FORBIDDEN -> "Instagram declined access. Check your account before retrying."
            else -> "Instagram could not load reels. Check your connection and retry."
        }
        dialog?.dismiss()
        dialog = android.app.AlertDialog.Builder(this)
            .setTitle(if (hard) "Instagram paused access" else "Reels unavailable")
            .setMessage(explanation)
            .setPositiveButton("Retry") { _, _ -> recreate() }
            .setNeutralButton("Sign in") { _, _ ->
                releasePlayback()
                login()
            }
            .setNegativeButton("Exit") { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }

    override fun online(): Boolean {
        val cm = getSystemService(android.net.ConnectivityManager::class.java)
        return cm.getNetworkCapabilities(cm.activeNetwork)
            ?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }

    override fun onWatched(reel: Reel, position: Long) {
        if (!options.history || ignoreHistoryPk == reel.pk || !::history.isInitialized) return
        ignoreHistoryPk = null
        val at = if (reel.durationMs > 0 && reel.durationMs - position <= 1500) 0L else position
        history.record(Watched(reel.pk, reel.user, reel.caption, at))
    }

    override fun onConfirmation(message: String) = hud.confirm(message)

    private val progress = object : Runnable {
        override fun run() {
            val n = native ?: return
            if (!foreground || mode != Mode.NATIVE || api?.refused == true) return
            if (n.hasVideo) {
                hud.progress(n.positionMs, n.durationMs, n.playing)
                if (SystemClock.uptimeMillis() - lastCheckpoint > 5000) {
                    n.checkpoint()
                    lastCheckpoint = SystemClock.uptimeMillis()
                }
            }
            if (n.playing && n.hasVideo) handler.postDelayed(this, 500)
        }
    }

    private fun scheduleProgress() {
        handler.removeCallbacks(progress)
        handler.post(progress)
    }

    private fun applyOptions() {
        ambient.configure(options.brightness, options.intensity, options.response)
        hud.minimal(options.minimalist && !seeking)
        if (options.minimalist && state.panel == Panel.NONE && mode == Mode.NATIVE) legend.alpha = 0f
    }

    private fun checkUpdates(manual: Boolean) {
        if (!manual && (!options.automaticUpdates || !foreground)) return
        if (installer.downloading) return showToast("Downloading update…")
        fun active() = !isDestroyed && !isFinishing && foreground && (manual || options.automaticUpdates)
        fun refreshMenu() {
            if (state.panel == Panel.MENU) renderMenu()
        }
        releases.check(manual) { message, asset ->
            if (!active()) return@check
            if (asset == null || development) {
                showToast(when {
                    development && releases.newer != null -> "Development build. GitHub APKs use a different signing key."
                    asset == null && releases.newer != null && manual -> "No verified update available. Try again later."
                    else -> message
                })
                refreshMenu()
                return@check
            }
            showToast("Downloading InstaTV ${asset.tag}…")
            installer.download(asset) { verified ->
                if (!active()) return@download
                refreshMenu()
                if (!verified) showToast("Couldn’t download or verify the update. Try again in Settings.")
                else installer.prompt()?.let(::showToast)
            }
            refreshMenu()
        }
    }

    override fun onSpinner(show: Boolean) {
        spinner.removeCallbacks(spinnerShow)
        if (show && mode == Mode.NATIVE) spinner.postDelayed(spinnerShow, 200) else spinner.visibility = View.GONE
    }

    override fun onReelShown(reel: Reel) {
        cancelTap()
        hud.show(reel)
        scheduleProgress()
    }

    override fun onVideoReady() {
        ambient.refresh(switched = true)
        scheduleProgress()
    }

    override fun onToast(text: String) = showToast(text)

    override fun loopWanted(): Boolean = !options.autoplay || seeking || state.panel != Panel.NONE || state.pointer

    override fun string(id: Int, vararg args: Any): String = getString(id, *args)

    /** Settings shared by the main and the background WebView. */
    private fun applySettings(w: WebView) {
        w.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = true
            userAgentString = USER_AGENT
            allowFileAccess = false
            allowContentAccess = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            useWideViewPort = true          // honour the viewport meta set by installViewport
            loadWithOverviewMode = false
            setSupportZoom(false)
        }
        column?.let { installViewport(w, it) }
    }

    // Instagram may finish setting the session after its single-page redirect.
    // Recheck the current page each time so a stale navigation cannot close a challenge.
    private var checksRemaining = 0
    private val checkLogin = object : Runnable {
        override fun run() {
            if (mode != Mode.LOGIN || deadLogin || !foreground || isFinishing || isDestroyed) return
            val url = web.url
            if (!UrlPolicy.isInstagramContentUrl(url) || IgApi.isLoginUrl(url)) return
            if (profiles.signedIn()) enterNative()
            else if (--checksRemaining > 0) handler.postDelayed(this, 500)
        }
    }

    private fun scheduleLoginCheck() {
        handler.removeCallbacks(checkLogin)
        if (mode != Mode.LOGIN || deadLogin) return
        checksRemaining = 12
        handler.post(checkLogin)
    }

    private fun setupWebView() {
        applySettings(web)
        profiles.cookies.apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(web, true)
        }
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url
                if (!request.isForMainFrame) {
                    val s = url.scheme?.lowercase()
                    return s != "http" && s != "https"   // silently block intent:, market:, ...
                }
                if (UrlPolicy.isFacebookSignInHost(url.scheme, url.host)) {
                    handler.post { showSignInHelp() }
                    return true
                }
                return !UrlPolicy.isAllowedNavigation(url.scheme, url.host)
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                handler.removeCallbacks(checkLogin)
            }

            override fun onPageFinished(view: WebView, url: String?) = scheduleLoginCheck()

            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) = scheduleLoginCheck()

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                deadLogin = true
                (view.parent as? android.view.ViewGroup)?.removeView(view)
                view.destroy()
                if (!isFinishing && !isDestroyed) recreate()
                return true
            }
        }
    }

    /** Use the same centred phone column for sign-in, pointer mapping and native video. */
    private fun createColumnWebView(): WebView {
        val dm = resources.displayMetrics
        val g = ColumnGeometry.compute(dm.widthPixels, dm.heightPixels, dm.density)
        column = g
        val w = WebView(this).apply {
            profiles.bind(this)
            id = R.id.web
            isFocusable = false
            isFocusableInTouchMode = false
            setBackgroundColor(Color.BLACK)
        }
        findViewById<FrameLayout>(R.id.webHost).addView(w, FrameLayout.LayoutParams(g.width, g.height, Gravity.CENTER))
        for (v in listOf<View>(menuPanel, commentsPanel, findViewById(R.id.ambientLeft), findViewById(R.id.ambientRight))) {
            v.layoutParams = v.layoutParams.also { it.width = g.side }
        }
        return w
    }

    /** Keeps <meta name=viewport> at the selected layout from document start on. */
    private fun installViewport(w: WebView, g: ColumnGeometry) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        // The user's saved page uses the wide (desktop) layout: only that one lists collections by name.
        val js = "(function(){var N=" + org.json.JSONObject.quote(g.viewportContent()) + ",W=" +
            org.json.JSONObject.quote(g.viewportContent(ColumnGeometry.WIDE_CSS_WIDTH)) + ";" +
            "var R=new RegExp('^/[A-Za-z0-9._]{1,30}/saved(/|$)');" +
            "function fix(){var C=R.test(location.pathname)?W:N;" +
            "var ms=document.querySelectorAll('meta[name=viewport]');" +
            "if(!ms.length){var h=document.head||document.documentElement;if(!h)return;" +
            "var m=document.createElement('meta');m.name='viewport';h.appendChild(m);ms=[m];}" +
            "for(var i=0;i<ms.length;i++)if(ms[i].getAttribute('content')!==C)ms[i].setAttribute('content',C);}" +
            "fix();var o=new MutationObserver(fix);" +
            "o.observe(document,{childList:true,subtree:true,attributes:true,attributeFilter:['content']});" +
            "document.addEventListener('DOMContentLoaded',function(){fix();o.disconnect();" +
            "o.observe(document.head,{childList:true,subtree:true,attributes:true,attributeFilter:['content']});});" +
            "})();"
        WebViewCompat.addDocumentStartJavaScript(w, js, setOf("https://www.instagram.com"))
    }

    // ---- keys ----

    private fun showSignInHelp() {
        if (mode != Mode.LOGIN || deadLogin || !foreground || isFinishing || isDestroyed || dialog?.isShowing == true) return
        if (isTextEntry()) leaveTextEntry()
        dialog = android.app.AlertDialog.Builder(this)
            .setTitle("Sign in with Instagram")
            .setView(R.layout.login_help)
            .setNeutralButton("Open Reels") { _, _ ->
                if (!deadLogin && mode == Mode.LOGIN) {
                    web.loadUrl("https://www.instagram.com/reels/")
                    setPointer(true)
                }
            }
            .setPositiveButton("Back to sign-in") { _, _ ->
                if (!deadLogin && mode == Mode.LOGIN) {
                    if (!IgApi.isLoginUrl(web.url)) login() else setPointer(true)
                }
            }
            .show()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (changingAccount) return true
        if (mode == Mode.LOGIN && event.keyCode == KeyEvent.KEYCODE_BACK && !isTextEntry() &&
            profiles.supported && profiles.signedIn(profiles.other)) {
            if (event.action == KeyEvent.ACTION_UP) swapBrowser()
            return true
        }
        if (mode == Mode.LOGIN && event.keyCode == KeyEvent.KEYCODE_MENU) {
            if (event.action == KeyEvent.ACTION_UP) showSignInHelp()
            return true
        }
        if (isTextEntry()) {
            // Typing into a page field (pointer mode): keys go to the page; Back leaves the field.
            if (event.keyCode != KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(event)
            if (event.action == KeyEvent.ACTION_UP) {
                leaveTextEntry()
            }
            return true
        }
        val code = event.keyCode
        if (mode == Mode.NATIVE && state.panel == Panel.NONE) {
            val direction = when (code) {
                KeyEvent.KEYCODE_MEDIA_REWIND -> -1
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> 1
                KeyEvent.KEYCODE_DPAD_LEFT -> if (seeking) -1 else 0
                KeyEvent.KEYCODE_DPAD_RIGHT -> if (seeking) 1 else 0
                else -> 0
            }
            if (direction != 0) {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount % 3 == 0) {
                    native?.seekBy(direction * 5000L)
                    hud.revealProgress()
                    handler.postDelayed({ ambient.refresh() }, 140)
                    scheduleProgress()
                }
                return true
            }
            if (seeking) {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    setSeeking(false)
                    okDown = false
                }
                return true
            }
        }
        if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER ||
            code == KeyEvent.KEYCODE_NUMPAD_ENTER
        ) return handleOk(event)

        val key = KEYS[code] ?: return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN) lastKeyTime = event.eventTime   // for the reel-change timing log
        if (picking && state.panel == Panel.COMMENTS && !state.pointer && (key == Key.BACK || key == Key.LEFT)) {
            // Back / Left leave the collection list for the comments again (the panel stays open).
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) hidePicker()
            return true
        }
        if (state.panel == Panel.MENU && screen != Screen.HOME && key == Key.BACK) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) changeScreen(Screen.HOME)
            return true
        }
        val action = KeyRouter.route(state, key)
        if (action == Action.PANEL_NAV) return super.dispatchKeyEvent(event)
        if (action == Action.PANEL_NAV_OR_CLOSE) {
            val panel = if (state.panel == Panel.MENU) menuPanel else commentsPanel
            val f = currentFocus
            val target = f?.focusSearch(View.FOCUS_LEFT)
            if (f != null && target != null && isInside(target, panel)) return super.dispatchKeyEvent(event)
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) closePanel()
            return true
        }
        if (event.action == KeyEvent.ACTION_DOWN &&
            (event.repeatCount == 0 || action == Action.POINTER_MOVE || isHeldStep(action))
        ) perform(action, key)
        return true
    }

    /** Holding Up/Down steps through reels at a steady pace instead of on every key repeat. */
    private fun isHeldStep(action: Action): Boolean =
        (action == Action.NEXT_REEL || action == Action.PREV_REEL) &&
            SystemClock.uptimeMillis() - lastAdvance >= HOLD_STEP_MS

    /** Short press acts on key-up; a long press fires OK_LONG once and its key-up does nothing. */
    private fun handleOk(event: KeyEvent): Boolean {
        val longMs = ViewConfiguration.getLongPressTimeout()
        when (event.action) {
            KeyEvent.ACTION_DOWN -> if (event.repeatCount == 0) {
                okDown = true
                okLongFired = false
            } else if (okDown && !okLongFired &&
                (event.isLongPress || event.eventTime - event.downTime >= longMs)
            ) {
                okLongFired = true
                perform(KeyRouter.route(state, Key.OK_LONG), Key.OK_LONG)
            }
            KeyEvent.ACTION_UP -> {
                val wasDown = okDown
                val wasLong = okLongFired
                okDown = false
                okLongFired = false
                if (wasDown && !wasLong && !event.isCanceled) {
                    // No repeat events arrived (some remotes): decide by hold time.
                    val key = if (event.eventTime - event.downTime >= longMs) Key.OK_LONG else Key.OK
                    if (mode == Mode.NATIVE && state.panel == Panel.NONE && key == Key.OK) okTap()
                    else perform(KeyRouter.route(state, key), key)
                }
            }
        }
        return true
    }

    private fun cancelTap() {
        pendingTap?.let { handler.removeCallbacks(it) }
        pendingTap = null
    }

    private fun okTap() {
        val n = native ?: return
        val reel = n.current ?: return
        if (pendingTap != null) {
            cancelTap()
            if (!reel.liked) nativeLike() else hud.confirm("Already liked")
            return
        }
        pendingTap = Runnable {
            pendingTap = null
            if (state.panel == Panel.NONE && reel === n.current) togglePlay()
        }.also { handler.postDelayed(it, ViewConfiguration.getDoubleTapTimeout().toLong()) }
    }

    private fun togglePlay() {
        native?.togglePlay()
        ambient.refresh()
        native?.checkpoint()
        scheduleProgress()
    }

    private fun setSeeking(value: Boolean) {
        cancelTap()
        seeking = value
        if (value) hud.revealProgress()
        hud.minimal(options.minimalist && !value)
        if (value) {
            hintHide?.let { legend.removeCallbacks(it) }
            legend.animate().cancel()
            legend.text = "◀  −5s     +5s  ▶     OK Done"
            legend.alpha = 1f
        } else {
            setState(state)
            legend.alpha = 0f
        }
        scheduleProgress()
    }

    private fun perform(action: Action, key: Key) {
        if (mode == Mode.LOGIN) {
            if (deadLogin) return
            when (action) {
                Action.POINTER_MOVE -> pointer.move(key)
                Action.POINTER_CLICK -> { textEntryLeft = false; pointer.click() }
                Action.TOGGLE_POINTER -> setPointer(!state.pointer)
                Action.PAGE_BACK -> if (web.canGoBack()) web.goBack() else finish()
                else -> setPointer(true)
            }
            return
        }
        cancelTap()
        val n = native ?: return
        when (action) {
            Action.NEXT_REEL -> { lastAdvance = SystemClock.uptimeMillis(); n.next(keyTime = lastKeyTime) }
            Action.PREV_REEL -> { lastAdvance = SystemClock.uptimeMillis(); n.prev(lastKeyTime) }
            Action.TOGGLE_PLAY -> togglePlay()
            Action.PAGE_BACK -> if (!n.backToFeed()) finish()
            Action.OPEN_COMMENTS -> openComments()
            Action.OPEN_MENU -> openMenu()
            Action.CLOSE_PANEL -> closePanel()
            Action.PANEL_NAV -> currentFocus?.performClick()
            Action.TOGGLE_POINTER -> if (state.panel == Panel.NONE) setSeeking(true)
            else -> Unit
        }
    }

    private fun isTextEntry(): Boolean =
        state.pointer && !textEntryLeft && web.hasFocus() && imm.isAcceptingText

    private fun leaveTextEntry() {
        textEntryLeft = true
        web.evaluateJavascript(
            "(function(){var e=document.activeElement;if(e&&e.blur)e.blur();})()", null,
        )
        imm.hideSoftInputFromWindow(web.windowToken, 0)
    }

    // ---- state, panels, pointer ----

    private fun setState(s: UiState) {
        val changed = s != state
        state = s
        hud.panel(s.panel != Panel.NONE)
        legend.setText(
            when {
                s.pointer -> R.string.legend_pointer
                s.panel != Panel.NONE -> R.string.legend_panel
                else -> R.string.legend_none
            },
        )
        if (changed) showHint()
    }

    /** Keep the right surround clear. Hide the hint while the left menu occupies its space. */
    private fun showHint() {
        if (state.panel == Panel.MENU || (options.minimalist && state.panel == Panel.NONE && !state.pointer)) {
            legend.animate().cancel()
            legend.alpha = 0f
            return
        }
        legend.animate().cancel()
        legend.alpha = 1f
        hintHide?.let { legend.removeCallbacks(it) }
        hintHide = Runnable { legend.animate().alpha(0f).setDuration(600).start() }.also {
            legend.postDelayed(it, HINT_MS)
        }
    }

    private fun setPointer(on: Boolean) {
        if (on) closePanel()
        if (deadLogin) return
        web.isFocusable = on
        web.isFocusableInTouchMode = on
        if (!on) {
            // Leave any page field so the keyboard cannot come back and swallow D-pad keys.
            // Repeated once: some pages re-focus their search field right after a blur.
            val leave = Runnable {
                if (deadLogin || isDestroyed || mode == Mode.NATIVE) return@Runnable
                web.evaluateJavascript("(function(){var e=document.activeElement;if(e&&e.blur)e.blur();})()", null)
                web.clearFocus()
                imm.hideSoftInputFromWindow(web.windowToken, 0)
            }
            leave.run()
            web.postDelayed(leave, 400)
        }
        textEntryLeft = false
        pointer.enabled = on
        setState(state.copy(pointer = on))
    }

    private fun openComments() {
        hidePicker(focus = false)
        slideIn(commentsPanel, fromRight = true)
        setState(state.copy(panel = Panel.COMMENTS))
        comments.clear()
        btnLike.requestFocus()
        comments.openNative(native ?: return)
    }

    private fun openMenu() {
        slideIn(menuPanel, fromRight = false)
        setState(state.copy(panel = Panel.MENU))
        changeScreen(Screen.HOME)
        native?.loadCollections(force = false) { if (state.panel == Panel.MENU && screen == Screen.HOME) renderMenu() }
        renderMenu()
    }

    private fun changeScreen(next: Screen) {
        if (next != Screen.PROFILES) closeChooser()
        searchGeneration++
        screen = next
        renderMenu()
        val first = if (next == Screen.SETTINGS) 1 else 0
        menuList.scrollToPosition(first)
        menuList.post {
            if (state.panel == Panel.MENU && screen == next)
                menuList.findViewHolderForAdapterPosition(first)?.itemView?.requestFocus()
        }
    }

    private fun closePanel() {
        closeChooser()
        searchGeneration++
        hidePicker(focus = false)
        when (state.panel) {
            Panel.NONE -> return
            Panel.MENU -> slideOut(menuPanel, toRight = false)
            Panel.COMMENTS -> {
                slideOut(commentsPanel, toRight = true)
                comments.clear()
            }
        }
        setState(state.copy(panel = Panel.NONE))
    }

    private fun isInside(v: View, parent: View): Boolean {
        var p: Any? = v
        while (p is View) {
            if (p === parent) return true
            p = p.parent
        }
        return false
    }

    private fun slideIn(v: View, fromRight: Boolean) {
        v.animate().cancel()
        val w = v.layoutParams.width.toFloat()
        v.translationX = if (fromRight) w else -w
        v.visibility = View.VISIBLE
        v.animate().translationX(0f).setDuration(180).start()
    }

    private fun slideOut(v: View, toRight: Boolean) {
        v.animate().cancel()
        val w = v.layoutParams.width.toFloat()
        v.animate().translationX(if (toRight) w else -w).setDuration(150)
            .withEndAction { v.visibility = View.GONE }.start()
    }

    private fun renderMenu() {
        val n = native ?: return
        val rows = mutableListOf<PanelAdapter.Row>()
        fun item(key: String, title: String, detail: String? = null) {
            rows.add(PanelAdapter.Row(title, detail, key = key))
        }
        fun header(title: String) { rows.add(PanelAdapter.Row(title, header = true)) }
        when (screen) {
            Screen.SETTINGS -> rows.addAll(options.rows(version, releases.newer, if (installer.downloading) "Downloading…" else null, development))
            Screen.PROFILES -> {
                item("home", "Back to menu")
                header("Instagram profiles")
                item("home", "Profile ${profiles.current}", "Currently watching")
                if (!lookupFinished) header("Checking linked profiles…")
                else if (linkedNames == null) item("profiles", "Retry linked profiles", "Instagram did not return a list")
                else if (linkedNames.isNullOrEmpty()) header("No other linked profiles listed on this TV")
                linkedNames?.forEach { item("linked:$it", "@$it", "Switch on Instagram") }
                if (profiles.supported) {
                    if (profiles.signedIn(profiles.other)) item("other", "Profile ${profiles.other}", "Signed in on this TV")
                    else item("other", "Add another profile", "Use its @username with your shared password")
                }
            }
            Screen.HISTORY -> {
                item("home", "Back to menu")
                val recent = history.items
                if (!options.history) header("Enable watch history in Settings")
                else if (recent.isEmpty()) header("No reels watched yet")
                else {
                    item("clear", "Clear watch history")
                    recent.forEach { item("watch:" + it.pk, "@" + it.user, it.caption.ifBlank { "Replay reel" }) }
                }
            }
            Screen.SEARCH -> {
                item("search", "Search accounts", searchQuery)
                val users = searchResults
                if (users == null) header("Searching…")
                else if (users.isEmpty()) header("No accounts found")
                else users.forEach { item("user:" + it.id, "@" + it.username, it.name) }
                item("home", "Back to menu")
            }
            Screen.HOME -> {
                item("feed", "Reels")
                item("search", "Search")
                item("profiles", "Switch profile", "Linked Instagram accounts")
                if (options.history) {
                    val recent = history.items.firstOrNull { it.pk != n.current?.pk && it.position >= 1000 }
                    if (recent != null) item("watch:" + recent.pk, "Continue watching", "@" + recent.user)
                    item("history", "Watch history")
                }
                item("settings", "Settings", releases.newer?.let { "Update available  $it" })
                rows.add(PanelAdapter.Row(getString(R.string.menu_liked), key = "liked", thumb = n.likedCover,
                    card = true, icon = R.drawable.heart_cover))
                header(getString(R.string.menu_collections))
                val list = n.collections
                list?.forEach { rows.add(PanelAdapter.Row(it.name, key = "igc:" + it.id, thumb = it.cover, card = true)) }
                when {
                    list == null && n.collectionsLoadingNow -> header(getString(R.string.menu_loading_collections))
                    list == null -> item("retry", "Retry collections")
                    list.isEmpty() -> header(getString(R.string.no_collections))
                }
            }
        }
        menuAdapter.submit(rows)
    }

    private fun search() {
        val input = android.widget.EditText(this).apply {
            hint = "Name or username"
            isSingleLine = true
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            filters = arrayOf(android.text.InputFilter.LengthFilter(64))
            setText(searchQuery)
            selectAll()
        }
        val box = android.app.AlertDialog.Builder(this)
            .setTitle("Search Instagram accounts")
            .setView(input)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Search") { _, _ ->
                val query = input.text.toString().trim().removePrefix("@").trim()
                if (query.isBlank()) return@setPositiveButton
                searchQuery = query
                searchResults = null
                changeScreen(Screen.SEARCH)
                val request = searchGeneration
                api?.searchUsers(query) { users ->
                    if (request != searchGeneration || isDestroyed) return@searchUsers
                    searchResults = users.orEmpty()
                    if (users == null) showToast("Search unavailable. Try again later.")
                    renderMenu()
                    if (!users.isNullOrEmpty()) menuList.post {
                        if (request == searchGeneration) menuList.findViewHolderForAdapterPosition(1)?.itemView?.requestFocus()
                    }
                }
            }.create()
        dialog = box
        input.setOnEditorActionListener { _, action, _ ->
            if (action != android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) false
            else { box.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick(); true }
        }
        box.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        box.show()
        input.requestFocus()
    }

    private fun showToast(text: String) {
        toast?.cancel()
        toast = Toast.makeText(this, text, Toast.LENGTH_SHORT).also { it.show() }
    }

    private fun chooseProfile() {
        closeChooser()
        lookupFinished = false
        linkedNames = null
        changeScreen(Screen.PROFILES)
        chooser = LinkedProfiles(findViewById(R.id.webHost), profiles) { names ->
            if (changingAccount) {
                finishSwitch(false)
            } else if (screen == Screen.PROFILES && state.panel == Panel.MENU) {
                linkedNames = names
                lookupFinished = true
                renderMenu()
            }
        }.also { it.start() }
    }

    private fun closeChooser() {
        chooser?.destroy()
        chooser = null
    }

    private fun swapBrowser() {
        cancelTap()
        native?.checkpoint()
        profiles.swap()
        recreate()
    }

    private fun selectLinked(name: String) {
        val picker = chooser ?: return
        if (linkedNames?.contains(name) != true || changingAccount) return
        changingAccount = true
        releasePlayback()
        showToast("Switching profile…")
        handler.postDelayed(switchTimeout, 15_000)
        picker.select(name, ::finishSwitch)
    }

    private val switchTimeout = Runnable { finishSwitch(false) }

    private fun finishSwitch(ok: Boolean) {
        handler.removeCallbacks(switchTimeout)
        closeChooser()
        profiles.cookies.flush()
        if (!ok) Toast.makeText(this, "Instagram did not confirm the switch.", Toast.LENGTH_LONG).show()
        recreate()
    }

    private fun releasePlayback() {
        native?.destroy()
        native = null
        for (i in playerHost.childCount - 1 downTo 0) {
            if (playerHost.getChildAt(i) is android.view.SurfaceView) playerHost.removeViewAt(i)
        }
        api?.destroy()
        api = null
    }

    private fun onMenuRow(row: PanelAdapter.Row) {
        val n = native ?: return
        val key = row.key ?: return
        when {
            key == "home" -> changeScreen(Screen.HOME)
            key == "feed" -> { closePanel(); n.backToFeed() }
            key == "search" -> search()
            key == "profiles" -> chooseProfile()
            key.startsWith("linked:") -> selectLinked(key.substringAfter(':'))
            key == "other" -> swapBrowser()
            key == "settings" -> changeScreen(Screen.SETTINGS)
            key == "history" -> changeScreen(Screen.HISTORY)
            key == "clear" -> {
                dialog = android.app.AlertDialog.Builder(this).setTitle("Clear watch history on this TV?")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Clear") { _, _ ->
                        ignoreHistoryPk = n.current?.pk
                        history.clear()
                        changeScreen(Screen.HISTORY)
                    }.show()
            }
            key.startsWith("watch:") -> {
                val item = history.items.firstOrNull { "watch:" + it.pk == key } ?: return
                closePanel()
                n.playHistory(item)
            }
            key.startsWith("user:") -> {
                closePanel()
                n.playCreator(key.substringAfter(':'))
            }
            key == "liked" -> {
                showToast(getString(R.string.toast_loading_likes))
                n.playLiked { result ->
                    when (result) {
                        NativeMode.Open.OK -> { toast?.cancel(); if (state.panel == Panel.MENU) closePanel() }
                        NativeMode.Open.FAILED -> showToast(getString(R.string.toast_likes_failed))
                        NativeMode.Open.EMPTY -> showToast(getString(R.string.toast_no_likes))
                    }
                }
            }
            key == "retry" -> {
                n.loadCollections(force = true) { if (state.panel == Panel.MENU) renderMenu() }
                renderMenu()
            }
            key.startsWith("igc:") -> {
                val c = n.collections?.firstOrNull { "igc:" + it.id == key } ?: return
                closePanel()
                showToast(getString(R.string.toast_opening, c.name))
                n.playCollection(c)
            }
            key == "update" -> { showToast("Checking GitHub…"); checkUpdates(true) }
            screen == Screen.SETTINGS -> {
                options.change(key)
                when (key) {
                    "quality" -> n.setQuality(options.quality)
                    "sleep" -> scheduleSleep()
                    "private" -> if (!options.history) history.clear()
                }
                applyOptions()
                renderMenu()
            }
        }
    }

    private fun scheduleSleep() {
        handler.removeCallbacks(sleep)
        if (options.deadline > 0) handler.postDelayed(sleep,
            (options.deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
    }

    // ---- "Save to...": the list under the panel buttons switches to the named collections ----

    private fun showPicker() {
        if (state.panel != Panel.COMMENTS) return
        if (!picking) {
            picking = true
            commentsList.adapter = pickAdapter
            comments.hideEmpty()
        }
        native?.loadCollections(force = false) { if (picking) renderPicker() }
        renderPicker()
    }

    private fun renderPicker() {
        val n = native ?: return
        val named = n.collections?.filter { !it.all }
        pickAdapter.submit(when {
            !named.isNullOrEmpty() -> named.map { PanelAdapter.Row(it.name, key = it.id, thumb = it.cover, card = true) }
            named == null && n.collectionsLoadingNow -> listOf(PanelAdapter.Row(getString(R.string.menu_loading_collections), header = true))
            named == null -> listOf(PanelAdapter.Row("Retry collections", key = "retry"))
            else -> listOf(PanelAdapter.Row(getString(R.string.no_collections), header = true))
        })
        commentsList.scrollToPosition(0)
        commentsList.post { if (picking) commentsList.getChildAt(0)?.takeIf { it.isFocusable }?.requestFocus() }
    }

    /** Back to the comments list under the buttons; [focus] puts focus on "Save to...". */
    private fun hidePicker(focus: Boolean = true) {
        if (!picking) return
        picking = false
        commentsList.adapter = comments.adapter
        comments.restoreEmpty()
        if (focus) findViewById<View>(R.id.btnSaveTo).requestFocus()
    }

    private fun onPickRow(row: PanelAdapter.Row) {
        val n = native ?: return
        if (row.key == "retry") {
            n.loadCollections(true) { if (picking) renderPicker() }
            renderPicker()
            return
        }
        val c = n.collections?.firstOrNull { !it.all && it.id == row.key } ?: return
        val reel = n.current ?: return
        hidePicker()
        n.saveTo(reel, c) { renderNativeButtons(reel) }
        renderNativeButtons(reel)
    }

    private fun onCommentRow(i: Int) = comments.toggleNativeLike(i, native)

    private fun renderNativeButtons(reel: Reel) {
        if (native?.current?.pk != reel.pk) return
        hud.show(reel)
        (btnLike as TextView).apply {
            setText(if (reel.liked) R.string.btn_liked else R.string.btn_like)
            setTextColor(context.getColor(if (reel.liked) R.color.panel_liked else R.color.panel_text))
        }
        btnSave.setText(if (reel.saved) R.string.btn_saved else R.string.btn_save)
    }

    private fun nativeLike() {
        val n = native ?: return
        val reel = n.current ?: return
        n.toggleLike(reel) { renderNativeButtons(reel) }
        renderNativeButtons(reel)
    }

    private fun nativeSave() {
        val n = native ?: return
        val reel = n.current ?: return
        n.toggleSave(reel) { renderNativeButtons(reel) }
        renderNativeButtons(reel)
    }

    override fun onStart() {
        super.onStart()
        if (mode == Mode.NATIVE && api?.refused == false) native?.start()
    }

    override fun onStop() {
        native?.stop()
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        foreground = true
        installer.resume()?.let(::showToast)
        if (mode == Mode.LOGIN && !deadLogin) {
            web.onResume()
            scheduleLoginCheck()
        }
        scheduleProgress()
        scheduleSleep()
        ambient.start()
    }

    override fun onPause() {
        foreground = false
        cancelTap()
        handler.removeCallbacks(progress)
        native?.checkpoint()
        profiles.cookies.flush()
        ambient.stop()
        if (!deadLogin) web.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        closeChooser()
        dialog?.dismiss()
        handler.removeCallbacksAndMessages(null)
        native?.destroy()
        api?.destroy()
        if (!deadLogin) {
            (web.parent as? android.view.ViewGroup)?.removeView(web)
            web.destroy()
        }
        super.onDestroy()
    }

    private companion object {
        const val USER_AGENT = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/157.0.0.0 Mobile Safari/537.36"
        const val HOLD_STEP_MS = 900L
        const val HINT_MS = 4000L

        val KEYS = mapOf(
            KeyEvent.KEYCODE_DPAD_LEFT to Key.LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT to Key.RIGHT,
            KeyEvent.KEYCODE_DPAD_UP to Key.UP,
            KeyEvent.KEYCODE_DPAD_DOWN to Key.DOWN,
            KeyEvent.KEYCODE_BACK to Key.BACK,
            KeyEvent.KEYCODE_MENU to Key.MENU,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE to Key.PLAY_PAUSE,
            KeyEvent.KEYCODE_MEDIA_PLAY to Key.PLAY_PAUSE,
            KeyEvent.KEYCODE_MEDIA_PAUSE to Key.PLAY_PAUSE,
            KeyEvent.KEYCODE_MEDIA_REWIND to Key.REWIND,
            KeyEvent.KEYCODE_MEDIA_PREVIOUS to Key.REWIND,
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD to Key.FAST_FORWARD,
            KeyEvent.KEYCODE_MEDIA_NEXT to Key.FAST_FORWARD,
        )
    }
}
