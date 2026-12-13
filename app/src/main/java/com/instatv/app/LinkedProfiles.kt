package com.instatv.app

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import org.json.JSONArray
import org.json.JSONObject

/** Read only the account chooser Instagram provides for this signed-in browser.
 * No page UI or JavaScript bridge is exposed. Selecting a row requires explicit remote input. */
class LinkedProfiles(
    private val host: FrameLayout,
    private val profiles: TvProfiles,
    private val result: (List<String>?) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private var page: WebView? = null
    private var accounts: List<String>? = null
    private var attempts = 0
    private var switched = false
    private val expired = Runnable { destroy(); result(null) }

    @SuppressLint("SetJavaScriptEnabled")
    fun start() {
        val view = WebView(host.context)
        page = view
        profiles.bind(view)
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowContentAccess = false
            allowFileAccess = false
            mediaPlaybackRequiresUserGesture = true
            loadsImagesAutomatically = false
            useWideViewPort = true
            userAgentString = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/138.0.0.0 Safari/537.36"
        }
        view.alpha = 0f
        view.isFocusable = false
        view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                !UrlPolicy.isInstagramContentUrl(request.url.toString())

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                if (page === view) expired.run()
                return true
            }
        }
        val density = host.resources.displayMetrics.density
        host.addView(view, 0, FrameLayout.LayoutParams((1280 * density).toInt(), (760 * density).toInt()))
        view.loadUrl("https://www.instagram.com/")
        main.postDelayed(expired, 18_000)
        main.postDelayed(::read, 1200)
    }

    private fun read() {
        val view = page ?: return
        if (view.url?.substringBefore('?') != "https://www.instagram.com/") {
            main.postDelayed(::read, 700)
            return
        }
        val script = if (switched) ROWS + "return rows.map(r=>r.name);})()" else OPEN
        view.evaluateJavascript(script) { raw ->
            if (page !== view) return@evaluateJavascript
            if (!switched) {
                switched = raw == "true"
            } else if (raw.startsWith("[")) {
                val array = JSONArray(raw)
                val names = (0 until minOf(10, array.length())).map { array.optString(it) }.distinct()
                if (names.isNotEmpty() || ++attempts >= 5) {
                    main.removeCallbacks(expired)
                    accounts = names
                    if (names.isEmpty()) destroy()
                    result(names)
                    return@evaluateJavascript
                }
            }
            main.postDelayed(::read, 700)
        }
    }

    fun select(name: String, done: (Boolean) -> Unit) {
        val view = page
        if (view == null || accounts?.contains(name) != true || view.url?.substringBefore('?') != "https://www.instagram.com/") {
            done(false)
            return
        }
        accounts = null
        val before = profiles.owner()
        if (before == null) return done(false)
        val script = ROWS + "const choice=rows.filter(r=>r.name===" + JSONObject.quote(name) +
            ");if(choice.length!==1)return false;choice[0].button.click();return true;})()"
        view.evaluateJavascript(script) { raw ->
            if (page !== view) return@evaluateJavascript
            if (raw != "true") return@evaluateJavascript done(false)
            var checks = 24
            fun check() {
                if (page !== view) return
                val owner = profiles.owner()
                if (owner != null && owner != before && profiles.signedIn()) done(true)
                else if (--checks <= 0) done(false)
                else main.postDelayed(::check, 500)
            }
            check()
        }
    }

    fun destroy() {
        main.removeCallbacksAndMessages(null)
        val view = page ?: return
        page = null
        host.removeView(view)
        view.destroy()
    }

    private companion object {
        const val OPEN = """(function(){
            if(location.origin!=='https://www.instagram.com'||location.pathname!=='/')return false;
            const buttons=Array.from(document.querySelectorAll('button,[role="button"]'));
            const choices=buttons.filter(b=>b.getBoundingClientRect().width && b.innerText.trim()==='Switch' && !b.closest('article'));
            if(choices.length!==1)return false;
            choices[0].click();return true;
        })()"""

        const val ROWS = """(function(){
            if(location.origin!=='https://www.instagram.com'||location.pathname!=='/')return null;
            const dialog=document.querySelector('[role="dialog"]');
            if(!dialog)return null;
            const rows=[];
            for(const button of dialog.querySelectorAll('button,[role="button"],[role="radio"]')){
                if(!button.getBoundingClientRect().width || !button.querySelector('img') ||
                   button.getAttribute('aria-checked')==='true'||button.getAttribute('aria-disabled')==='true')continue;
                const name=button.innerText.trim().split(/\n/)[0].trim().replace(/^@/,'');
                if(/^[A-Za-z0-9._]{1,30}$/.test(name))rows.push({name,button});
            }
        """
    }
}
