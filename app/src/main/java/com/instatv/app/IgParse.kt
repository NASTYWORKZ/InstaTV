package com.instatv.app

import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure parsers for the web endpoints in docs/ig-web-api-notes.md. Defensive: unknown or missing
 * fields give defaults, items that cannot be played / shown are skipped, and a response without the
 * expected root throws [BadResponse] (the caller counts those towards falling back to web mode).
 */
object IgParse {
    class BadResponse(msg: String) : Exception(msg)

    const val MAX_PAGE = 60
    const val MAX_COMMENTS = 80

    private val PK = Regex("^[0-9]{1,30}$")
    private val USERNAME = Regex("^[A-Za-z0-9._]{1,30}$")
    private val COLLECTION_ID = Regex("^[0-9]{1,30}$|^ALL_MEDIA_AUTO_COLLECTION$")
    private val CURSOR = Regex("^[A-Za-z0-9_=+/.:-]{1,2000}$")

    /** Parses a body that must be a JSON object; GraphQL error-only replies are bad responses. */
    fun obj(body: String): JSONObject {
        val t = body.trim()
        if (!t.startsWith("{")) throw BadResponse("not json")
        val o = try { JSONObject(t) } catch (e: Exception) { throw BadResponse("bad json") }
        if (o.optBoolean("require_login", false)) throw BadResponse("login")
        val msg = o.optString("message", "")
        if (msg == "checkpoint_required" || msg == "challenge_required" || msg == "login_required") throw BadResponse(msg)
        return o
    }

    /** Reels feed: PolarisClipsTabRootPaginationQuery. */
    fun feedPage(body: String): Page<Reel> {
        val conn = obj(body).optJSONObject("data")?.optJSONObject("xdt_api__v1__clips__home__connection_v2")
            ?: throw BadResponse("no feed connection")
        val edges = conn.optJSONArray("edges") ?: throw BadResponse("no edges")
        val out = ArrayList<Reel>()
        for (i in 0 until minOf(edges.length(), MAX_PAGE)) {
            val media = edges.optJSONObject(i)?.optJSONObject("node")?.optJSONObject("media") ?: continue
            reel(media)?.let { out.add(it) }
        }
        val info = conn.optJSONObject("page_info")
        val cursor = info?.let { str(it, "end_cursor") }?.takeIf { CURSOR.matches(it) }
        // No skipped count here: the feed never ends, so only pages with nothing new may stop a repeating feed.
        return Page(out, cursor, info?.optBoolean("has_next_page", false) == true && cursor != null)
    }

    /** Account suggestions from the web search query or its REST counterpart. */
    fun searchUsers(body: String): List<SearchUser> {
        val o = obj(body)
        if (o.optString("status") == "fail") throw BadResponse("search failed")
        val users = o.optJSONObject("data")?.optJSONObject("xdt_api__v1__fbsearch__topsearch_connection")
            ?.optJSONArray("users") ?: o.optJSONArray("users") ?: throw BadResponse("no users")
        val out = ArrayList<SearchUser>()
        val seen = HashSet<String>()
        for (i in 0 until minOf(users.length(), MAX_PAGE)) {
            val item = users.optJSONObject(i) ?: continue
            val user = item.optJSONObject("user") ?: item
            val id = sequenceOf("pk", "pk_id", "id").mapNotNull { key ->
                when (val value = user.opt(key)) {
                    is String, is Int, is Long, is java.math.BigInteger -> value.toString()
                    else -> null
                }
            }.firstOrNull { PK.matches(it) } ?: continue
            val username = str(user, "username")?.takeIf { USERNAME.matches(it) && it != "." && it != ".." } ?: continue
            if (seen.add(id)) out.add(SearchUser(id, username, clean(str(user, "full_name"), 100)))
        }
        return out
    }

    /** REST media lists, including saved posts, collections and a selected user's timeline. */
    fun mediaPage(body: String): Page<Reel> = restMediaPage(obj(body))

    private fun restMediaPage(o: JSONObject): Page<Reel> {
        if (o.optString("status") == "fail") throw BadResponse("media list failed")
        val items = o.optJSONArray("items") ?: throw BadResponse("no items")
        val out = ArrayList<Reel>()
        var skipped = 0
        for (i in 0 until minOf(items.length(), MAX_PAGE)) {
            val it = items.optJSONObject(i) ?: continue
            val r = reel(it.optJSONObject("media") ?: it)
            if (r != null) out.add(r) else skipped++
        }
        val cursor = str(o, "next_max_id")?.takeIf { CURSOR.matches(it) }
        return Page(out, cursor, o.optBoolean("more_available", false) && cursor != null, skipped)
    }

