package com.instatv.app

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.SurfaceView
import android.widget.FrameLayout
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.StreamKey
import androidx.media3.common.Timeline
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.dash.manifest.DashManifest
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultAllocator
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import java.io.ByteArrayInputStream
import java.io.File

/**
 * Two ExoPlayers on two SurfaceViews in the centred column: the current reel plays on one while the
 * next one is prepared (first frame decoded, paused) on the other, parked off-screen. Moving to the
 * prepared reel is a cut: the views swap places and the other player starts. On a cold switch the
 * outgoing frame stays visible until the target has rendered. Call on the player's application thread.
 * Video bytes go through a small disk cache, so stepping back to a recent reel is quick too.
 */
@UnstableApi
class NativePlayer(
    private val context: Context,
    private val host: FrameLayout,
    private val column: ColumnGeometry,
    private val lowEnd: Boolean,
    private val userAgent: String,
    private val listener: Listener,
) {
    interface Listener {
        fun onFirstFrame(reel: Reel)
        fun onEnded(reel: Reel)
        /** [expired]: the media server answered with a bad HTTP status (e.g. expired video URLs). */
        fun onError(reel: Reel, expired: Boolean)
        fun onBuffering(buffering: Boolean)
        fun onPlaying(reel: Reel) {}
    }

    private data class Selection(val choice: Renditions.Choice, val manifest: DashManifest? = null)

    private inner class Slot(val view: SurfaceView) : Player.Listener, AnalyticsListener {
        var player: ExoPlayer? = null
        var reel: Reel? = null
        var choice: Renditions.Choice? = null
        var loadedQuality = VideoQuality.AUTO
        var firstFrame = false
        var failed = false
        var expired = false   // failed with a bad HTTP status
        @Volatile
        var preloading = true
        private var profile: BufferProfile? = null
        private var mediaId: String? = null
        private var loadStartedMs = 0L
        private val eventWindow = Timeline.Window()

        private fun ensure(): ExoPlayer {
            val nextProfile = bufferProfile()
            if (profile != nextProfile) releasePlayer()
            return player ?: buildPlayer(nextProfile, this).also {
                it.addListener(this)
                it.addAnalyticsListener(this)
                it.setVideoSurfaceView(view)
                player = it
                profile = nextProfile
            }
        }

        fun canShow(r: Reel, startMs: Long): Boolean {
            val p = player ?: return false
            return reel?.pk == r.pk && !failed && loadedQuality == quality &&
                p.playbackState != Player.STATE_ENDED && p.currentPosition == startMs
        }

        fun load(r: Reel, startMs: Long, selection: Selection?) {
            clear()
            reel = r
            loadedQuality = quality
            if (selection == null) {
                failed = true
                return
            }
            val choice = selection.choice
            this.choice = choice
            fit(view, choice.width.takeIf { it > 0 } ?: r.width, choice.height.takeIf { it > 0 } ?: r.height)
            try {
                val id = (++lastMediaId).toString()
                val source = source(r, selection, id)
                val p = ensure()
                mediaId = id
                val fixedQuality = quality == VideoQuality.P720 || quality == VideoQuality.P1080
                p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                    .setForceHighestSupportedBitrate(fixedQuality || (quality == VideoQuality.AUTO && lowEnd))
                    .setForceLowestBitrate(quality == VideoQuality.DATA_SAVER)
                    .build()
                loadStartedMs = SystemClock.elapsedRealtime()
                p.setMediaSource(source, startMs)
                p.prepare()
            } catch (e: Exception) {
                Log.w(TAG, "source ${r.code}: ${e.javaClass.simpleName}")
                failed = true
            }
        }

        fun clear() {
            reel = null
            choice = null
            mediaId = null
            firstFrame = false
            failed = false
            expired = false
            player?.let {
                it.playWhenReady = false
                it.stop()
                it.clearMediaItems()
            }
        }

        private fun releasePlayer() {
            player?.let {
                it.removeListener(this)
                it.removeAnalyticsListener(this)
                it.release()
            }
            player = null
            profile = null
        }

        fun release() {
            releasePlayer()
            reel = null
            choice = null
            mediaId = null
            firstFrame = false
            failed = false
            expired = false
            preloading = true
        }

        override fun onRenderedFirstFrame(eventTime: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) {
            if (firstFrame || failed || renderTimeMs < loadStartedMs) return
            val r = reel ?: return
            if (output !== view.holder.surface || player?.currentMediaItem?.mediaId != mediaId) return
            val timeline = eventTime.timeline
            if (eventTime.windowIndex in 0 until timeline.windowCount &&
                timeline.getWindow(eventTime.windowIndex, eventWindow).mediaItem.mediaId != mediaId
            ) return
            firstFrame = true
            if (this === cur) {
                present(this)
                listener.onBuffering(player?.playbackState == Player.STATE_BUFFERING)
                listener.onFirstFrame(r)
            }
        }

        override fun onPlaybackStateChanged(state: Int) {
            val r = reel ?: return
            if (failed) return
            val tracks = player?.currentTracks
            if (state == Player.STATE_READY && tracks != null && !tracks.isEmpty && !tracks.isTypeSelected(C.TRACK_TYPE_VIDEO)) {
                failed = true
                if (this === cur) listener.onError(r, false)
                return
            }
            if (this !== cur) return
            listener.onBuffering(!firstFrame || state == Player.STATE_BUFFERING)
            if (state == Player.STATE_ENDED) listener.onEnded(r)
        }

        override fun onPlayerError(error: PlaybackException) {
            val r = reel ?: return
            if (failed) return
            Log.w(TAG, "player error ${r.code}: ${error.errorCodeName}")
            failed = true
            expired = error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
            if (this === cur) listener.onError(r, expired)
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying && this === cur) reel?.let { listener.onPlaying(it) }
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (videoSize.width > 0 && videoSize.height > 0) {
                fit(view, (videoSize.width * videoSize.pixelWidthHeightRatio).toInt(), videoSize.height)
            }
        }
    }

    private val a = Slot(newSurface())
    private val b = Slot(newSurface())
    private var cur = a
    private val spare: Slot get() = if (cur === a) b else a
    private var presented: Slot? = null
    private var quality = VideoQuality.AUTO
    private var lastMediaId = 0L
    private val bandwidthMeter by lazy { DefaultBandwidthMeter.getSingletonInstance(context) }

    /** What the user wants: playing unless paused with OK. */
    var playing = true
        set(v) {
            field = v
            if (cur === presented) cur.player?.playWhenReady = v
            host.keepScreenOn = v
        }

    val currentReady: Boolean get() = cur.firstFrame && !cur.failed
    /** The current reel could not be loaded (the player stays idle: [restart] does nothing). */
    val currentFailed: Boolean get() = cur.failed || cur.player == null
    val surface: SurfaceView get() = (presented ?: cur).view

    init {
        park(a.view)
        park(b.view)
        host.keepScreenOn = true
    }

    private fun newSurface(): SurfaceView = SurfaceView(context).also {
        it.isFocusable = false
        host.addView(it, 0, FrameLayout.LayoutParams(column.width, column.height, Gravity.CENTER))
    }

    private fun park(v: SurfaceView) {
        v.translationX = (column.left + column.width + 64).toFloat() * 2   // fully off-screen, surface kept
    }

    /** Aspect-fit [w] x [h] inside the column, centred. */
    private fun fit(v: SurfaceView, w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        val scale = minOf(column.width.toFloat() / w, column.height.toFloat() / h)
        val vw = (w * scale).toInt().coerceAtLeast(2)
        val vh = (h * scale).toInt().coerceAtLeast(2)
        val lp = v.layoutParams as FrameLayout.LayoutParams
        if (lp.width != vw || lp.height != vh) {
            lp.width = vw
            lp.height = vh
            lp.gravity = Gravity.CENTER
            v.layoutParams = lp
        }
    }

    /**
     * Makes [reel] the playing reel, from [startMs]. Returns true if a frame at that position
     * was already prepared and the reel is visible when this returns.
     */
    fun show(reel: Reel, startMs: Long = 0): Boolean {
        val start = startMs.coerceAtLeast(0)
        val prepared = when {
            cur.canShow(reel, start) -> cur
            spare.canShow(reel, start) -> spare
            else -> null
        }
        return activate(reel, start, prepared, if (prepared == null) select(reel) else null)
    }

    private fun activate(reel: Reel, startMs: Long, prepared: Slot?, selection: Selection?): Boolean {
        // During a pending switch the spare may still be displaying the outgoing frame.
        val target = prepared ?: if (spare === presented) cur else spare
        if (target !== cur) {
            cur.player?.playWhenReady = false
            cur.preloading = true
            cur = target
        }
        target.preloading = false
        if (prepared == null) target.load(reel, startMs, selection)
        val p = target.player
        if (target.failed || p == null) {
            listener.onError(reel, target.expired)
            return false
        }
        if (target.firstFrame) present(target)
        host.keepScreenOn = playing
        listener.onBuffering(!target.firstFrame || p.playbackState == Player.STATE_BUFFERING)
        return target.firstFrame
    }

    private fun present(target: Slot) {
        if (target !== presented) {
            target.view.translationX = 0f
            presented?.let { park(it.view) }
            presented = target
        }
        target.player?.playWhenReady = playing
    }

    /** Prepares [reel] on the spare slot (no-op if it is already there or current). */
    fun preload(reel: Reel?) {
        if (reel == null || reel.pk == cur.reel?.pk || spare === presented || spare.canShow(reel, 0)) return
        spare.load(reel, 0, select(reel))
    }

    /** Applies the preset to the current reel and subsequent loads. The caller owns persistence. */
    fun setQuality(quality: VideoQuality) {
        if (this.quality == quality) return
        this.quality = quality
        val preloaded = spare.reel.takeIf { spare !== presented }
        clearSpare()
        val reel = cur.reel ?: return
        if (cur.failed) return
        val selection = select(reel)
        if (selection?.choice is Renditions.Choice.Progressive && selection.choice == cur.choice) {
            cur.loadedQuality = quality
            preload(preloaded)
            return
        }
        activate(reel, positionMs(), prepared = null, selection = selection)
    }

    /** Plays the current reel again from the start (loop). */
    fun restart() {
        val p = cur.player ?: return
        if (cur.failed) return
        p.seekTo(0)
        if (cur === presented) p.playWhenReady = playing
    }

    fun positionMs(): Long = cur.player?.currentPosition ?: 0L

    /** Duration of the requested reel, using the reel's metadata until the player knows it. */
    fun durationMs(): Long = PlaybackPolicy.durationMs(cur.player?.duration ?: C.TIME_UNSET, cur.reel?.durationMs ?: 0)

    /** Seeks within the current reel, including while it is being prepared. */
    fun seekTo(ms: Long) {
        val p = cur.player ?: return
        if (cur.failed) return
        val timeline = p.currentTimeline
        if (!p.isCurrentMediaItemSeekable && !timeline.isEmpty &&
            !timeline.getWindow(p.currentMediaItemIndex, Timeline.Window()).isPlaceholder
        ) return
        p.seekTo(PlaybackPolicy.seekPositionMs(ms, durationMs()))
    }

    /** Frees both players and decoders (onStop / web mode); [show] builds them again. */
    fun release() {
        a.release()
        b.release()
        park(a.view)
        park(b.view)
        presented = null
        cur = a
        host.keepScreenOn = false
    }

    fun clearSpare() {
        if (spare !== presented) spare.clear()
    }

    /** Resample for each newly loaded reel. A prepared reel keeps its profile when promoted. */
    private fun bufferProfile(): BufferProfile {
        val memory = context.getSystemService(ActivityManager::class.java)?.let { manager ->
            ActivityManager.MemoryInfo().also { manager.getMemoryInfo(it) }
        }
        return PlaybackPolicy.bufferProfile(lowEnd, memory?.availMem, memory?.lowMemory == true, bandwidthMeter.bitrateEstimate)
    }

    private fun buildPlayer(profile: BufferProfile, slot: Slot): ExoPlayer {
        val load = object : DefaultLoadControl(
            DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE),
            profile.minMs, profile.maxMs, profile.startMs, profile.rebufferMs, profile.targetBytes,
            false, 0, false,
        ) {
            override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean {
                val preloadMs = profile.preloadMs
                if (slot.preloading && preloadMs != null && parameters.bufferedDurationUs >= preloadMs * 1_000L) return false
                return super.shouldContinueLoading(parameters)
            }
        }
        val renderers = DefaultRenderersFactory(context).setEnableDecoderFallback(true)
        return ExoPlayer.Builder(context, renderers)
            .setBandwidthMeter(bandwidthMeter)
            .setLoadControl(load)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                true,
            )
            .setHandleAudioBecomingNoisy(true)
            .build()
    }

    private fun select(reel: Reel): Selection? {
        var manifest: DashManifest? = null
        val choice = Renditions.choose(reel.videos, reel.dash, lowEnd, quality) { mpd ->
            try {
                val parsed = DashManifestParser().parse(dashUri(reel), ByteArrayInputStream(mpd.toByteArray()))
                manifest = parsed
                (0 until parsed.periodCount).flatMap { period -> dashVideoTracks(parsed, period).map { it.second } }
            } catch (e: Exception) {
                Log.w(TAG, "DASH ${reel.code}: ${e.javaClass.simpleName}")
                emptyList()
            }
        } ?: return null
        return Selection(choice, manifest)
    }

    private fun dashUri(reel: Reel) = Uri.parse("https://www.instagram.com/reel/${reel.code}/")

    private fun dashVideoTracks(manifest: DashManifest, period: Int): List<Pair<StreamKey, Renditions.Rep>> =
        buildList {
            manifest.getPeriod(period).adaptationSets.forEachIndexed { group, set ->
                if (set.type != C.TRACK_TYPE_VIDEO) return@forEachIndexed
                set.representations.forEachIndexed { stream, representation ->
                    val format = representation.format
                    add(StreamKey(period, group, stream) to Renditions.Rep(format.width, format.height, format.bitrate))
                }
            }
        }

    private fun filterDash(manifest: DashManifest): DashManifest {
        val keys = buildList {
            for (period in 0 until manifest.periodCount) {
                val video = dashVideoTracks(manifest, period)
                val keep = Renditions.dashVideoIndices(video.map { it.second }, lowEnd, quality)
                keep.forEach { add(video[it].first) }
                manifest.getPeriod(period).adaptationSets.forEachIndexed { group, set ->
                    if (set.type != C.TRACK_TYPE_VIDEO) {
                        set.representations.indices.forEach { stream -> add(StreamKey(period, group, stream)) }
                    }
                }
            }
        }
        return manifest.copy(keys)
    }

    private fun source(reel: Reel, selection: Selection, mediaId: String): MediaSource {
        val dsf = dataSourceFactory()
        val item = MediaItem.Builder().setMediaId(mediaId)
        return when (val choice = selection.choice) {
            is Renditions.Choice.Progressive ->
                ProgressiveMediaSource.Factory(dsf).createMediaSource(item.setUri(choice.url).build())
            is Renditions.Choice.Dash -> {
                val manifest = filterDash(checkNotNull(selection.manifest))
                DashMediaSource.Factory(dsf).createMediaSource(manifest, item.setUri(dashUri(reel)).build())
            }
        }
    }

    private fun dataSourceFactory(): CacheDataSource.Factory {
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(userAgent)
            .setConnectTimeoutMs(8_000)
            .setReadTimeoutMs(10_000)
            .setAllowCrossProtocolRedirects(false)
        return CacheDataSource.Factory()
            .setCache(cache(context, lowEnd))
            .setUpstreamDataSourceFactory(http)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    companion object {
        private const val TAG = "InstaTV-Player"
        private var cache: SimpleCache? = null

        @Synchronized
        fun cache(context: Context, lowEnd: Boolean): SimpleCache = cache ?: SimpleCache(
            File(context.cacheDir, "reels"),
            LeastRecentlyUsedCacheEvictor(if (lowEnd) 48L * 1024 * 1024 else 128L * 1024 * 1024),
            StandaloneDatabaseProvider(context.applicationContext),
        ).also { cache = it }
    }
}
