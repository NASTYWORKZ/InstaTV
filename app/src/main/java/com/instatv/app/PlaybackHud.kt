package com.instatv.app

import android.app.Activity
import android.text.format.DateUtils
import android.view.SurfaceView
import android.view.View
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.TextView
import kotlin.math.roundToInt

/** Native playback overlay. Construct after setContentView and call from the main thread. */
class PlaybackHud(activity: Activity, private val geometry: ColumnGeometry) {
    private val host = activity.findViewById<FrameLayout>(R.id.playbackHudHost).also {
        activity.layoutInflater.inflate(R.layout.playback_hud, it, true)
    }
    private val player = host.parent as FrameLayout
    private val menu = activity.findViewById<View>(R.id.menuPanel)
    private val comments = activity.findViewById<View>(R.id.commentsPanel)
    private val metadata = comments.findViewById<View>(R.id.hudMetadata)
    private val creator = metadata.findViewById<TextView>(R.id.hudCreator)
    private val caption = metadata.findViewById<TextView>(R.id.hudCaption)
    private val counts = metadata.findViewById<TextView>(R.id.hudCounts)
    private val panelTrack = metadata.findViewById<ProgressBar>(R.id.panelProgress)
    private val panelTime = metadata.findViewById<TextView>(R.id.panelTime)
    private val timeline = host.findViewById<View>(R.id.hudTimeline)
    private val track = host.findViewById<ProgressBar>(R.id.hudProgress)
    private val time = host.findViewById<TextView>(R.id.hudTime)
    private val confirmation = host.findViewById<TextView>(R.id.hudConfirmation)

    private val resources = host.resources
    private val unknownTime = resources.getString(R.string.hud_unknown_time)

    private var current: Reel? = null
    private var minimalMode = false
    private var panelOpen = false
    private var playing = true
    private var seekingPreview = false
    private var positionMs = 0L
    private var durationMs = 0L
    private var displayedLikes = -1
    private var displayedComments = -1
    private var elapsedSecond = -1L
    private var durationSecond = -1L

    private val endSeekPreview = Runnable {
        seekingPreview = false
        renderTimeline()
    }

    private val fadeConfirmation = Runnable {
        confirmation.animate().alpha(0f).translationY(-dp(4).toFloat()).setDuration(180)
            .withEndAction {
                confirmation.visibility = View.GONE
                confirmation.text = null
            }.start()
    }

    init {
        val safeInset = resources.getDimensionPixelSize(R.dimen.panel_safe_inset)
        val confirmationInset = safeInset.coerceAtMost(geometry.side / 12)
        val params = confirmation.layoutParams as FrameLayout.LayoutParams
        params.setMargins(confirmationInset, safeInset, 0, 0)
        confirmation.layoutParams = params
        confirmation.maxWidth = (geometry.side - 2 * confirmationInset).coerceIn(0, dp(360))

        // Keep the side legend outside the timeline's lane on compact TV layouts.
        val legendWidth = geometry.side - 2 * safeInset
        if (legendWidth >= dp(120)) activity.findViewById<TextView>(R.id.legend).maxWidth = legendWidth
    }

    /** Bind a reel. Rebinding the same reel refreshes its metadata and keeps the playhead. */
    fun show(reel: Reel) {
        val changedReel = current?.pk != reel.pk
        current = reel
        host.visibility = View.VISIBLE
        if (changedReel) {
            dismissConfirmation()
            host.removeCallbacks(endSeekPreview)
            seekingPreview = false
            playing = true
            positionMs = 0L
            durationMs = reel.durationMs.coerceAtLeast(0L)
        }
        creator.text = if (reel.user.isBlank()) null else resources.getString(R.string.hud_creator, reel.user)
        creator.visibility = if (creator.text.isEmpty()) View.GONE else View.VISIBLE
        caption.text = reel.caption
        caption.visibility = if (reel.caption.isBlank()) View.GONE else View.VISIBLE
        updateCounts(reel)
        metadata.visibility = View.VISIBLE
        renderTimeline()
    }

    /** Keep a full caption row only when the header cuts off text. */
    fun captionFits(): Boolean {
        val layout = caption.layout ?: return false
        return layout.lineCount > 0 && layout.getEllipsisCount(layout.lineCount - 1) == 0
    }

    /** Update from a player sample, including a seek while paused. */
    fun progress(positionMs: Long, durationMs: Long, playing: Boolean) {
        val reel = current ?: return
        val duration = (if (durationMs > 0L) durationMs else reel.durationMs).coerceAtLeast(0L)
        this.durationMs = duration
        this.positionMs = positionMs.coerceIn(0L, if (duration > 0L) duration else Long.MAX_VALUE)
        this.playing = playing
        if (comments.visibility == View.VISIBLE) updateCounts(reel)
        renderTimeline()
    }