    /**
     * "Your activity" → Likes, a Bloks reply (liked_media_screen / liked_next): the liked items in the
     * site's order (newest like first) and the params of the liked_next action for the next page
     * (null = end). Items carry no video URLs; [likedInfo] reads those per item.
     */
    fun likedBloks(body: String): LikedList {
        val o = obj(body.trim().removePrefix("for (;;);"))
        val payload = o.optJSONObject("payload") ?: throw BadResponse("no bloks payload")
        val text = StringBuilder().also { collectStrings(payload, it, 0) }.toString()
        if (!text.contains("\"media_id\"") && !text.contains("liked_next")) throw BadResponse("not the likes screen")
        val refs = ArrayList<LikedRef>()
        val seen = HashSet<String>()
        for (r in Lispy.records(text, "media_id")) {
            if (refs.size >= MAX_PAGE) break
            val pk = (r["media_id"] as? String)?.substringBefore('_')?.takeIf { PK.matches(it) } ?: continue
            val code = (r["media_code"] as? String)?.takeIf { UrlPolicy.REEL_CODE.matches(it) } ?: continue
            if (!seen.add(pk)) continue
            refs.add(LikedRef(pk, code, Lispy.int(r["media_type"]) == 2))
        }
        val next = Lispy.records(text, "page_size").firstOrNull { it.containsKey("cursor") && it.containsKey("activity_center_params") }
            ?.let { r ->
                val p = JSONObject()
                for ((k, v) in r) if (v is String && v.length <= 20_000) p.put(k, v)
                p.takeIf { (p.optString("cursor").isNotEmpty()) }?.toString()
            }
        return LikedList(refs, next)
    }

    /** /api/v1/media/<pk>/info/ for a liked item: the playable reel (marked liked) or null (photo, carousel). */
    fun likedInfo(body: String): Reel? = mediaPage(body).items.firstOrNull()?.also { it.liked = true }

    private fun collectStrings(v: Any?, out: StringBuilder, depth: Int) {
        if (depth > 200 || out.length > 6_000_000) return
        when (v) {
            is String -> if (v.contains('(')) out.append(v).append('\n')
            is JSONObject -> v.keys().forEach { collectStrings(v.opt(it), out, depth + 1) }
            is JSONArray -> for (i in 0 until v.length()) collectStrings(v.opt(i), out, depth + 1)
        }
    }

    /**
     * Reads Bloks "lispy" expressions such as `(f4i, (dkc, "media_id", "media_code"), (dkc, "1_2", "Abc"))`:
     * a key tuple followed by a value tuple. Function names are minified and change between deploys, so
     * only the shape is relied on. Values: strings, null, atoms, nested tuples (a list, name first).
     */
    internal object Lispy {
        fun records(text: String, firstKey: String): List<Map<String, Any?>> {
            val out = ArrayList<Map<String, Any?>>()
            val re = Regex("\\(\\s*[A-Za-z0-9_]+\\s*,\\s*\"" + Regex.escape(firstKey) + "\"\\s*,")
            for (m in re.findAll(text)) {
                if (out.size >= 500) break
                try {
                    val r = Reader(text, m.range.first)
                    val keys = r.value() as? List<*> ?: continue
                    r.ws()
                    if (r.peek() != ',') continue
                    r.i++
                    val vals = r.value() as? List<*> ?: continue
                    val names = keys.drop(1)
                    if (names.any { it !is String } || vals.size - 1 != names.size) continue
                    out.add(names.indices.associate { names[it] as String to vals[it + 1] })
                } catch (e: Exception) {
                    continue   // truncated / unexpected shape: skip this one
                }
            }
            return out
        }

        /** `(ety, 2)` → 2. */
        fun int(v: Any?): Int? = ((v as? List<*>)?.getOrNull(1) as? String)?.toIntOrNull()

        private class Reader(val s: String, var i: Int) {
            fun peek(): Char = if (i < s.length) s[i] else throw IllegalStateException("end")
            fun ws() { while (i < s.length && s[i].isWhitespace()) i++ }

