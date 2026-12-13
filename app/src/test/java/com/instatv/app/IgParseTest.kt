package com.instatv.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class IgParseTest {
    private fun res(name: String): String =
        javaClass.classLoader!!.getResource("ig/$name")!!.readText()

    @Test fun feedPage() {
        val p = IgParse.feedPage(res("feed_page.json"))
        assertEquals(4, p.items.size)
        assertTrue(p.hasMore)
        assertEquals("CURSOR_1327", p.cursor)
        val r = p.items[0]
        assertEquals("1000000007919", r.pk)
        assertEquals("C000023757x", r.code)
        assertEquals("user_1", r.user)
        assertEquals("sample text 1", r.caption)
        assertEquals(58, r.likeCount)
        assertFalse(r.liked)
        assertFalse(r.saved)                       // has_viewer_saved is null in this feed
        assertEquals(24, r.commentCount)
        assertEquals(1280, r.width)
        assertEquals(590, r.height)
        assertEquals(3, r.videos.size)             // three types (redaction gave each its own URL)
        assertTrue(r.dash!!.contains("<MPD"))
        assertEquals(62400L, r.durationMs)         // from the MPD
        assertTrue(UrlPolicy.isMediaUrl(r.thumb))
        assertEquals(720, p.items[3].width)
        assertEquals(1280, p.items[3].height)
    }

    @Test fun savedPosts() {
        val p = IgParse.mediaPage(res("saved_posts.json"))
        assertEquals(3, p.items.size)
        assertTrue(p.hasMore)
        assertEquals("CURSOR_1956", p.cursor)
        val r = p.items[0]
        assertTrue(r.saved)
        assertEquals(listOf("1000000514735"), r.savedCollections)
        assertEquals(22058L, r.durationMs)
        assertEquals(720, r.videos[0].width)
    }

    @Test fun comments() {
        val c = IgParse.comments(res("comments.json"))
        assertEquals(7, c.size)
        assertTrue(c[0].caption)
        assertEquals("sample text 5", c[0].text)
        assertEquals("user_5", c[0].user)
        assertFalse(c[1].caption)
        assertEquals("user_10", c[1].user)
        assertEquals(1293, c[1].likeCount)
        assertNull(c[1].media)
        // GIF comment: no text, webp from giphy_media_info
        assertEquals("", c[2].text)
        assertEquals("https://cdn.fbsbx.com/v/redacted_48.webp?efg=x", c[2].media)
        assertTrue(c[3].liked)
        assertEquals("1000000364274", c[3].pk)
    }

    @Test fun fireTvPrefersGifAndFallsBackToSafeWebp() {
        val body = res("comments.json")
        val gif = "https://cdn.fbsbx.com/v/redacted_47.gif?efg=x"
        val webp = "https://cdn.fbsbx.com/v/redacted_48.webp?efg=x"
        assertEquals(gif, IgParse.comments(body, preferGif = true)[2].media)
        val unsafe = body.replace(gif, "https://example.org/other.gif")
        assertTrue(unsafe != body)
        assertEquals(webp, IgParse.comments(unsafe, preferGif = true)[2].media)
    }

    @Test fun collections() {
        val p = IgParse.collections(res("collections.json"))
        assertEquals(2, p.items.size)
        assertFalse(p.hasMore)
        assertTrue(p.items[0].all)
        assertEquals("ALL_MEDIA_AUTO_COLLECTION", p.items[0].id)
        assertEquals("All Posts", p.items[0].name)
        assertTrue(UrlPolicy.isMediaUrl(p.items[0].cover))
        assertFalse(p.items[1].all)
        assertEquals("1000000514735", p.items[1].id)
        assertEquals("Collection 654", p.items[1].name)
        assertTrue(UrlPolicy.isMediaUrl(p.items[1].cover))
    }

    @Test fun likedBloks() {
        val l = IgParse.likedBloks(res("liked_next.json"))
        assertEquals(9, l.refs.size)
        assertEquals("1000000301705", l.refs[0].pk)           // "<pk>_<owner>" → pk
        assertEquals("C1000000301767x", l.refs[0].code)
        assertTrue(l.refs[0].video)
        assertFalse(l.refs[1].video)                          // the photo (media_type 1) is not played
        assertEquals(8, l.refs.count { it.video })
        val next = org.json.JSONObject(l.next!!)
        assertEquals("9", next.getString("page_size"))
        assertTrue(next.getString("cursor").startsWith("CURSOR_"))
        assertTrue(next.getString("activity_center_params").contains("\"initial_cursor\": \"INITIAL_CURSOR\""))
        assertEquals(setOf("page_size", "activity_center_params", "cursor", "container_id", "element_id"), next.keys().asSequence().toSet())
    }

    @Test fun likedBloksEndAndErrors() {
        val last = "for (;;);{\"payload\":{\"layout\":{\"bloks_payload\":{\"tree\":{\"x\":\"(a1, (b2, \\\"media_id\\\", \\\"media_code\\\", \\\"media_type\\\"), (b2, \\\"123_9\\\", \\\"Abc_12-x\\\", (c3, 2)))\"}}}}}"
        val l = IgParse.likedBloks(last)
        assertEquals(listOf(LikedRef("123", "Abc_12-x", true)), l.refs)
        assertNull(l.next)
        for (body in listOf("for (;;);{\"error\":1357001,\"errorSummary\":\"x\"}", "<html>", "for (;;);{\"payload\":{\"layout\":{}}}")) {
            try {
                IgParse.likedBloks(body)
                fail("accepted: $body")
            } catch (e: IgParse.BadResponse) { /* expected */ }
        }
    }

    @Test fun likedInfo() {
        val media = org.json.JSONObject(res("saved_posts.json")).getJSONArray("items").getJSONObject(0).getJSONObject("media")
        media.remove("has_liked")
        val body = org.json.JSONObject().put("items", org.json.JSONArray().put(media)).put("num_results", 1)
            .put("more_available", false).put("status", "ok").toString()
        val r = IgParse.likedInfo(body)!!
        assertTrue(r.liked)                                   // a liked item reads "Liked" even without has_liked
        assertEquals(22058L, r.durationMs)
        assertNull(IgParse.likedInfo("{\"items\":[{\"pk\":\"123\",\"code\":\"Abc_12-x\",\"media_type\":1}],\"status\":\"ok\"}"))
    }

    @Test fun photosAreSkippedAndCounted() {
        val p = IgParse.mediaPage(res("saved_posts.json"))
        assertEquals(3, p.items.size)
        assertEquals(1, p.skipped)                    // the fourth item is a photo (no video): dropped and counted
    }

    @Test fun accountSearchKeepsRankAndExactIdsAcrossWebShapes() {
        val graphql = """{"data":{"xdt_api__v1__fbsearch__topsearch_connection":{"users":[
            {"position":0,"user":{"pk":9007199254740993,"username":"example.co","full_name":" Example  Co "}},
            {"position":1,"user":{"pk":"42","username":"second","full_name":null}},
            {"position":2,"user":{"pk":"42","username":"repeat"}},
            {"position":3,"user":{"pk":"43","username":"../../invalid"}},
            {"position":4,"user":{"pk":2.5,"username":"invalid_id"}},
            {"position":5,"hashtag":{"name":"example"}}
        ]}}}"""
        assertEquals(listOf(SearchUser("9007199254740993", "example.co", "Example Co"), SearchUser("42", "second", "")),
            IgParse.searchUsers(graphql))
        assertEquals(listOf(SearchUser("733", "another", "Another")), IgParse.searchUsers(
            """{"status":"ok","users":[{"id": "opaque", "pk_id":"733","username":"another","full_name":"Another"}]}"""))
    }

    @Test fun emptyAccountSearchIsDistinctFromUnsupportedSearch() {
        assertTrue(IgParse.searchUsers("""{"users":[],"status":"ok"}""").isEmpty())
        for (body in listOf("""{"data":{}}""", """{"users":[],"status":"fail"}""", """{"users":null}""")) {
            try {
                IgParse.searchUsers(body)
                fail("accepted $body")
            } catch (e: IgParse.BadResponse) { /* expected */ }
        }
    }

    @Test fun badResponsesThrow() {
        for (body in listOf("", "<!DOCTYPE html><html>", "{\"data\":{}}", "{\"require_login\":true}",
            "{\"message\":\"checkpoint_required\",\"status\":\"fail\"}", "{\"items\": 3}")) {
            try {
                IgParse.feedPage(body)
                fail("feed accepted: $body")
            } catch (e: IgParse.BadResponse) { /* expected */ }
        }
        try {
            IgParse.comments("{\"status\":\"ok\"}")
            fail()
        } catch (e: IgParse.BadResponse) { /* expected */ }
    }

    @Test fun reelRejectsUnsafeOrUnplayable() {
        val ok = "{\"pk\":\"123\",\"code\":\"Abc_12-x\",\"video_versions\":[{\"url\":\"https://scontent.cdninstagram.com/v/a.mp4\",\"width\":720,\"height\":1280}]}"
        assertEquals("123", IgParse.reel(org.json.JSONObject(ok))!!.pk)
        val evilUrl = ok.replace("https://scontent.cdninstagram.com", "https://evil.example.com")
        assertNull(IgParse.reel(org.json.JSONObject(evilUrl)))
        val badCode = ok.replace("Abc_12-x", "../../x")
        assertNull(IgParse.reel(org.json.JSONObject(badCode)))
        val photo = "{\"pk\":\"123\",\"code\":\"Abc_12-x\"}"
        assertNull(IgParse.reel(org.json.JSONObject(photo)))
    }

    @Test fun mutationReplies() {
        assertTrue(IgParse.mutationOk("{\"data\":{\"xig_media_like\":{\"success\":true}}}", "xig_media_like"))
        assertFalse(IgParse.mutationOk("{\"data\":{\"xig_media_like\":null},\"errors\":[{\"message\":\"x\"}]}", "xig_media_like"))
        assertFalse(IgParse.mutationOk("<html>", "xig_media_like"))
    }
}
