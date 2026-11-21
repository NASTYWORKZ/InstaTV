package com.instatv.app

import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/** Wiring only: keys -> KeyRouter -> Action -> bridge / panels / pointer. */
class MainActivity : AppCompatActivity(), PageBridge.Listener {

    private lateinit var web: WebView
    private lateinit var bridge: PageBridge
    private lateinit var pointer: PointerController
    private lateinit var menuPanel: View
    private lateinit var commentsPanel: View
    private lateinit var menuList: RecyclerView
    private lateinit var commentsEmpty: View
    private lateinit var btnLike: View
    private lateinit var legend: TextView
    private lateinit var imm: InputMethodManager

    private val menuAdapter = PanelAdapter(::onMenuRow)
    private val commentsAdapter = PanelAdapter()

    private var state = UiState()
    private var playlist: Playlist? = null
    private var collectionPending = false     // a collection page is loading; ask for its links when it finishes
    private var playlistRequested = false     // accept exactly one onPlaylist reply
    private var collections: List<PageBridge.Collection>? = null   // null = loading
    private var collectionsRequested = false

    private var okDown = false
    private var okLongFired = false
    private var textEntryLeft = false
    private var toast: Toast? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            WebView.setWebContentsDebuggingEnabled(true)
        }
        setContentView(R.layout.activity_main)
        imm = getSystemService(InputMethodManager::class.java)

        web = findViewById(R.id.web)
        menuPanel = findViewById(R.id.menuPanel)
        commentsPanel = findViewById(R.id.commentsPanel)
        menuList = findViewById(R.id.menuList)
        commentsEmpty = findViewById(R.id.commentsEmpty)
        btnLike = findViewById(R.id.btnLike)
        legend = findViewById(R.id.legend)

        menuList.layoutManager = LinearLayoutManager(this)
        menuList.adapter = menuAdapter
        findViewById<RecyclerView>(R.id.commentsList).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = commentsAdapter
        }
        btnLike.setOnClickListener { bridge.act("like") }
        findViewById<View>(R.id.btnSave).setOnClickListener { bridge.act("save") }
        findViewById<View>(R.id.btnSaveTo).setOnClickListener { bridge.act("saveToCollection") }

        setupWebView()
        bridge = PageBridge(web, this)
        pointer = PointerController(findViewById(R.id.cursor), web)
        setState(UiState())
        web.loadUrl(START_URL)
    }

    private fun setupWebView() {
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            userAgentString = USER_AGENT
            allowFileAccess = false
            allowContentAccess = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
        }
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
                if (isInstagramPage(url)) bridge.inject()
                if (collectionPending) {
                    collectionPending = false
                    playlistRequested = true
                    bridge.requestPlaylist()
                }
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                if (isInstagramPage(url)) bridge.inject()
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                recreate()
                return true
            }
        }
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
            if (event.action == KeyEvent.ACTION_UP) leaveTextEntry()
            return true
        }
        val code = event.keyCode
        if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER ||
            code == KeyEvent.KEYCODE_NUMPAD_ENTER
        ) return handleOk(event)

        val key = KEYS[code] ?: return super.dispatchKeyEvent(event)
        val action = KeyRouter.route(state, key)
        if (action == Action.PANEL_NAV) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN &&
            (event.repeatCount == 0 || action == Action.POINTER_MOVE)
        ) perform(action, key)
        return true
    }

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
        when (action) {
            Action.NEXT_REEL -> {
                val p = playlist
                if (p != null) p.next()?.let { web.loadUrl(it) } else bridge.act("next")
            }
            Action.PREV_REEL -> {
                val p = playlist
                if (p != null) p.prev()?.let { web.loadUrl(it) } else bridge.act("prev")
            }
            Action.TOGGLE_PLAY -> bridge.act("togglePlay")
            Action.OPEN_COMMENTS -> openComments()
            Action.OPEN_MENU -> openMenu()
            Action.CLOSE_PANEL -> closePanel()
            Action.PANEL_NAV -> currentFocus?.performClick()   // only OK reaches here; D-pad goes to super
            Action.POINTER_MOVE -> pointer.move(key)
            Action.POINTER_CLICK -> {
                textEntryLeft = false
                pointer.click()
            }
            Action.TOGGLE_POINTER -> setPointer(!state.pointer)
            Action.PAGE_BACK -> pageBack()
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
        state = s
        legend.setText(
            when {
                s.pointer -> R.string.legend_pointer
                s.panel != Panel.NONE -> R.string.legend_panel
                else -> R.string.legend_none
            },
        )
    }

    private fun setPointer(on: Boolean) {
        if (on) closePanel()
        web.isFocusable = on
        web.isFocusableInTouchMode = on
        if (!on) imm.hideSoftInputFromWindow(web.windowToken, 0)
        textEntryLeft = false
        pointer.enabled = on
        setState(state.copy(pointer = on))
    }

    private fun openComments() {
        slideIn(commentsPanel, fromRight = true)
        setState(state.copy(panel = Panel.COMMENTS))
        commentsAdapter.submit(emptyList())
        commentsEmpty.visibility = View.VISIBLE
        btnLike.requestFocus()
        bridge.act("openComments")
        bridge.requestComments()
    }

    private fun openMenu() {
        slideIn(menuPanel, fromRight = false)
        setState(state.copy(panel = Panel.MENU))
        if (!collectionsRequested) requestCollections() else renderMenu()
        menuList.scrollToPosition(0)
        menuList.post { menuList.getChildAt(0)?.requestFocus() }
    }

    private fun closePanel() {
        when (state.panel) {
            Panel.NONE -> return
            Panel.MENU -> slideOut(menuPanel, toRight = false)
            Panel.COMMENTS -> {
                slideOut(commentsPanel, toRight = true)
                bridge.act("closeOverlay")
            }
        }
        setState(state.copy(panel = Panel.NONE))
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

    private fun requestCollections() {
        collectionsRequested = true
        collections = null
        renderMenu()
        bridge.requestCollections()
    }

    private fun renderMenu() {
        val rows = mutableListOf(
            PanelAdapter.Row(getString(R.string.menu_reels), key = ROW_REELS),
            PanelAdapter.Row(getString(R.string.menu_search), key = ROW_SEARCH),
            PanelAdapter.Row(getString(R.string.menu_collections), header = true),
            PanelAdapter.Row(getString(R.string.menu_refresh), key = ROW_REFRESH),
        )
        val c = collections
        when {
            c == null -> rows.add(PanelAdapter.Row(getString(R.string.menu_loading), header = true))
            c.isEmpty() -> rows.add(PanelAdapter.Row(getString(R.string.menu_no_collections), header = true))
            else -> c.forEach { rows.add(PanelAdapter.Row(it.name, key = it.url)) }
        }
        menuAdapter.submit(rows)
    }

    private fun onMenuRow(row: PanelAdapter.Row) {
        when (val key = row.key) {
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
            ROW_REFRESH -> requestCollections()
            null -> Unit
            else -> if (UrlPolicy.isInstagramContentUrl(key)) {
                stopPlaylist()
                closePanel()
                collectionPending = true
                web.loadUrl(key)
            }
        }
    }

    private fun stopPlaylist() {
        playlist = null
        collectionPending = false
        playlistRequested = false
    }

    private fun pageBack() {
        if (playlist != null || collectionPending) {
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
            items.map { if (it.user.isEmpty()) PanelAdapter.Row(it.text) else PanelAdapter.Row(it.user, it.text) },
        )
        commentsEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
    }

    override fun onCollections(items: List<PageBridge.Collection>) {
        collections = items
        if (items.isEmpty()) collectionsRequested = false   // try again on next open
        renderMenu()
    }

    override fun onPlaylist(urls: List<String>) {
        if (!playlistRequested) return
        playlistRequested = false
        if (urls.isEmpty()) {
            onActionFailed("playlist")
            return
        }
        val p = Playlist(urls)
        playlist = p
        p.current?.let { web.loadUrl(it) }
    }

    override fun onActionFailed(name: String) {
        when (name) {
            "playlist" -> playlistRequested = false
            "collections" -> {
                collectionsRequested = false
                collections = emptyList()
                renderMenu()
            }
        }
        toast?.cancel()
        toast = Toast.makeText(this, getString(R.string.toast_not_found, PageBridge.label(name)), Toast.LENGTH_SHORT)
            .also { it.show() }
    }

    // ---- lifecycle ----

    override fun onResume() {
        super.onResume()
        web.onResume()
    }

    override fun onPause() {
        CookieManager.getInstance().flush()
        web.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }

    private companion object {
        const val START_URL = "https://www.instagram.com/reels/"
        const val USER_AGENT = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/142.0.0.0 Mobile Safari/537.36"
        const val ROW_REELS = "row:reels"
        const val ROW_SEARCH = "row:search"
        const val ROW_REFRESH = "row:refresh"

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
