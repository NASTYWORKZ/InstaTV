package com.instatv.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.widget.FrameLayout
import androidx.media3.common.util.UnstableApi

/**
 * Native mode: reels from [IgApi] played by [NativePlayer]. Owns the reels feed and (while one is
 * open) a collection's list, their paced pagination, auto-advance, skip-on-error, and the panel's
 * data actions (comments, Like, Save, Save to..., comment Like).
 */
@UnstableApi
class NativeMode(
    context: Context,
    private val api: IgApi,
    host: FrameLayout,
    column: ColumnGeometry,
    lowEnd: Boolean,
    userAgent: String,
    private val ui: Ui,
) : NativePlayer.Listener {

    interface Ui {
        fun onSpinner(show: Boolean)
        fun onReelShown(reel: Reel)
        fun onVideoReady()
        fun onWatched(reel: Reel, position: Long)
        fun onConfirmation(message: String)
        fun online(): Boolean
        fun onToast(text: String)
        /** The reel should loop instead of advancing (a panel is open, pointer mode, ...). */
        fun loopWanted(): Boolean
        fun string(id: Int, vararg args: Any): String
    }

    private val main = Handler(Looper.getMainLooper())
    private val player = NativePlayer(context, host, column, lowEnd, userAgent, this)
    private val feed = FeedQueue<Reel>({ it.pk })
    private var collQueue: FeedQueue<Reel>? = null
    private val q: FeedQueue<Reel> get() = collQueue ?: feed

    var collection: IgCollection? = null
        private set
    /** A playlist (collection or liked posts) is playing instead of the reels feed. */
    val inCollection: Boolean get() = collQueue != null
    private var likedList = false             // the playlist is the liked posts
    private var likedGen = 0                  // cancels a pending [playLiked]

    private var started = false
    private val resume = ResumePoint()        // where playback stopped (onStop), for the same reel only
    private var feedResumeIndex = 0
    private var feedResumeAt = 0L
    private var keyAt = 0L                    // uptime of the key press that changed the reel
    private var timing = false
    private var timingPlay = false
    private var advancedFor: String? = null
    private val errorStreak = ErrorStreak()
    private var waitingForMore = false
    private var showStart = 0L                // start position of the last [show]
    private var renewedPk: String? = null     // reel whose expired video URLs were read again (once per reel)
    private var renewing: Any? = null         // token of the pending renewal; [cancelRenew] drops it
    private var staleDropped = false          // the feed's queue was dropped for expired URLs (until a reel plays)

    var collections: List<IgCollection>? = null
        private set
    private var collectionsAt = 0L
    private var collectionsLoading = false
    private val collectionsWaiters = ArrayList<() -> Unit>()

    private var comments: List<Comment> = emptyList()
    private var commentsFor = ""

    val current: Reel? get() = q.current
    val surface get() = player.surface
    val hasVideo: Boolean get() = started && player.currentReady
    val playing: Boolean get() = player.playing

    fun setQuality(quality: VideoQuality) = player.setQuality(quality)
    val positionMs get() = player.positionMs()
    val durationMs get() = player.durationMs().takeIf { it > 0 } ?: (current?.durationMs ?: 0L)
    fun seekBy(delta: Long) {
        if (durationMs > 0) player.seekTo((positionMs + delta).coerceIn(0L, durationMs - 1))
    }
    private var creator: String? = null
    private var replay = false
    private var watched: Reel? = null
    private var restoring = false
    private var reconnect: Runnable? = null
    private val mutations = mutableSetOf<String>()

    fun checkpoint() {
        val item = watched ?: return
        if (started && item === current && player.currentReady) ui.onWatched(item, positionMs)
    }

    fun playCreator(id: String) {
        likedGen++
        enterList(FeedQueue({ it.pk }, prefetchAt = 1, minGapMs = LIST_GAP_MS), null, false)
        creator = id
        ui.onSpinner(true)
        maybeFetch()
    }

    fun playHistory(item: Watched, automatic: Boolean = false) {
        val gen = ++likedGen
        restoring = true
        ui.onSpinner(true)
        api.reelInfo(item.pk) { fresh ->
            if (gen != likedGen) return@reelInfo
            restoring = false
            ui.onSpinner(false)
            if (fresh == null || fresh.pk != item.pk) {
                if (!automatic && !api.refused) ui.onToast(ui.string(R.string.toast_reel_failed))
                maybeFetch()
                return@reelInfo
            }
            if (automatic && !inCollection && feed.size == 0 && !feed.loading) {
                feed.seed(fresh)
            } else {
                val list = FeedQueue<Reel>({ it.pk })
                list.append(Page(listOf(fresh), null, false))
                enterList(list, null, false)
                replay = true
            }
            val start = item.startAt(fresh.durationMs)
            if (started) { show(fresh, start); player.playing = true } else resume.save(fresh.pk, start)
            maybeFetch()
        }
    }

    // ---- lifecycle ----

    /** Builds the players again (onStart / entering native mode) and plays the current reel. */
    fun start(continueFrom: Watched? = null) {
        if (started || api.refused) return
        started = true
        markKey(SystemClock.uptimeMillis())   // logs start / resume-to-playing time too
        if (continueFrom != null && q.current == null) return playHistory(continueFrom, automatic = true)
        val r = q.current
        if (r != null) show(r, resume.positionFor(r.pk))
        else if (!q.hasMore && inCollection) {
            ui.onToast(ui.string(R.string.toast_no_reels))
            backToFeed()
            return
        } else ui.onSpinner(true)
        maybeFetch()
    }

    /** Frees the players (onStop / leaving native mode); [start] resumes at the same reel and time. */
    fun stop() {
        if (!started) return
        checkpoint()
        started = false
        resume.save(q.current?.pk, player.positionMs())
        cancelRenew()
        player.release()
        main.removeCallbacksAndMessages(null)
        ui.onSpinner(false)
    }

    // ---- remote ----

    fun next(fromKey: Boolean = true, keyTime: Long = SystemClock.uptimeMillis()) {
        if (fromKey) markKey(keyTime)
        if (restoring) return
        if (replay) { backToFeed(); return }
        checkpoint()
        val r = q.next()
        if (r != null) {
            show(r)
        } else if (q.hasMore) {
            waitingForMore = true
            ui.onSpinner(true)
        } else if (!fromKey) {
            if (player.currentFailed) {
                // end of a list on a reel that failed: nothing to loop or skip to
                ui.onSpinner(false)
                ui.onToast(ui.string(R.string.toast_reel_failed))
            } else {
                player.restart()   // end of a list: keep looping the last one
            }
        }
        maybeFetch()
    }

    fun prev(keyTime: Long = SystemClock.uptimeMillis()) {
        markKey(keyTime)
        checkpoint()
        q.prev()?.let { show(it) }
    }

    fun togglePlay() {
        player.playing = !player.playing
    }

    private fun markKey(t: Long) {
        keyAt = t
        timing = true
        timingPlay = true
    }

    private fun show(r: Reel, startMs: Long = 0) {
        if (!started) return
        reconnect?.let { main.removeCallbacks(it) }
        reconnect = null
        waitingForMore = false
        if (watched?.pk != r.pk) watched = null
        cancelRenew()
        advancedFor = null
        showStart = startMs
        val instant = player.show(r, startMs)
        Log.i(TAG, "show ${q.index} ${r.code} instant=$instant")
        if (instant) {
            ui.onVideoReady()
            // A prepared slot may report onPlaying synchronously during show().
            if (player.playing) watched = r
            logSwitch("prepared")
            main.removeCallbacks(preloadNext)
            main.postDelayed(preloadNext, PRELOAD_DELAY_MS)
        }
        ui.onReelShown(r)
    }

    private fun logSwitch(how: String) {
        if (!timing) return
        timing = false
        Log.i(TIMING_TAG, "switch ${SystemClock.uptimeMillis() - keyAt} ms ($how) index=${q.index}")
    }

    private val preloadNext = Runnable { if (started) player.preload(q.peek(1)) }

    // ---- collections as playlists ----

    fun playCollection(c: IgCollection) {
        likedGen++
        enterList(FeedQueue({ it.pk }, minGapMs = LIST_GAP_MS), c, liked = false)
        ui.onSpinner(true)
        maybeFetch()
    }

    private fun enterList(queue: FeedQueue<Reel>, c: IgCollection?, liked: Boolean) {
        checkpoint()
        api.cancelProfile()
        replay = false
        creator = null
        restoring = false
        if (!inCollection) {
            feedResumeIndex = feed.index
            feedResumeAt = player.positionMs()
        }
        if (started) player.playing = false
        cancelRenew()
        collQueue = queue
        collection = c
        likedList = liked
        waitingForMore = false
        player.clearSpare()
    }

    enum class Open { OK, FAILED, EMPTY }

    /** Thumbnail of the newest liked video seen so far (the menu card's cover). */
    var likedCover: String? = null
        private set

    /**
     * The user's liked posts (newest first) as a playlist. Unlike a collection, the current list keeps
     * playing until the first playable video is in: [done] gets OK once it plays, otherwise FAILED /
     * EMPTY and nothing changes. Photo-only pages are skipped with the usual pacing (one request at a
     * time, [LIST_GAP_MS] apart, two pages without anything new end the list).
     */
    fun playLiked(done: (Open) -> Unit) {
        restoring = false
        val gen = ++likedGen
        val queue = FeedQueue<Reel>({ it.pk }, minGapMs = LIST_GAP_MS)
        fun step() {
            if (gen != likedGen) return
            if (!started || restoring || api.refused) return done(Open.FAILED)
            api.likedItems(queue.begin(SystemClock.uptimeMillis())) { page ->
                if (gen != likedGen) return@likedItems
                if (page == null) {
                    queue.failed()
                    return@likedItems done(Open.FAILED)
                }
                queue.append(page)
                val first = queue.current
                when {
                    first != null -> {
                        likedCover = first.thumb ?: likedCover
                        enterList(queue, null, liked = true)
                        show(first)
                        player.playing = true
                        maybeFetch()
                        done(Open.OK)
                    }
                    queue.hasMore -> main.postDelayed({ step() }, LIST_GAP_MS)
                    else -> done(Open.EMPTY)
                }
            }
        }
        step()
    }

    /** Back from a collection to the reels feed, at the reel and time it was left. */
    fun backToFeed(): Boolean {
        likedGen++
        restoring = false
        if (!inCollection) return false
        checkpoint()
        api.cancelProfile()
        replay = false
        creator = null
        cancelRenew()
        collQueue = null
        collection = null
        likedList = false
        waitingForMore = false
        player.clearSpare()
        feed.moveTo(feedResumeIndex)
        val r = feed.current
        if (r != null) { show(r, feedResumeAt); player.playing = true } else { player.release(); ui.onSpinner(true) }
        maybeFetch()
        return true
    }

    // ---- pagination ----

    private val fetchCheck = Runnable { maybeFetch() }

    private fun maybeFetch() {
        if (!started || restoring || api.refused) return
        val queue = q
        val now = SystemClock.uptimeMillis()
        if (!queue.needsMore(now)) {
            if (!queue.loading && queue.hasMore && queue.remaining <= (if (creator != null) 1 else PREFETCH_AT)) {
                main.removeCallbacks(fetchCheck)
                main.postDelayed(fetchCheck, 2_100)
            }
            return
        }
        val cursor = queue.begin(now)
        val c = collection
        val done: (Page<Reel>?) -> Unit = { page -> onPage(queue, page) }
        when {
            creator != null -> api.userReels(creator!!, cursor, done)
            likedList -> api.likedItems(cursor, done)
            c != null -> api.collectionItems(c, cursor, done)
            else -> api.feed(cursor, queue.lastKeys, done)
        }
    }

    private fun onPage(queue: FeedQueue<Reel>, page: Page<Reel>?) {
        // The same feed can become active again while its request is in flight.
        if (queue !== q || !started) {
            if (page == null) queue.failed() else queue.append(page)
            return
        }
        if (page == null) {
            queue.failed()
            if (creator != null && queue.current == null && !api.refused) {
                ui.onSpinner(false)
                ui.onToast("This account’s videos are unavailable")
                backToFeed()
                return
            }
            if (queue.current == null || waitingForMore) {
                if (!api.refused) ui.onToast(ui.string(R.string.toast_reels_failed))
                ui.onSpinner(false)
                // Keep the user's intent to advance when a network retry succeeds.
                waitingForMore = queue.current != null
            }
            main.removeCallbacks(fetchCheck)
            main.postDelayed(fetchCheck, 16_000)
            return
        }
        val hadCurrent = queue.current != null
        val added = queue.append(page)
        Log.i(TAG, "page +$added (size ${queue.size}, more=${queue.hasMore})")
        when {
            !hadCurrent -> queue.current?.let { show(it); player.playing = true } ?: run {
                // nothing playable yet: the end of the list, else the spinner stays while maybeFetch reads on
                if (!queue.hasMore) {
                    ui.onSpinner(false)
                    ui.onToast(ui.string(R.string.toast_no_reels))
                    if (inCollection) backToFeed()
                }
            }
            waitingForMore -> {
                waitingForMore = false
                next(fromKey = false)
                return
            }
            else -> if (player.currentReady) player.preload(queue.peek(1))   // no-op if already prepared
        }
        maybeFetch()
    }

    // ---- NativePlayer.Listener ----

    override fun onFirstFrame(reel: Reel) {
        if (reel.pk != q.current?.pk) return
        ui.onVideoReady()
        logSwitch("loaded")
        ui.onSpinner(false)
        main.removeCallbacks(preloadNext)
        main.postDelayed(preloadNext, PRELOAD_DELAY_MS)
    }

    override fun onEnded(reel: Reel) {
        if (reel.pk != q.current?.pk) return
        if (ui.loopWanted() || !player.playing || advancedFor == reel.pk) {
            player.restart()
            return
        }
        advancedFor = reel.pk
        Log.i(TAG, "ended ${reel.code}: advancing")
        next(fromKey = false)
    }

    override fun onError(reel: Reel, expired: Boolean) {
        if (reel.pk != q.current?.pk) return
        if (!ui.online()) {
            val start = maxOf(showStart, positionMs)
            ui.onSpinner(false)
            ui.onToast("Connection lost. Waiting for the network…")
            val retry = object : Runnable {
                override fun run() {
                    if (!started || current?.pk != reel.pk || reconnect !== this) return
                    if (ui.online()) show(reel, start) else main.postDelayed(this, 3000)
                }
            }
            reconnect = retry
            main.postDelayed(retry, 3000)
            return
        }
        if (expired && renewedPk != reel.pk && !api.refused) return renew(reel)
        skip(reel)
    }

    /** Skips [reel] after an error (counted in [errorStreak]). */
    private fun skip(reel: Reel) {
        Log.w(TAG, "skip ${reel.code} after error")
        if (errorStreak.failed(endless = !inCollection)) {
            // Probably expired video URLs: drop what is queued and read a fresh page. Only the endless feed:
            // the dropped reels of a list would never be fetched again.
            Log.w(TAG, "errors in a row on the feed: dropping the queued reels")
            q.dropAfterCurrent()
        }
        main.post { if (reel.pk == q.current?.pk) next(fromKey = false) }
    }

    /**
     * The reel's video URLs expired (HTTP error from the media server): reads it again once and plays it from
     * where this attempt started. On the feed the equally old queued reels are dropped for a fresh page.
     */
    private fun renew(reel: Reel) {
        renewedPk = reel.pk
        val token = Any()
        renewing = token
        val start = showStart
        Log.w(TAG, "renew ${reel.code}: video URL expired")
        if (!inCollection && !staleDropped) {
            staleDropped = true
            q.dropAfterCurrent()
            maybeFetch()
        }
        ui.onSpinner(true)
        api.reelInfo(reel.pk) { fresh ->
            if (renewing !== token) return@reelInfo   // show / stop / list switch meanwhile
            renewing = null
            if (!started || reel.pk != q.current?.pk) return@reelInfo
            if (fresh == null || fresh.pk != reel.pk) return@reelInfo skip(reel)
            q.replaceCurrent(fresh)
            show(fresh, start)
        }
    }

    /** Drops a pending renewal; its reel may be renewed again if it fails again. */
    private fun cancelRenew() {
        if (renewing == null) return
        renewing = null
        renewedPk = null
    }

    override fun onPlaying(reel: Reel) {
        if (reel.pk != q.current?.pk) return
        watched = reel
        ui.onWatched(reel, positionMs)
        errorStreak.played()   // also for a prepared reel, which gets no onFirstFrame
        staleDropped = false
        if (!timingPlay) return
        timingPlay = false
        Log.i(TIMING_TAG, "playing ${SystemClock.uptimeMillis() - keyAt} ms index=${q.index}")
    }

    override fun onBuffering(buffering: Boolean) {
        ui.onSpinner(renewing != null || (buffering && !player.currentReady))
    }

    // ---- panel data ----

    fun loadComments(reel: Reel, cb: (List<Comment>?) -> Unit) {
        if (commentsFor == reel.pk && comments.isNotEmpty()) return cb(comments)
        api.comments(reel.pk) { list ->
            if (list != null) {
                comments = list
                commentsFor = reel.pk
            }
            cb(list)
        }
    }

    fun loadCollections(force: Boolean, cb: () -> Unit) {
        val stale = SystemClock.uptimeMillis() - collectionsAt > STALE_MS
        if (!force && collections != null && !stale) return cb()
        collectionsWaiters.add(cb)
        if (collectionsLoading) return
        collectionsLoading = true
        api.collections { page ->
            collectionsLoading = false
            if (page != null) {
                collections = page.items
                collectionsAt = SystemClock.uptimeMillis()
            }
            val w = collectionsWaiters.toList()
            collectionsWaiters.clear()
            w.forEach { it() }
        }
    }

    val collectionsLoadingNow: Boolean get() = collectionsLoading

    /** Like / unlike: the reel updates at once, and goes back if Instagram does not confirm. */
    fun toggleLike(reel: Reel, done: () -> Unit) {
        val key = "like:" + reel.pk
        if (!mutations.add(key)) return
        val want = !reel.liked
        reel.liked = want
        reel.likeCount = (reel.likeCount + if (want) 1 else -1).coerceAtLeast(0)
        api.setLiked(reel, want) { ok ->
            mutations.remove(key)
            if (ok) ui.onConfirmation(if (want) "Liked" else "Like removed")
            if (!ok) {
                reel.liked = !want
                reel.likeCount = (reel.likeCount + if (want) -1 else 1).coerceAtLeast(0)
                ui.onToast(ui.string(R.string.toast_action_failed, ui.string(R.string.btn_like)))
            }
            done()
        }
    }

    fun toggleSave(reel: Reel, done: () -> Unit) {
        if (!mutations.add(reel.pk)) return ui.onToast(ui.string(R.string.toast_save_to_busy))
        val want = !reel.saved
        reel.saved = want
        api.setSaved(reel, want) { ok ->
            mutations.remove(reel.pk)
            if (!ok) {
                reel.saved = !want
                ui.onToast(ui.string(R.string.toast_action_failed, ui.string(R.string.btn_save)))
            } else {
                ui.onConfirmation(ui.string(if (want) R.string.toast_saved else R.string.toast_unsaved))
            }
            done()
        }
    }

    fun saveTo(reel: Reel, c: IgCollection, done: () -> Unit) {
        if (!mutations.add(reel.pk)) return ui.onToast(ui.string(R.string.toast_save_to_busy))
        val wasSaved = reel.saved
        reel.saved = true
        ui.onToast(ui.string(R.string.toast_saving_to, c.name))
        api.addToCollection(reel, c) { ok ->
            mutations.remove(reel.pk)
            if (!ok) {
                reel.saved = wasSaved
                ui.onToast(ui.string(R.string.toast_save_to_failed, c.name))
            } else ui.onConfirmation(ui.string(R.string.toast_saved_to, c.name))
            done()
        }
    }

    fun toggleCommentLike(c: Comment, done: () -> Unit) {
        if (c.caption) return
        val want = !c.liked
        c.liked = want
        c.likeCount = (c.likeCount + if (want) 1 else -1).coerceAtLeast(0)
        api.setCommentLiked(c, want) { ok ->
            if (!ok) {
                c.liked = !want
                c.likeCount = (c.likeCount + if (want) -1 else 1).coerceAtLeast(0)
                ui.onToast(ui.string(R.string.toast_action_failed, ui.string(R.string.btn_like)))
            }
            done()
        }
    }

    fun destroy() {
        stop()
        main.removeCallbacksAndMessages(null)
    }

    private companion object {
        const val TAG = "InstaTV-Native"
        const val TIMING_TAG = "InstaTV-T"
        const val PRELOAD_DELAY_MS = 250L
        const val PREFETCH_AT = 3
        const val LIST_GAP_MS = 1_500L
        const val STALE_MS = 5 * 60_000L
    }
}
