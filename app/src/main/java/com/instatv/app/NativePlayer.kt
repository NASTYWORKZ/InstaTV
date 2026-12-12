package com.instatv.app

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
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import java.io.ByteArrayInputStream
import java.io.File

/**
 * Two ExoPlayers on two SurfaceViews in the centred column: the current reel plays on one while the
 * next one is prepared (first frame decoded, paused) on the other, parked off-screen. Moving to the
 * prepared reel is a cut: the views swap places and the other player starts. Anything else is loaded
 * on the spare slot and shown as soon as its first frame is ready (the caller shows a spinner).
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

    private inner class Slot(val view: SurfaceView) : Player.Listener {
        var player: ExoPlayer? = null
        var reel: Reel? = null
        var firstFrame = false
        var failed = false
        var expired = false   // failed with a bad HTTP status
        var shownAt = 0L

        fun ensure(): ExoPlayer = player ?: buildPlayer().also {
            it.addListener(this)
            it.setVideoSurfaceView(view)
            player = it
        }

        fun load(r: Reel) {
            reel = r
            firstFrame = false
            failed = false
            expired = false
            val choice = Renditions.choose(r, lowEnd)
            if (choice == null) {
                failed = true
                return
            }
            fit(view, choice.width.takeIf { it > 0 } ?: r.width, choice.height.takeIf { it > 0 } ?: r.height)
            val p = ensure()
            val source = try {
                source(r, choice)
            } catch (e: Exception) {
                Log.w(TAG, "source ${r.code}: ${e.javaClass.simpleName}")
                failed = true
                return
            }
            p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                .setMaxVideoSize(maxOf(choice.width, 1), maxOf(choice.height, 1))
                .setForceHighestSupportedBitrate(true)
                .build()
            p.playWhenReady = false
            p.repeatMode = Player.REPEAT_MODE_OFF
            p.volume = 1f
            p.setMediaSource(source)
            p.prepare()
        }

        fun clear() {
            reel = null
            firstFrame = false
            failed = false
            expired = false
            player?.let {
                it.playWhenReady = false
                it.stop()
                it.clearMediaItems()
            }
        }

        fun release() {
            player?.let {
                it.removeListener(this)
                it.release()
            }
            player = null
            reel = null
            firstFrame = false
        }

        override fun onRenderedFirstFrame() {
            if (firstFrame) return
            firstFrame = true
            val r = reel ?: return
            if (this === cur) listener.onFirstFrame(r)
        }

        override fun onPlaybackStateChanged(state: Int) {
            if (this !== cur) return
            listener.onBuffering(state == Player.STATE_BUFFERING || (state == Player.STATE_IDLE && reel != null && !failed))
            if (state == Player.STATE_ENDED) reel?.let { listener.onEnded(it) }
        }

        override fun onPlayerError(error: PlaybackException) {
            Log.w(TAG, "player error ${reel?.code}: ${error.errorCodeName}")
            failed = true
            expired = error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
            val r = reel ?: return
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

    /** What the user wants: playing unless paused with OK. */
    var playing = true
        set(v) {
            field = v
            cur.player?.playWhenReady = v
            host.keepScreenOn = v
        }

    val currentReady: Boolean get() = cur.firstFrame
    /** The current reel could not be loaded (the player stays idle: [restart] does nothing). */
    val currentFailed: Boolean get() = cur.failed || cur.player == null
    val surface: SurfaceView get() = cur.view

    init {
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
     * Makes [reel] the playing reel, from [startMs]. Returns true when its first frame was already
     * on screen (a prepared reel: instant switch).
     */
    fun show(reel: Reel, startMs: Long = 0): Boolean {
        val target = when {
            cur.reel?.pk == reel.pk && !cur.failed -> cur
            spare.reel?.pk == reel.pk && !spare.failed -> spare
            else -> spare.also { it.load(reel) }
        }
        if (target !== cur) {
            val old = cur
            cur = target
            target.view.translationX = 0f
            park(old.view)
            old.player?.playWhenReady = false
        }
        target.shownAt = SystemClock.uptimeMillis()
        val p = target.player
        if (target.failed || p == null) {
            listener.onError(reel, target.failed && target.expired)
            return false
        }
        if (startMs > 0 || p.currentPosition > 0) p.seekTo(startMs)
        p.playWhenReady = playing
        host.keepScreenOn = playing
        listener.onBuffering(!target.firstFrame || p.playbackState == Player.STATE_BUFFERING)
        return target.firstFrame
    }

    /** Prepares [reel] on the spare slot (no-op if it is already there or current). */
    fun preload(reel: Reel?) {
        if (reel == null || cur.reel?.pk == reel.pk) return
        if (spare.reel?.pk == reel.pk && !spare.failed) return
        spare.load(reel)
    }

    /** Plays the current reel again from the start (loop). */
    fun restart() {
        val p = cur.player ?: return
        p.seekTo(0)
        p.playWhenReady = playing
    }

    fun positionMs(): Long = cur.player?.currentPosition ?: 0L

    /** Frees both players and decoders (onStop / web mode); [show] builds them again. */
    fun release() {
        a.release()
        b.release()
        host.keepScreenOn = false
    }

    fun clearSpare() = spare.clear()

    private fun buildPlayer(): ExoPlayer {
        val load = DefaultLoadControl.Builder()
            .setBufferDurationsMs(4_000, if (lowEnd) 10_000 else 20_000, 700, 1_500)
            .setTargetBufferBytes(if (lowEnd) 12 * 1024 * 1024 else C.LENGTH_UNSET)
            .setPrioritizeTimeOverSizeThresholds(!lowEnd)
            .build()
        val renderers = DefaultRenderersFactory(context).setEnableDecoderFallback(true)
        return ExoPlayer.Builder(context, renderers)
            .setLoadControl(load)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                true,
            )
            .setHandleAudioBecomingNoisy(true)
            .build()
    }

    private fun source(r: Reel, c: Renditions.Choice): MediaSource {
        val dsf = dataSourceFactory()
        return when (c) {
            is Renditions.Choice.Progressive ->
                ProgressiveMediaSource.Factory(dsf).createMediaSource(MediaItem.Builder().setUri(c.url).setMediaId(r.pk).build())
            is Renditions.Choice.Dash -> {
                val uri = Uri.parse("https://www.instagram.com/reel/${r.code}/")
                val manifest = DashManifestParser().parse(uri, ByteArrayInputStream(c.manifest.toByteArray()))
                DashMediaSource.Factory(dsf).createMediaSource(manifest, MediaItem.Builder().setUri(uri).setMediaId(r.pk).build())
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