            fun value(depth: Int = 0): Any? {
                if (depth > 64) throw IllegalStateException("deep")
                ws()
                return when (peek()) {
                    '"' -> string()
                    '(' -> {
                        i++
                        val items = ArrayList<Any?>()
                        while (true) {
                            ws()
                            if (peek() == ')') { i++; break }
                            items.add(value(depth + 1))
                            ws()
                            when (peek()) {
                                ',' -> i++
                                ')' -> {}
                                else -> throw IllegalStateException("bad tuple")
                            }
                        }
                        items
                    }
                    else -> {
                        val start = i
                        while (i < s.length && s[i] != ',' && s[i] != ')' && !s[i].isWhitespace()) i++
                        val a = s.substring(start, i)
                        if (a == "null") null else a
                    }
                }
            }

            private fun string(): String {
                val start = i
                i++
                while (true) {
                    val c = peek()
                    if (c == '\\') i += 2 else if (c == '"') break else i++
                }
                i++
                return org.json.JSONTokener(s.substring(start, i)).nextValue() as String   // JSON-style escapes
            }
        }
    }

    /** One media dict; null unless it is a playable video with a valid pk and code. */
    fun reel(m: JSONObject): Reel? {
        val pk = (str(m, "pk") ?: str(m, "id")?.substringBefore('_'))?.takeIf { PK.matches(it) } ?: return null
        val code = str(m, "code")?.takeIf { UrlPolicy.REEL_CODE.matches(it) } ?: return null
        val videos = ArrayList<Video>()
        val seen = HashSet<String>()
        m.optJSONArray("video_versions")?.let { arr ->
            for (i in 0 until minOf(arr.length(), 12)) {
                val v = arr.optJSONObject(i) ?: continue
                val url = str(v, "url")?.takeIf { UrlPolicy.isMediaUrl(it) } ?: continue
                if (seen.add(url)) videos.add(Video(url, v.optInt("width", 0), v.optInt("height", 0)))
            }
        }
        val dash = str(m, "video_dash_manifest")?.takeIf { it.length in 100..200_000 && it.contains("<MPD") }
        if (videos.isEmpty() && dash == null) return null
        val w = m.optInt("original_width", videos.firstOrNull()?.width ?: 0)
        val h = m.optInt("original_height", videos.firstOrNull()?.height ?: 0)
        val savedIds = ArrayList<String>()
        m.optJSONArray("saved_collection_ids")?.let { a ->
            for (i in 0 until minOf(a.length(), 100)) (a.opt(i)?.toString())?.takeIf { PK.matches(it) }?.let { savedIds.add(it) }
        }
        val durS = m.optDouble("video_duration", Double.NaN)
        val durationMs = when {
            !durS.isNaN() && durS > 0 -> (durS * 1000).toLong()
            dash != null -> Renditions.dashDurationMs(dash)
            else -> 0L
        }
        return Reel(
            pk = pk,
            code = code,
            user = clean(m.optJSONObject("user")?.let { str(it, "username") }, 64),
            caption = clean(m.optJSONObject("caption")?.let { str(it, "text") }, 2200),
            likeCount = m.optInt("like_count", 0).coerceAtLeast(0),
            liked = m.optBoolean("has_liked", false),
            saved = m.optBoolean("has_viewer_saved", false) || savedIds.isNotEmpty(),
            savedCollections = savedIds,
            commentCount = m.optInt("comment_count", 0).coerceAtLeast(0),
            thumb = firstImage(m),
            durationMs = durationMs,
            width = w,
            height = h,
            videos = videos,
            dash = dash,
            trackingToken = token(m, "organic_tracking_token"),
            loggingToken = token(m, "logging_info_token"),
            inventorySource = token(m, "inventory_source"),
        )
    }

    /** /api/v1/media/<pk>/comments/: the caption first (if any), then the comments in order. */
    fun comments(body: String, preferGif: Boolean = false): List<Comment> {
        val o = obj(body)
        val arr = o.optJSONArray("comments") ?: throw BadResponse("no comments")
        val out = ArrayList<Comment>()
        o.optJSONObject("caption")?.let { c ->
            val text = clean(str(c, "text"), 2200)
            if (text.isNotEmpty()) {
                out.add(Comment(str(c, "pk") ?: "", clean(c.optJSONObject("user")?.let { str(it, "username") }, 64), text, null, 0, false, caption = true))
            }
        }
        for (i in 0 until arr.length()) {
            if (out.size >= MAX_COMMENTS) break
            val c = arr.optJSONObject(i) ?: continue
            val pk = str(c, "pk")?.takeIf { PK.matches(it) } ?: continue
            val text = clean(str(c, "text"), 2000)
            val media = gif(c, preferGif)
            if (text.isEmpty() && media == null) continue
            out.add(
                Comment(
                    pk, clean(c.optJSONObject("user")?.let { str(it, "username") }, 64), text, media,
                    c.optInt("comment_like_count", 0).coerceAtLeast(0), c.optBoolean("has_liked_comment", false),
                ),
            )
        }
        return out
    }

