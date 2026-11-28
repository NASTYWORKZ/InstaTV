package com.instatv.app

/** One progressive MP4 rendition (video + audio in one file). */
data class Video(val url: String, val width: Int, val height: Int, val bandwidth: Int = 0)

/**
 * A reel as the native player needs it. Everything comes from Instagram's JSON and is untrusted:
 * URLs passed [UrlPolicy.isMediaUrl], texts are cleaned and capped (see [IgParse]).
 * [liked] / [saved] are mutable so the panel can update them optimistically.
 */
data class Reel(
    val pk: String,
    val code: String,
    val user: String,
    val caption: String,
    var likeCount: Int,
    var liked: Boolean,
    var saved: Boolean,
    val savedCollections: List<String>,
    val commentCount: Int,
    val thumb: String?,
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val videos: List<Video>,
    val dash: String?,
    val trackingToken: String = "",
    val loggingToken: String = "",
    val inventorySource: String = "",
    val commentsDisabled: Boolean = false,
)

/** A comment (or, with [caption], the reel's caption shown first). [media]: GIF / sticker image URL. */
data class Comment(
    val pk: String,
    val user: String,
    val text: String,
    val media: String?,
    var likeCount: Int,
    var liked: Boolean,
    val caption: Boolean = false,
)

/** A saved collection; [all] = the automatic "All posts" collection. */
data class IgCollection(val id: String, val name: String, val cover: String?, val count: Int, val all: Boolean)

/** A liked post from "Your activity" → Likes ([video]: media_type 2); its media is read separately. */
data class LikedRef(val pk: String, val code: String, val video: Boolean)

/** One page of liked posts; [next] = params of the site's liked_next action (JSON), null at the end. */
data class LikedList(val refs: List<LikedRef>, val next: String?)

/** One page of a paginated list; [cursor] continues it when [hasMore]. */
data class Page<T>(val items: List<T>, val cursor: String?, val hasMore: Boolean)
