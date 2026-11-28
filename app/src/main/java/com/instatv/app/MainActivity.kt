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
import android.webkit.CookieManager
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

/**
 * Wiring only: keys -> KeyRouter -> Action -> bridge / panels / pointer (web mode) or [NativeMode]
 * (native mode: reels as data in the app's own player).
 */
@OptIn(UnstableApi::class)
class MainActivity : AppCompatActivity(), PageBridge.Listener, BackgroundPage.Listener, IgApi.Listener, NativeMode.Ui {

    private lateinit var web: WebView
    private lateinit var bridge: PageBridge
    private lateinit var pointer: PointerController
    private lateinit var menuPanel: View
    private lateinit var commentsPanel: View
    private lateinit var menuList: RecyclerView
    private lateinit var commentsEmpty: View
    private lateinit var btnLike: View
    private lateinit var btnSave: TextView
    private var saveCode = ""                 // reel whose saved state the Save button shows
    private lateinit var legend: TextView
    private lateinit var imm: InputMethodManager

    private val menuAdapter = PanelAdapter(::onMenuRow)
    private val commentsAdapter = PanelAdapter(::onCommentRow)
    private val pickAdapter = PanelAdapter(::onPickRow)   // "Save to...": named collections under the buttons
    private lateinit var commentsList: RecyclerView
    private var picking = false

    private var state = UiState()
    private var playlist: Playlist? = null
    private lateinit var background: BackgroundPage
    private enum class Load { IDLE, LOADING, LOADED, FAILED }
    private var collectionsState = Load.IDLE
    private var collectionsAt = 0L            // uptime of the last successful load
    private var playlistLoading = false       // a collection's items are being read in the background
    private var collections: List<PageBridge.Collection>? = null   // null = never loaded

    private var okDown = false
    private var okLongFired = false
    private var textEntryLeft = false
    private var toast: Toast? = null
    private var column: ColumnGeometry? = null
    private var lastHomeRedirect = 0L
    private lateinit var ambient: AmbientController
    private var lowEnd = false                // low-RAM device (Fire TV Stick): lighter background work
    private var hintHide: Runnable? = null
    private var lastAdvance = 0L
    private var lastKeyTime = 0L

    private enum class Mode { WEB, NATIVE }
    private var mode = Mode.WEB
    private var api: IgApi? = null
    private var native: NativeMode? = null
    private lateinit var playerHost: FrameLayout
    private lateinit var spinner: View
    private var autoNative = false            // web mode only until the user has logged in
    private var searchFromNative = false      // Search (web) was opened from native mode
    private var nativeComments: List<Comment> = emptyList()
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
        commentsEmpty = findViewById(R.id.commentsEmpty)
        btnLike = findViewById(R.id.btnLike)
        legend = findViewById(R.id.legend)
        web = createColumnWebView()

