package com.instatv.app

import android.content.Context
import android.view.View
import android.widget.TextView

/**
 * The comment rows of the right panel: its adapter, the "no comments / loading" line ([empty]) and
 * native mode's comment list. The activity opens and closes the panel, owns the list view and the
 * "Save to" picker that temporarily replaces [adapter] in it.
 */
class CommentsPanel(
    private val context: Context,
    private val empty: TextView,
    private val isOpen: () -> Boolean,
    private val picking: () -> Boolean,
    private val renderButtons: (Reel) -> Unit,
    /** OK on comment row [index]. */
    onComment: (Int) -> Unit,
) {
    val adapter = PanelAdapter { row -> row.key?.removePrefix(COMMENT_KEY)?.toIntOrNull()?.let(onComment) }
    private var nativeComments: List<Comment> = emptyList()

    val isEmpty: Boolean get() = adapter.itemCount == 0

    /** Panel just opened: no rows yet. */
    fun clear() {
        adapter.submit(emptyList())
        empty.visibility = View.VISIBLE
    }

    fun setEmptyText(res: Int) = empty.setText(res)

    /** The picker covers the list / the comments come back. */
    fun hideEmpty() {
        empty.visibility = View.GONE
    }

    fun restoreEmpty() {
        empty.visibility = if (isEmpty) View.VISIBLE else View.GONE
    }

    // ---- web mode ----

    fun showWeb(items: List<PageBridge.Comment>) {
        if (!isOpen()) return
        adapter.submit(
            items.mapIndexed { i, c ->
                if (!c.likeable) {
                    // The caption: shown first and distinct, never likeable from here.
                    PanelAdapter.Row(c.user.ifEmpty { " " } + "  ·  " + context.getString(R.string.caption), c.text, media = c.media, subtle = true)
                } else {
                    val heart = if (c.liked) "♥" else "♡"
                    val title = (c.user.ifEmpty { " " }) + "   " + heart + (if (c.likes.isNotEmpty()) " " + c.likes else "")
                    PanelAdapter.Row(title, c.text, key = COMMENT_KEY + i, media = c.media)
                }
            },
        )
        empty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
    }

    // ---- native mode ----

    fun openNative(n: NativeMode) {
        val reel = n.current
        nativeComments = emptyList()
        empty.setText(R.string.loading_comments)
        if (reel == null) {
            empty.setText(R.string.no_comments)
            return
        }
        renderButtons(reel)
        n.loadComments(reel) { list ->
            if (!isOpen() || n.current?.pk != reel.pk) return@loadComments
            if (list == null) {
                empty.setText(R.string.comments_failed)
                return@loadComments
            }
            nativeComments = list
            android.util.Log.i("InstaTV-Native", "comments ${reel.code}: ${list.size} rows, caption=${list.any { it.caption }}, gifs=${list.count { it.media != null }}")
            renderNative()
        }
    }

    /** OK on native comment [i]: likes / unlikes it. */
    fun toggleNativeLike(i: Int, n: NativeMode?) {
        val c = nativeComments.getOrNull(i) ?: return
        n?.toggleCommentLike(c) { renderNative() }
        renderNative()
    }

    private fun renderNative() {
        if (!isOpen()) return
        val rows = nativeComments.mapIndexed { i, c ->
            if (c.caption) {
                PanelAdapter.Row(c.user.ifEmpty { " " } + "  ·  " + context.getString(R.string.caption), c.text, subtle = true)
            } else {
                val heart = if (c.liked) "♥" else "♡"
                val title = c.user.ifEmpty { " " } + "   " + heart + (if (c.likeCount > 0) " " + formatCount(c.likeCount) else "")
                PanelAdapter.Row(title, c.text, key = COMMENT_KEY + i, media = c.media)
            }
        }
        adapter.submit(rows)
        if (!picking()) {
            empty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
            if (rows.isEmpty()) empty.setText(R.string.no_comments)
        }
    }

    companion object {
        private const val COMMENT_KEY = "comment:"

        fun formatCount(n: Int): String = when {
            n >= 1_000_000 -> String.format(java.util.Locale.US, "%.1fM", n / 1_000_000f)
            n >= 10_000 -> "${n / 1000}K"
            else -> String.format(java.util.Locale.US, "%,d", n)
        }
    }
}
