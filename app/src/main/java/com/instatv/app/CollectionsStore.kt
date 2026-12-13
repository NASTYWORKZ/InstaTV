package com.instatv.app

import android.content.SharedPreferences
import android.os.SystemClock

/**
 * Web mode's list of the user's collections: its load state, the last list read in the hidden
 * background page, and its cache in [prefs] (shown at once on the next launch). The activity
 * renders the menu / picker from [items] and [load]; [onChanged] asks it to re-render.
 */
class CollectionsStore(
    private val prefs: SharedPreferences,
    private val postDelayed: (Long, () -> Unit) -> Unit,
    /** Asks the main page for the logged-in username; the reply is the raw JS result. */
    private val askUsername: ((String?) -> Unit) -> Unit,
    /** The background page is running a job (must not create the page). */
    private val backgroundBusy: () -> Boolean,
    private val loadInBackground: (String) -> Unit,
    private val onChanged: () -> Unit,
) {
    enum class Load { IDLE, LOADING, LOADED, FAILED }

    var load = Load.IDLE
        private set
    private var loadedAt = 0L                 // uptime of the last successful load

    /** null = never loaded. */
    var items: List<PageBridge.Collection>? = loadCached()
        private set

    /** From the menu / picker: reads the list again when empty, failed or stale. */
    fun fetchIfNeeded() {
        if (needsFetch(load, items, SystemClock.uptimeMillis() - loadedAt)) fetch()
    }

    /**
     * Reads the user's collections in the hidden background WebView (the main column keeps playing).
     * Called automatically once Reels is up, and again from the menu when empty, failed or stale.
     */
    fun fetch(attempt: Int = 0) {
        if (load == Load.LOADING) return
        if (backgroundBusy()) {
            // e.g. the Save button's state read: try again shortly instead of aborting it.
            if (attempt < 10) postDelayed(2000) { fetch(attempt + 1) }
            else onFailed()   // gave up: show Retry instead of "Loading" forever
            return
        }
        askUsername { r ->
            val user = r?.trim('"') ?: ""
            if (USERNAME.matches(user)) {
                load = Load.LOADING
                loadInBackground(user)
            } else if (attempt < 3) {
                postDelayed(3000) { fetch(attempt + 1) }   // page not ready yet
            } else {
                load = Load.FAILED
            }
            onChanged()
        }
    }

    /** Menu row "Retry". */
    fun retry() {
        load = Load.IDLE
        fetch()
    }

    /** A playlist load starts: one background job at a time. */
    fun yieldToPlaylist() {
        if (load == Load.LOADING) load = Load.IDLE
    }

    fun onLoaded(list: List<PageBridge.Collection>) {
        items = list
        load = Load.LOADED
        loadedAt = SystemClock.uptimeMillis()
        save(list)
        onChanged()
    }

    fun onFailed() {
        load = Load.FAILED
        onChanged()
    }

    /** Marks the load failed without [onChanged] (the caller re-renders what it needs). */
    fun markFailed() {
        load = Load.FAILED
    }

    private fun loadCached(): List<PageBridge.Collection>? {
        val json = prefs.getString(PREF_COLLECTIONS, null) ?: return null
        return try {
            PageBridge.parseCollections(json)
        } catch (e: Exception) {
            null
        }
    }

    private fun save(list: List<PageBridge.Collection>) {
        val arr = org.json.JSONArray()
        list.forEach { arr.put(org.json.JSONObject().put("name", it.name).put("url", it.url)) }
        prefs.edit().putString(PREF_COLLECTIONS, arr.toString()).apply()
    }

    companion object {
        const val STALE_MS = 5 * 60_000L
        private const val PREF_COLLECTIONS = "collections"
        private val USERNAME = Regex("^[A-Za-z0-9._]{1,30}$")

        /** Whether the menu / picker should read the list again, [ageMs] after the last successful load. */
        fun needsFetch(load: Load, items: List<PageBridge.Collection>?, ageMs: Long): Boolean =
            load == Load.FAILED || load == Load.IDLE ||
                (load == Load.LOADED && (items.isNullOrEmpty() || ageMs > STALE_MS))
    }
}