        menuList.layoutManager = LinearLayoutManager(this)
        menuList.adapter = menuAdapter
        commentsList = findViewById<RecyclerView>(R.id.commentsList).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = commentsAdapter
        }
        btnLike.setOnClickListener {
            if (mode == Mode.NATIVE) return@setOnClickListener nativeLike()
            bridge.act("like")
            web.postDelayed({ refreshLikeButton() }, 900)
        }
        btnSave = findViewById(R.id.btnSave)
        btnSave.setOnClickListener { if (mode == Mode.NATIVE) nativeSave() else toggleSave() }
        playerHost = findViewById(R.id.playerHost)
        spinner = findViewById(R.id.spinner)
        findViewById<View>(R.id.btnSaveTo).setOnClickListener { showPicker() }

        setupWebView()
        bridge = PageBridge(web, this)
        background = BackgroundPage(this, findViewById(R.id.webHost), column!!, { applySettings(it) }, USER_AGENT, this)
        pointer = PointerController(findViewById(R.id.cursor), web) { column }
        lowEnd = DeviceTier.isLowEnd(this)
        ambient = AmbientController(
            this, findViewById(R.id.ambientLeft), findViewById(R.id.ambientRight), { column },
            { if (mode == Mode.NATIVE) native?.hasVideo == true else UrlPolicy.isVideoPage(web.url) }, light = lowEnd,
            surface = { if (mode == Mode.NATIVE) native?.surface else null },
        )
        collections = loadCachedCollections()
        setState(UiState())
        showHint()
        // Native mode once a session exists (cookie name only, never its value); else Instagram's own login page.
        if (wantNative() && IgApi.hasSession()) {
            enterNative()
        } else {
            autoNative = wantNative()
            enterWeb()
        }
    }

    // ---- modes ----

    private fun wantNative(): Boolean = getPreferences(MODE_PRIVATE).getString(PREF_PLAYER, PLAYER_NATIVE) == PLAYER_NATIVE

    private fun setWantNative(on: Boolean) =
        getPreferences(MODE_PRIVATE).edit().putString(PREF_PLAYER, if (on) PLAYER_NATIVE else PLAYER_WEB).apply()

    private fun enterNative() {
        if (state.pointer) setPointer(false)
        closePanel()
        stopPlaylist()
        mode = Mode.NATIVE
        autoNative = false
        searchFromNative = false
        // The page column must not keep Instagram's heavy page running behind the player.
        web.stopLoading()
        web.loadUrl("about:blank")
        web.visibility = View.GONE
        web.onPause()
        playerHost.visibility = View.VISIBLE
        val a = api?.takeUnless { it.refused } ?: IgApi(this, findViewById(R.id.webHost), { applySettings(it) }, this).also {
            api?.destroy()
            api = it
            native?.destroy()
            native = null
        }
        val n = native ?: NativeMode(this, a, playerHost, column!!, lowEnd, USER_AGENT, this).also { native = it }
        n.start()
        renderMenu()
    }

    /** Web mode (Instagram's page in the column); [url] defaults to the Reels feed. */
    private fun enterWeb(url: String = START_URL) {
        native?.stop()
        playerHost.visibility = View.GONE
        onSpinner(false)
        mode = Mode.WEB
        web.visibility = View.VISIBLE
        web.onResume()
        web.loadUrl(url)
    }

    /** Menu row "Player: ...": switch and remember. */
    private fun togglePlayer() {
        closePanel()
        if (mode == Mode.NATIVE) {
            setWantNative(false)
            enterWeb()
        } else if (!IgApi.hasSession()) {
            showToast(getString(R.string.toast_login_first))
        } else {
            setWantNative(true)
            enterNative()
        }
    }

    // ---- IgApi.Listener / NativeMode.Ui ----

    override fun onApiRefused() {
        showToast(getString(R.string.toast_refused))
        setWantNative(false)   // stays in web mode until switched back from the menu
        if (mode == Mode.NATIVE || searchFromNative) {
            searchFromNative = false
            enterWeb()
        }
    }

    override fun onSpinner(show: Boolean) {
        spinner.removeCallbacks(spinnerShow)
        if (show && mode == Mode.NATIVE) spinner.postDelayed(spinnerShow, 200) else spinner.visibility = View.GONE
    }

    override fun onReelShown(reel: Reel) {
        ambient.holdOff(if (lowEnd) 900 else 300)
    }

    override fun onToast(text: String) = showToast(text)

    override fun loopWanted(): Boolean = state.panel != Panel.NONE || state.pointer

    override fun string(id: Int, vararg args: Any): String = getString(id, *args)

    /** Settings shared by the main and the background WebView. */
    private fun applySettings(w: WebView) {
        w.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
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

    private fun setupWebView() {
        applySettings(web)
        CookieManager.getInstance().apply {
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
                return !UrlPolicy.isAllowedNavigation(url.scheme, url.host)
            }

            override fun onPageFinished(view: WebView, url: String?) {
                if (mode == Mode.NATIVE) return
                if (autoNative && !searchFromNative && isInstagramPage(url) && IgApi.hasSession()) {
                    enterNative()   // the user just logged in
                    return
                }
                if (redirectHomeToReels(url)) return
                if (isInstagramPage(url)) bridge.inject()
                // On a low-RAM device a second Instagram page (the desktop saved page) next to the
                // feed costs memory and CPU the feed needs: collections load when the menu opens.
                if (!lowEnd && UrlPolicy.isReelsFeed(url) && collectionsState == Load.IDLE) {
                    web.postDelayed({ fetchCollections() }, AUTO_FETCH_DELAY_MS)
                }
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                if (mode == Mode.NATIVE) return
                if (redirectHomeToReels(url)) return
                if (isInstagramPage(url)) bridge.inject()
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                recreate()
                return true
            }
        }
    }

    /**
     * Creates the WebView as a centred phone-shaped column (full height, 9:16). Its page viewport
     * is forced to a 412-CSS-px phone layout (see [installViewport]). Side panels and the legend
     * are sized to the black space beside it.
     */
    private fun createColumnWebView(): WebView {
        val dm = resources.displayMetrics
        val g = ColumnGeometry.compute(dm.widthPixels, dm.heightPixels, dm.density)
        column = g
        val w = WebView(this).apply {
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

    /** Keeps <meta name=viewport> at the column's phone layout from document start on. */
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

    /** The home feed ("/", e.g. right after login) is replaced by Reels; rate-limited so it can never loop. */
    private fun redirectHomeToReels(url: String?): Boolean {
        if (!UrlPolicy.isHomePage(url)) return false
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastHomeRedirect < 3000) return false
        lastHomeRedirect = now
        stopPlaylist()
        web.loadUrl(START_URL)
        return true
    }

    /** Page JS and CSS are injected only into pages on instagram.com or one of its subdomains. */
    private fun isInstagramPage(url: String?): Boolean {
        val u = Uri.parse(url ?: return false)
        return UrlPolicy.isAllowedNavigation(u.scheme, u.host)
    }

    // ---- keys ----

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (isTextEntry()) {
            // Typing into a page field (pointer mode): keys go to the page; Back leaves the field.
            if (event.keyCode != KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(event)
            if (event.action == KeyEvent.ACTION_UP) {
                leaveTextEntry()
                if (UrlPolicy.isSearchPage(web.url)) leaveSearch()
            }
            return true
        }
        val code = event.keyCode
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
                    perform(KeyRouter.route(state, key), key)
                }
            }
        }
        return true
    }

    private fun perform(action: Action, key: Key) {
        val n = native
        if (mode == Mode.NATIVE && n != null) {
            when (action) {
                Action.NEXT_REEL -> {
                    lastAdvance = SystemClock.uptimeMillis()
                    n.next(keyTime = lastKeyTime)
                    return
                }
                Action.PREV_REEL -> {
                    lastAdvance = SystemClock.uptimeMillis()
                    n.prev(keyTime = lastKeyTime)
                    return
                }
                Action.TOGGLE_PLAY -> return n.togglePlay()
                Action.PAGE_BACK -> {
                    if (!n.backToFeed()) finish()
                    return
                }
                Action.TOGGLE_POINTER, Action.POINTER_MOVE, Action.POINTER_CLICK -> return   // nothing to point at
                else -> Unit
            }
        }
        when (action) {
            Action.NEXT_REEL -> {
                lastAdvance = SystemClock.uptimeMillis()
                val p = playlist
                if (p != null) p.next()?.let { web.loadUrl(it) } else stepReel(next = true)
            }
            Action.PREV_REEL -> {
                lastAdvance = SystemClock.uptimeMillis()
                val p = playlist
                if (p != null) p.prev()?.let { web.loadUrl(it) } else stepReel(next = false)
            }
            Action.TOGGLE_PLAY -> bridge.act("togglePlay")
            Action.OPEN_COMMENTS -> openComments()
            Action.OPEN_MENU -> openMenu()
            Action.CLOSE_PANEL -> closePanel()
            Action.PANEL_NAV -> currentFocus?.performClick()   // only OK reaches here; D-pad goes to super
            Action.PANEL_NAV_OR_CLOSE -> Unit                  // handled in dispatchKeyEvent
            Action.POINTER_MOVE -> pointer.move(key)
            Action.POINTER_CLICK -> {
                textEntryLeft = false
                pointer.click()
            }
            Action.TOGGLE_POINTER ->
                if (key == Key.BACK && state.pointer && UrlPolicy.isSearchPage(web.url)) leaveSearch()
                else setPointer(!state.pointer)
            Action.PAGE_BACK -> pageBack()
        }
    }

    /**
     * The mobile reels feed pages with its own touch gesture (items are transformed, the scroller
     * does not scroll), so a real swipe is sent to the WebView. Elsewhere the page layer scrolls.
     */
    private fun stepReel(next: Boolean) {
        lastAdvance = SystemClock.uptimeMillis()
        ambient.holdOff(REEL_CHANGE_HOLD_MS)
        if (UrlPolicy.isReelsFeed(web.url)) pointer.swipe(up = next) else bridge.act(if (next) "next" else "prev")
    }

    /** Back from Search: leave pointer mode (drops the keyboard) and return to the Reels feed. */
    private fun leaveSearch() {
        setPointer(false)
        stopPlaylist()
        if (searchFromNative) {
            searchFromNative = false
            enterNative()
            return
        }
        web.loadUrl(START_URL)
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
        legend.setText(
            when {
                s.pointer -> R.string.legend_pointer
                s.panel != Panel.NONE -> R.string.legend_panel
                else -> R.string.legend_none
            },
        )
        if (changed) showHint()
    }

    /** Shows the key hint in the side space (away from an open left panel) for a few seconds, then fades it. */
    private fun showHint() {
        val lp = legend.layoutParams as FrameLayout.LayoutParams
        val g = if (state.panel == Panel.MENU) Gravity.BOTTOM or Gravity.END else Gravity.BOTTOM or Gravity.START
        if (lp.gravity != g) legend.layoutParams = lp.also { it.gravity = g }
        legend.animate().cancel()
        legend.alpha = 1f
        hintHide?.let { legend.removeCallbacks(it) }
        hintHide = Runnable { legend.animate().alpha(0f).setDuration(600).start() }.also {
            legend.postDelayed(it, HINT_MS)
        }
    }

    private fun setPointer(on: Boolean) {
        if (on) closePanel()
        web.isFocusable = on
        web.isFocusableInTouchMode = on
        if (!on) {
            // Leave any page field so the keyboard cannot come back and swallow D-pad keys.
            // Repeated once: some pages re-focus their search field right after a blur.
            val leave = Runnable {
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
        commentsAdapter.submit(emptyList())
        commentsEmpty.visibility = View.VISIBLE
        btnLike.requestFocus()
        if (mode == Mode.NATIVE) return openNativeComments()
        (commentsEmpty as TextView).setText(R.string.no_comments)
        refreshLikeButton()
        refreshSaveButton()
        bridge.act("openComments")
        bridge.requestComments()
    }

    /** Like / Liked on the panel button, from the current reel's own control. */
    private fun refreshLikeButton() {
        bridge.likeState { liked ->
            (btnLike as TextView).setText(if (liked == true) R.string.btn_liked else R.string.btn_like)
        }
    }

    /** Save / Saved for the reel on screen, read from its own page in the background view. */
    private fun refreshSaveButton() {
        val code = UrlPolicy.reelCode(web.url)
        saveCode = code ?: ""
        if (code == null) {
            btnSave.setText(R.string.btn_save)
            return
        }
        btnSave.text = "\u2026"
        background.save(code, toggle = false)
    }

    private fun toggleSave() {
        // The reel the panel was opened for (reels cannot change while the panel is open); the
        // background page re-checks that it shows exactly this reel before tapping Save.
        val code = saveCode
        if (code.isEmpty()) {
            onActionFailed("save")
            return
        }
        btnSave.text = "\u2026"
        background.save(code, toggle = true)
    }

    private fun openMenu() {
        slideIn(menuPanel, fromRight = false)
        setState(state.copy(panel = Panel.MENU))
        if (mode == Mode.NATIVE) {
            native?.loadCollections(force = false) { if (state.panel == Panel.MENU) renderMenu() }
            renderMenu()
            menuList.scrollToPosition(0)
            menuList.post { menuList.getChildAt(0)?.requestFocus() }
            return
        }
        val stale = SystemClock.uptimeMillis() - collectionsAt > STALE_MS
        if (collectionsState == Load.FAILED || collectionsState == Load.IDLE ||
            (collectionsState == Load.LOADED && (collections.isNullOrEmpty() || stale))
        ) fetchCollections()
        renderMenu()
        menuList.scrollToPosition(0)
        menuList.post { menuList.getChildAt(0)?.requestFocus() }
    }

    private fun closePanel() {
        hidePicker(focus = false)
        when (state.panel) {
            Panel.NONE -> return
            Panel.MENU -> slideOut(menuPanel, toRight = false)
            Panel.COMMENTS -> {
                slideOut(commentsPanel, toRight = true)
                if (mode == Mode.WEB) bridge.act("closeOverlay")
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

    /**
     * Reads the user's collections in the hidden background WebView (the main column keeps playing).
     * Called automatically once Reels is up, and again from the menu when empty, failed or stale.
     */
    private fun fetchCollections(attempt: Int = 0) {
        if (collectionsState == Load.LOADING) return
        if (background.busy) {
            // e.g. the Save button's state read: try again shortly instead of aborting it.
            if (attempt < 10) web.postDelayed({ fetchCollections(attempt + 1) }, 2000)
            return
        }
        val js = "(function(){try{return window.InstaTV?InstaTV.username():''}catch(e){return ''}})()"
        web.evaluateJavascript(js) { r ->
            val user = r?.trim('"') ?: ""
            if (USERNAME.matches(user)) {
                collectionsState = Load.LOADING
                background.loadCollections(user)
            } else if (attempt < 3) {
                web.postDelayed({ fetchCollections(attempt + 1) }, 3000)   // page not ready yet
            } else {
                collectionsState = Load.FAILED
            }
            if (state.panel == Panel.MENU) renderMenu()
        }
    }

    private fun renderMenu() {
        val rows = mutableListOf(
            PanelAdapter.Row(getString(R.string.menu_reels), key = ROW_REELS),
            PanelAdapter.Row(getString(R.string.menu_search), key = ROW_SEARCH),
        )
        val n = native
        // Liked posts play in the native player only; web mode has no Liked card.
        if (mode == Mode.NATIVE && n != null) {
            rows.add(PanelAdapter.Row(getString(R.string.menu_liked), key = ROW_LIKED, thumb = n.likedCover, card = true, icon = R.drawable.heart_cover))
        }
        rows.add(PanelAdapter.Row(getString(if (mode == Mode.NATIVE) R.string.menu_player_native else R.string.menu_player_web), key = ROW_PLAYER))
        rows.add(PanelAdapter.Row(getString(R.string.menu_collections), header = true))
        if (mode == Mode.NATIVE && n != null) {
            val ic = n.collections
            ic?.forEach { rows.add(PanelAdapter.Row(it.name, key = IG_COLLECTION_KEY + it.id, thumb = it.cover, card = true)) }
            when {
                ic == null && n.collectionsLoadingNow ->
                    rows.add(PanelAdapter.Row(getString(R.string.menu_loading_collections), header = true))
                ic == null -> {
                    rows.add(PanelAdapter.Row(getString(R.string.menu_collections_failed), header = true))
                    rows.add(PanelAdapter.Row(getString(R.string.menu_retry), key = ROW_RETRY))
                }
                ic.isEmpty() -> rows.add(PanelAdapter.Row(getString(R.string.no_collections), header = true))
            }
            menuAdapter.submit(rows)
            return
        }
        val c = collections
        if (!c.isNullOrEmpty()) {
            c.forEach { rows.add(PanelAdapter.Row(it.name, key = it.url, thumb = it.cover, card = true)) }
        }
        when {
            collectionsState == Load.LOADING && c.isNullOrEmpty() ->
                rows.add(PanelAdapter.Row(getString(R.string.menu_loading_collections), header = true))
            collectionsState == Load.FAILED && c.isNullOrEmpty() -> {
                rows.add(PanelAdapter.Row(getString(R.string.menu_collections_failed), header = true))
                rows.add(PanelAdapter.Row(getString(R.string.menu_retry), key = ROW_RETRY))
            }
            c.isNullOrEmpty() ->
                rows.add(PanelAdapter.Row(getString(R.string.menu_loading_collections), header = true))
        }
        menuAdapter.submit(rows)
    }

    private fun loadCachedCollections(): List<PageBridge.Collection>? {
        val json = getPreferences(MODE_PRIVATE).getString(PREF_COLLECTIONS, null) ?: return null
        return try {
            PageBridge.parseCollections(json)
        } catch (e: Exception) {
            null
        }
    }

    private fun saveCollections(items: List<PageBridge.Collection>) {
        val arr = org.json.JSONArray()
        items.forEach { arr.put(org.json.JSONObject().put("name", it.name).put("url", it.url)) }
        getPreferences(MODE_PRIVATE).edit().putString(PREF_COLLECTIONS, arr.toString()).apply()
    }

    private fun showToast(text: String) {
        toast?.cancel()
        toast = Toast.makeText(this, text, Toast.LENGTH_SHORT).also { it.show() }
    }

    private fun onMenuRow(row: PanelAdapter.Row) {
        val n = native
        if (mode == Mode.NATIVE && n != null) {
            val key = row.key ?: return
            when {
                key == ROW_REELS -> {
                    closePanel()
                    n.backToFeed()
                }
                key == ROW_SEARCH -> {
                    closePanel()
                    searchFromNative = true
                    enterWeb(SEARCH_URL)
                    setPointer(true)
                }
                key == ROW_PLAYER -> togglePlayer()
                key == ROW_LIKED -> {
                    showToast(getString(R.string.toast_loading_likes))
                    n.playLiked { result ->
                        when (result) {
                            NativeMode.Open.OK -> {
                                toast?.cancel()
                                if (state.panel == Panel.MENU) closePanel()
                            }
                            NativeMode.Open.FAILED -> showToast(getString(R.string.toast_likes_failed))
                            NativeMode.Open.EMPTY -> showToast(getString(R.string.toast_no_likes))
                        }
                    }
                }
                key == ROW_RETRY -> {
                    n.loadCollections(force = true) { if (state.panel == Panel.MENU) renderMenu() }
                    renderMenu()
                }
                key.startsWith(IG_COLLECTION_KEY) -> {
                    val c = n.collections?.firstOrNull { IG_COLLECTION_KEY + it.id == key } ?: return
                    closePanel()
                    showToast(getString(R.string.toast_opening, c.name))
                    n.playCollection(c)
                }
            }
            return
        }
        when (val key = row.key) {
            ROW_PLAYER -> togglePlayer()
            ROW_REELS -> {
                stopPlaylist()
                closePanel()
                web.loadUrl(START_URL)
            }
            ROW_SEARCH -> {
                stopPlaylist()
                closePanel()
                bridge.act("goSearch")
                setPointer(true)
            }
            ROW_RETRY -> {
                collectionsState = Load.IDLE
                fetchCollections()
                renderMenu()
            }
            null -> Unit
            else -> if (UrlPolicy.isInstagramContentUrl(key)) {
                stopPlaylist()
                closePanel()
                if (collectionsState == Load.LOADING) collectionsState = Load.IDLE   // one background job at a time
                playlistLoading = true
                showToast(getString(R.string.toast_opening, row.title))
                background.loadPlaylist(key)
            }
        }
    }

    // ---- "Save to...": the list under the panel buttons switches to the named collections ----

    private fun showPicker() {
        if (state.panel != Panel.COMMENTS) return
        if (!picking) {
            picking = true
            commentsList.adapter = pickAdapter
            commentsEmpty.visibility = View.GONE
        }
        if (mode == Mode.NATIVE) {
            native?.loadCollections(force = false) { if (picking) renderPicker() }
        } else {
            val stale = SystemClock.uptimeMillis() - collectionsAt > STALE_MS
            if (collectionsState == Load.FAILED || collectionsState == Load.IDLE ||
                (collectionsState == Load.LOADED && (collections.isNullOrEmpty() || stale))
            ) fetchCollections()
        }
        renderPicker()
        commentsList.scrollToPosition(0)
        commentsList.post { commentsList.getChildAt(0)?.takeIf { it.isFocusable }?.requestFocus() }
    }

    private fun renderPicker() {
        val n = native
        if (mode == Mode.NATIVE && n != null) {
            val named = n.collections?.filter { !it.all }
            pickAdapter.submit(
                when {
                    !named.isNullOrEmpty() -> named.map { PanelAdapter.Row(it.name, key = IG_COLLECTION_KEY + it.id, thumb = it.cover, card = true) }
                    named == null && n.collectionsLoadingNow -> listOf(PanelAdapter.Row(getString(R.string.menu_loading_collections), header = true))
                    named == null -> listOf(PanelAdapter.Row(getString(R.string.menu_collections_failed), header = true))
                    else -> listOf(PanelAdapter.Row(getString(R.string.no_collections), header = true))
                },
            )
            return
        }
        val named = collections.orEmpty().filter { SaveToPlan.isNamedCollection(it.url) }
        val rows = when {
            named.isNotEmpty() -> named.map { PanelAdapter.Row(it.name, key = it.url, thumb = it.cover, card = true) }
            collectionsState == Load.LOADING || collectionsState == Load.IDLE || collections == null ->
                listOf(PanelAdapter.Row(getString(R.string.menu_loading_collections), header = true))
            collectionsState == Load.FAILED -> listOf(PanelAdapter.Row(getString(R.string.menu_collections_failed), header = true))
            else -> listOf(PanelAdapter.Row(getString(R.string.no_collections), header = true))
        }
        pickAdapter.submit(rows)
    }

    /** Back to the comments list under the buttons; [focus] puts focus on "Save to...". */
    private fun hidePicker(focus: Boolean = true) {
        if (!picking) return
        picking = false
        commentsList.adapter = commentsAdapter
        commentsEmpty.visibility = if (commentsAdapter.itemCount == 0) View.VISIBLE else View.GONE
        if (focus) findViewById<View>(R.id.btnSaveTo).requestFocus()
    }

    private fun onPickRow(row: PanelAdapter.Row) {
        val n = native
        if (mode == Mode.NATIVE && n != null) {
            val key = row.key ?: return
            val c = n.collections?.firstOrNull { !it.all && IG_COLLECTION_KEY + it.id == key } ?: return
            val reel = n.current ?: return
            hidePicker()
            n.saveTo(reel, c) { renderNativeButtons(reel) }
            renderNativeButtons(reel)
            return
        }
        val url = row.key ?: return
        val code = saveCode   // the reel the panel was opened for
        hidePicker()
        if (code.isEmpty() || !SaveToPlan.isNamedCollection(url)) {
            showToast(getString(R.string.toast_save_to_failed, row.title))
            return
        }
        if (background.savingTo) {
            showToast(getString(R.string.toast_save_to_busy))
            return
        }
        showToast(getString(R.string.toast_saving_to, row.title))
        background.saveToCollection(code, url, row.title)
    }

    /** OK on a comment likes / unlikes it through Instagram's own control. */
    private fun onCommentRow(row: PanelAdapter.Row) {
        val i = row.key?.removePrefix(COMMENT_KEY)?.toIntOrNull() ?: return
        if (mode == Mode.NATIVE) {
            val c = nativeComments.getOrNull(i) ?: return
            native?.toggleCommentLike(c) { renderNativeComments() }
            renderNativeComments()
            return
        }
        bridge.likeComment(i)
    }

    // ---- native panel ----

    private fun openNativeComments() {
        val n = native ?: return
        val reel = n.current
        nativeComments = emptyList()
        val empty = commentsEmpty as TextView
        empty.setText(R.string.loading_comments)
        if (reel == null) {
            empty.setText(R.string.no_comments)
            return
        }
        renderNativeButtons(reel)
        n.loadComments(reel) { list ->
            if (state.panel != Panel.COMMENTS || n.current?.pk != reel.pk) return@loadComments
            if (list == null) {
                empty.setText(R.string.comments_failed)
                return@loadComments
            }
            nativeComments = list
            android.util.Log.i("InstaTV-Native", "comments ${reel.code}: ${list.size} rows, caption=${list.any { it.caption }}, gifs=${list.count { it.media != null }}")
            renderNativeComments()
        }
    }

    private fun renderNativeComments() {
        if (state.panel != Panel.COMMENTS) return
        val rows = nativeComments.mapIndexed { i, c ->
            if (c.caption) {
                PanelAdapter.Row(c.user.ifEmpty { " " } + "  \u00b7  " + getString(R.string.caption), c.text, subtle = true)
            } else {
                val heart = if (c.liked) "\u2665" else "\u2661"
                val title = c.user.ifEmpty { " " } + "   " + heart + (if (c.likeCount > 0) " " + formatCount(c.likeCount) else "")
                PanelAdapter.Row(title, c.text, key = COMMENT_KEY + i, media = c.media)
            }
        }
        commentsAdapter.submit(rows)
        if (!picking) {
            commentsEmpty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
            if (rows.isEmpty()) (commentsEmpty as TextView).setText(R.string.no_comments)
        }
    }

    private fun renderNativeButtons(reel: Reel) {
        if (native?.current?.pk != reel.pk) return
        (btnLike as TextView).text = getString(if (reel.liked) R.string.btn_liked else R.string.btn_like) +
            (if (reel.likeCount > 0) "  " + formatCount(reel.likeCount) else "")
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

    private fun formatCount(n: Int): String = when {
        n >= 1_000_000 -> String.format(java.util.Locale.US, "%.1fM", n / 1_000_000f)
        n >= 10_000 -> "${n / 1000}K"
        else -> String.format(java.util.Locale.US, "%,d", n)
    }

    private fun stopPlaylist() {
        playlist = null
        playlistLoading = false
    }

    private fun pageBack() {
        if (searchFromNative) {
            leaveSearch()
        } else if (playlist != null || playlistLoading) {
            stopPlaylist()
            web.loadUrl(START_URL)
        } else if (web.canGoBack()) {
            web.goBack()
        } else {
            finish()
        }
    }

    // ---- PageBridge.Listener (main thread) ----

    override fun onComments(items: List<PageBridge.Comment>) {
        if (state.panel != Panel.COMMENTS) return
        commentsAdapter.submit(
            items.mapIndexed { i, c ->
                if (!c.likeable) {
                    // The caption: shown first and distinct, never likeable from here.
                    PanelAdapter.Row(c.user.ifEmpty { " " } + "  \u00b7  " + getString(R.string.caption), c.text, media = c.media, subtle = true)
                } else {
                    val heart = if (c.liked) "\u2665" else "\u2661"
                    val title = (c.user.ifEmpty { " " }) + "   " + heart + (if (c.likes.isNotEmpty()) " " + c.likes else "")
                    PanelAdapter.Row(title, c.text, key = COMMENT_KEY + i, media = c.media)
                }
            },
        )
        commentsEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
    }

    override fun onCollections(items: List<PageBridge.Collection>) = Unit   // read by BackgroundPage only

    override fun onPlaylist(urls: List<String>) = Unit                       // read by BackgroundPage only

    /**
     * Auto-advance: the page reports each time the current video wraps around. Only when nothing
     * is open and the user is not pointing; otherwise the reel just loops. Playlists stop at the end.
     */
    override fun onVideoEnded() {
        if (background.savingTo) return   // the reel being saved stays on screen until the job is done
        if (state.panel != Panel.NONE || state.pointer || !UrlPolicy.isVideoPage(web.url)) return
        val now = SystemClock.uptimeMillis()
        if (now - lastAdvance < MIN_ADVANCE_GAP_MS) return
        lastAdvance = now
        val p = playlist
        if (p != null) p.next()?.let { web.loadUrl(it) } else if (!playlistLoading) stepReel(next = true)
    }

    // ---- BackgroundPage.Listener (main thread) ----

    override fun onBackgroundCollections(items: List<PageBridge.Collection>) {
        collections = items
        collectionsState = Load.LOADED
        collectionsAt = SystemClock.uptimeMillis()
        saveCollections(items)
        if (state.panel == Panel.MENU) renderMenu()
        if (picking) renderPicker()
    }

    override fun onBackgroundPlaylist(urls: List<String>) {
        if (!playlistLoading) return
        playlistLoading = false
        val p = Playlist(urls)
        playlist = p
        p.current?.let { web.loadUrl(it) }
    }

    override fun onBackgroundSave(code: String, ok: Boolean, saved: Boolean, toggled: Boolean) {
        val stillHere = code == saveCode
        if (stillHere) btnSave.setText(if (ok && saved) R.string.btn_saved else R.string.btn_save)
        when {
            !ok -> if (toggled) onActionFailed("save")
            toggled -> showToast(getString(if (saved) R.string.toast_saved else R.string.toast_unsaved))
        }
    }

    override fun onBackgroundSaveTo(code: String, name: String, ok: Boolean, saved: Boolean) {
        if (code == saveCode && saved) btnSave.setText(R.string.btn_saved)
        showToast(getString(if (ok) R.string.toast_saved_to else R.string.toast_save_to_failed, name))
    }

    override fun onBackgroundFailed(job: String) {
        when (job) {
            "collections" -> {
                collectionsState = Load.FAILED
                if (state.panel == Panel.MENU) renderMenu()
                if (picking) renderPicker()
            }
            "playlist" -> if (playlistLoading) {
                playlistLoading = false
                onActionFailed("playlist")
            }
        }
    }

    override fun onActionFailed(name: String) {
        when (name) {
            "collections" -> {
                collectionsState = Load.FAILED
                if (state.panel == Panel.MENU) renderMenu()
            }
        }
        showToast(getString(R.string.toast_not_found, PageBridge.label(name)))
    }

    // ---- lifecycle ----

    override fun onStart() {
        super.onStart()
        if (mode == Mode.NATIVE) native?.start()
    }

    override fun onStop() {
        native?.stop()   // players and decoders are freed; onStart resumes at the same reel
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        if (mode == Mode.WEB) web.onResume()
        ambient.start()
    }

    override fun onPause() {
        CookieManager.getInstance().flush()
        ambient.stop()
        web.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        native?.destroy()
        api?.destroy()
        background.destroy()
        web.destroy()
        super.onDestroy()
    }

    private companion object {
        const val START_URL = "https://www.instagram.com/reels/"
        const val USER_AGENT = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/157.0.0.0 Mobile Safari/537.36"
        const val ROW_REELS = "row:reels"
        const val ROW_SEARCH = "row:search"
        const val ROW_RETRY = "row:retry"
        const val ROW_LIKED = "row:liked"
        const val ROW_PLAYER = "row:player"
        const val IG_COLLECTION_KEY = "igc:"
        const val PREF_PLAYER = "player"
        const val PLAYER_NATIVE = "native"
        const val PLAYER_WEB = "web"
        const val SEARCH_URL = "https://www.instagram.com/explore/search/"
        const val COMMENT_KEY = "comment:"
        const val AUTO_FETCH_DELAY_MS = 4000L
        const val STALE_MS = 5 * 60_000L
        const val MIN_ADVANCE_GAP_MS = 2500L
        const val HOLD_STEP_MS = 900L
        const val PREF_COLLECTIONS = "collections"
        const val HINT_MS = 4000L
        const val REEL_CHANGE_HOLD_MS = 1200L   // the glow pauses while the page swaps reels
        val USERNAME = Regex("^[A-Za-z0-9._]{1,30}$")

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