    /** PolarisProfileSavedTabContentQuery: "All posts" and named collections (audio / playlists skipped). */
    fun collections(body: String): Page<IgCollection> {
        val conn = obj(body).optJSONObject("data")?.optJSONObject("viewer")
            ?.optJSONObject("collections_unified_with_auto_collections") ?: throw BadResponse("no collections")
        val edges = conn.optJSONArray("edges") ?: throw BadResponse("no edges")
        val out = ArrayList<IgCollection>()
        for (i in 0 until minOf(edges.length(), UrlPolicy.MAX_COLLECTIONS)) {
            val n = edges.optJSONObject(i)?.optJSONObject("node") ?: continue
            val type = n.optString("__typename", "")
            val all = type == "IGAllMediaAutoCollection"
            if (!all && type != "MediaCollection") continue
            val id = str(n, "collection_id")?.takeIf { COLLECTION_ID.matches(it) } ?: continue
            val name = clean(str(n, "collection_name"), 100)
            if (name.isEmpty()) continue
            val cover = n.optJSONObject("cover_media")?.let { firstImage(it) }
                ?: n.optJSONArray("cover_media_list")?.optJSONObject(0)?.let { firstImage(it) }
            out.add(IgCollection(id, name, cover, all))
        }
        val info = conn.optJSONObject("page_info")
        val cursor = info?.let { str(it, "end_cursor") }?.takeIf { CURSOR.matches(it) }
        return Page(out, cursor, info?.optBoolean("has_next_page", false) == true && cursor != null)
    }

    /** A mutation reply: true when data.<root> is present and there are no errors. */
    fun mutationOk(body: String, root: String): Boolean {
        val o = try { obj(body) } catch (e: BadResponse) { return false }
        if (o.optJSONArray("errors")?.length() ?: 0 > 0) return false
        val d = o.optJSONObject("data") ?: return false
        return d.has(root) && !d.isNull(root)
    }

    private fun gif(c: JSONObject, preferGif: Boolean): String? {
        val images = c.optJSONObject("giphy_media_info")?.optJSONObject("images") ?: return null
        val fh = images.optJSONObject("fixed_height") ?: images.keys().asSequence().mapNotNull { images.optJSONObject(it) }.firstOrNull()
            ?: return null
        val gif = str(fh, "url")?.takeIf { UrlPolicy.isMediaUrl(it) }
        val webp = str(fh, "webp")?.takeIf { UrlPolicy.isMediaUrl(it) }
        return if (preferGif) gif ?: webp else webp ?: gif
    }

    /** A thumbnail around 480-720 px wide from image_versions2.candidates (first valid as fallback). */
    private fun firstImage(m: JSONObject): String? {
        val arr: JSONArray = m.optJSONObject("image_versions2")?.optJSONArray("candidates") ?: return null
        var best: String? = null
        var bestScore = Int.MAX_VALUE
        for (i in 0 until minOf(arr.length(), 30)) {
            val c = arr.optJSONObject(i) ?: continue
            val url = str(c, "url")?.takeIf { UrlPolicy.isMediaUrl(it) } ?: continue
            val w = c.optInt("width", 0)
            val score = if (w == 0) 10_000 else kotlin.math.abs(w - 480)
            if (score < bestScore) {
                best = url
                bestScore = score
            }
        }
        return best
    }

    private fun token(m: JSONObject, key: String): String =
        str(m, key)?.takeIf { it.length <= 2000 && it.none { ch -> ch.isWhitespace() } } ?: ""

    /** String or number field as a string; null when missing / JSON null. */
    private fun str(o: JSONObject, key: String): String? {
        if (!o.has(key) || o.isNull(key)) return null
        return when (val v = o.opt(key)) {
            is String -> v
            is Number -> if (v is Double || v is Float) v.toLong().toString() else v.toString()
            else -> null
        }
    }

    private fun clean(s: String?, max: Int): String =
        (s ?: "").replace(Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F]"), "").replace(Regex("[ \\t]+"), " ").trim().take(max)
}