    /** Show the latest timeline sample for two seconds. A new seek restarts the timer. */
    fun revealProgress() {
        if (current == null) return
        seekingPreview = true
        host.removeCallbacks(endSeekPreview)
        host.postDelayed(endSeekPreview, 2_000L)
        renderTimeline()
    }

    /** Show a brief confirmation using the action label supplied by the caller. */
    fun confirm(text: String) {
        if (current == null || text.isBlank() || menu.visibility == View.VISIBLE || confirmation.maxWidth < dp(120)) return
        dismissConfirmation()
        confirmation.alpha = 0f
        confirmation.scaleX = 0.96f
        confirmation.scaleY = 0.96f
        confirmation.translationY = -dp(6).toFloat()
        confirmation.text = text
        confirmation.visibility = View.VISIBLE
        confirmation.animate().alpha(1f).scaleX(1f).scaleY(1f).translationY(0f)
            .setDuration(160).start()
        host.postDelayed(fadeConfirmation, 1500L)
    }

    /** Suppress the automatic pause timeline in minimalist mode. */
    fun minimal(enabled: Boolean) {
        minimalMode = enabled
        renderTimeline()
    }

    /** Suspend the timeline while a side panel has focus. */
    fun panel(open: Boolean) {
        panelOpen = open
        if (menu.visibility == View.VISIBLE) dismissConfirmation()
        if (comments.visibility == View.VISIBLE) current?.let(::updateCounts)
        renderTimeline()
    }

    /** Release reel data and pending confirmation work when native playback exits. */
    fun clear() {
        if (current == null) return
        current = null
        host.removeCallbacks(endSeekPreview)
        seekingPreview = false
        dismissConfirmation()
        host.visibility = View.GONE
        metadata.visibility = View.GONE
        timeline.visibility = View.GONE
        creator.text = null
        caption.text = null
        counts.text = null
        time.text = null
        track.progress = 0
        panelTime.text = null
        panelTrack.progress = 0
        displayedLikes = -1
        displayedComments = -1
        elapsedSecond = -1L
        durationSecond = -1L
    }

    private fun renderTimeline() {
        val visible = current != null && !panelOpen && (seekingPreview || (!playing && !minimalMode))
        if (visible) positionTimeline()
        if (visible || (panelOpen && comments.visibility == View.VISIBLE && current != null)) {
            updateTime(positionMs, durationMs)
        }
        timeline.visibility = if (visible) View.VISIBLE else View.GONE
    }

    private fun positionTimeline() {
        // The active player surface is centred. Its parked preloader is translated off-screen.
        var videoWidth = geometry.width
        var videoHeight = geometry.height
        for (i in 0 until player.childCount) {
            val surface = player.getChildAt(i)
            if (surface is SurfaceView && surface.translationX == 0f && surface.visibility == View.VISIBLE) {
                videoWidth = surface.layoutParams.width.coerceIn(1, geometry.width)
                videoHeight = surface.layoutParams.height.coerceIn(1, geometry.height)
                break
            }
        }
        val inset = dp(16).coerceAtMost(minOf(videoWidth, videoHeight) / 8)
        val width = minOf(dp(320), videoWidth - 2 * inset)
        val bottom = (geometry.height - videoHeight + 1) / 2 + inset
        val params = timeline.layoutParams as FrameLayout.LayoutParams
        if (params.width != width || params.bottomMargin != bottom) {
            params.width = width
            params.bottomMargin = bottom
            timeline.layoutParams = params
        }
    }

    private fun updateCounts(reel: Reel) {
        val likes = reel.likeCount.coerceAtLeast(0)
        val comments = reel.commentCount.coerceAtLeast(0)
        if (likes == displayedLikes && comments == displayedComments) return
        displayedLikes = likes
        displayedComments = comments
        counts.text = resources.getString(
            R.string.hud_counts,
            resources.getQuantityString(R.plurals.hud_likes, likes, CommentsPanel.formatCount(likes)),
            resources.getQuantityString(R.plurals.hud_comments, comments, CommentsPanel.formatCount(comments)),
        )
    }

    private fun updateTime(positionMs: Long, durationMs: Long) {
        val fill = if (durationMs > 0L) (positionMs.toDouble() / durationMs * track.max).toInt() else 0
        if (track.progress != fill) track.progress = fill
        if (panelTrack.progress != fill) panelTrack.progress = fill
        val position = positionMs / 1000L
        val duration = if (durationMs > 0L) durationMs / 1000L else -1L
        if (position == elapsedSecond && duration == durationSecond) return
        elapsedSecond = position
        durationSecond = duration
        time.text = resources.getString(
            R.string.hud_time,
            DateUtils.formatElapsedTime(position),
            if (duration >= 0L) DateUtils.formatElapsedTime(duration) else unknownTime,
        )
        panelTime.text = time.text
    }

    private fun dismissConfirmation() {
        host.removeCallbacks(fadeConfirmation)
        confirmation.animate().cancel()
        confirmation.visibility = View.GONE
        confirmation.text = null
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()
}
