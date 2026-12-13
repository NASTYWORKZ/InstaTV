package com.instatv.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UrlPolicyTest {
    @Test fun allowsInstagramHosts() {
        assertTrue(UrlPolicy.isAllowedNavigation("https", "www.instagram.com"))
        assertTrue(UrlPolicy.isAllowedNavigation("https", "instagram.com"))
        assertTrue(UrlPolicy.isAllowedNavigation("https", "help.instagram.com"))
        assertTrue(UrlPolicy.isAllowedNavigation("HTTPS", "WWW.INSTAGRAM.COM"))
    }

    @Test fun blocksFacebookHosts() {
        assertFalse(UrlPolicy.isAllowedNavigation("https", "facebook.com"))
        assertFalse(UrlPolicy.isAllowedNavigation("https", "www.facebook.com"))
        assertFalse(UrlPolicy.isAllowedNavigation("https", "m.facebook.com"))
    }

    @Test fun blocksOtherHostsAndSchemes() {
        assertFalse(UrlPolicy.isAllowedNavigation("https", "evil.com"))
        assertFalse(UrlPolicy.isAllowedNavigation("https", "notinstagram.com"))
        assertFalse(UrlPolicy.isAllowedNavigation("https", "evilinstagram.com"))
        assertFalse(UrlPolicy.isAllowedNavigation("https", "instagram.com.evil.com"))
        assertFalse(UrlPolicy.isAllowedNavigation("intent", "www.instagram.com"))
        assertFalse(UrlPolicy.isAllowedNavigation("market", "details"))
        assertFalse(UrlPolicy.isAllowedNavigation("javascript", null))
        assertFalse(UrlPolicy.isAllowedNavigation(null, null))
    }

    @Test fun contentUrlsMustBeWwwInstagramHttps() {
        assertTrue(UrlPolicy.isInstagramContentUrl("https://www.instagram.com/reel/abc/"))
        assertTrue(UrlPolicy.isInstagramContentUrl("https://www.instagram.com/me/saved/fun/123/"))
        assertFalse(UrlPolicy.isInstagramContentUrl("http://www.instagram.com/reel/abc/"))
        assertFalse(UrlPolicy.isInstagramContentUrl("https://evil.com/reel/abc/"))
        assertFalse(UrlPolicy.isInstagramContentUrl("https://www.instagram.com@evil.com/"))
        assertFalse(UrlPolicy.isInstagramContentUrl("https://www.instagram.com:8443/"))
        assertFalse(UrlPolicy.isInstagramContentUrl("javascript:alert(1)"))
        assertFalse(UrlPolicy.isInstagramContentUrl("/reel/abc/"))
        assertFalse(UrlPolicy.isInstagramContentUrl(null))
    }

    @Test fun homePageIsDetected() {
        assertTrue(UrlPolicy.isHomePage("https://www.instagram.com/"))
        assertTrue(UrlPolicy.isHomePage("https://www.instagram.com"))
        assertTrue(UrlPolicy.isHomePage("https://www.instagram.com/?next=https%3A%2F%2Fwww.instagram.com%2Freels%2F"))
        assertFalse(UrlPolicy.isHomePage("https://www.instagram.com/reels/"))
        assertFalse(UrlPolicy.isHomePage("https://www.instagram.com/someone/saved/"))
        assertFalse(UrlPolicy.isHomePage("https://evil.example/"))
        assertFalse(UrlPolicy.isHomePage(null))
    }

    @Test fun videoPages() {
        assertTrue(UrlPolicy.isVideoPage("https://www.instagram.com/reels/"))
        assertTrue(UrlPolicy.isVideoPage("https://www.instagram.com/reels/abc/"))
        assertTrue(UrlPolicy.isVideoPage("https://www.instagram.com/reel/abc/"))
        assertTrue(UrlPolicy.isVideoPage("https://www.instagram.com/p/abc/"))
        assertFalse(UrlPolicy.isVideoPage("https://www.instagram.com/explore/"))
        assertFalse(UrlPolicy.isVideoPage("https://evil.example/reels/"))
    }

    @Test fun reelsFeed() {
        assertTrue(UrlPolicy.isReelsFeed("https://www.instagram.com/reels/"))
        assertTrue(UrlPolicy.isReelsFeed("https://www.instagram.com/reels/abc/"))
        assertFalse(UrlPolicy.isReelsFeed("https://www.instagram.com/reel/abc/"))
        assertFalse(UrlPolicy.isReelsFeed("https://www.instagram.com/p/abc/"))
    }

    @Test fun mediaUrls() {
        assertTrue(UrlPolicy.isMediaUrl("https://instagram.fbne12-1.fna.fbcdn.net/v/t51/a.jpg?x=1"))
        assertTrue(UrlPolicy.isMediaUrl("https://cdn.fbsbx.com/v/t59/a.gif"))
        assertTrue(UrlPolicy.isMediaUrl("https://media.giphy.com/media/x/giphy.gif"))
        assertTrue(UrlPolicy.isMediaUrl("https://scontent.cdninstagram.com/a.webp"))
        assertFalse(UrlPolicy.isMediaUrl("http://cdn.fbsbx.com/a.gif"))
        assertFalse(UrlPolicy.isMediaUrl("https://evilfbcdn.net/a.gif"))
        assertFalse(UrlPolicy.isMediaUrl("https://fbcdn.net.evil.com/a.gif"))
        assertFalse(UrlPolicy.isMediaUrl("https://user@cdn.fbsbx.com/a.gif"))
        assertFalse(UrlPolicy.isMediaUrl("data:image/gif;base64,AAA"))
        assertFalse(UrlPolicy.isMediaUrl(null))
    }

    @Test fun searchPages() {
        assertTrue(UrlPolicy.isSearchPage("https://www.instagram.com/explore/"))
        assertTrue(UrlPolicy.isSearchPage("https://www.instagram.com/explore/search/"))
        assertFalse(UrlPolicy.isSearchPage("https://www.instagram.com/reels/"))
    }

    @Test fun reelCodes() {
        assertEquals("Df-OENng8lk", UrlPolicy.reelCode("https://www.instagram.com/reels/Df-OENng8lk/"))
        assertEquals("Df-OENng8lk", UrlPolicy.reelCode("https://www.instagram.com/reel/Df-OENng8lk/"))
        assertEquals("DdY5BXpjvfa", UrlPolicy.reelCode("https://www.instagram.com/p/DdY5BXpjvfa/"))
        assertEquals(null, UrlPolicy.reelCode("https://www.instagram.com/reels/"))
        assertEquals(null, UrlPolicy.reelCode("https://www.instagram.com/explore/"))
        assertEquals(null, UrlPolicy.reelCode("https://evil.example/reel/Df-OENng8lk/"))
    }

    @Test fun pageMessageUnpacksKindAndJson() {
        assertEquals(Pair("comments", "[]"), UrlPolicy.unpackPageMessage("""{"k":"comments","d":"[]"}""", 1000))
        assertEquals(
            Pair("saveState", """{"code":"abc"}"""),
            UrlPolicy.unpackPageMessage("""{"k":"saveState","d":"{\"code\":\"abc\"}"}""", 1000),
        )
    }

    @Test fun pageMessageRejectsOtherShapes() {
        assertEquals(null, UrlPolicy.unpackPageMessage(null, 1000))
        assertEquals(null, UrlPolicy.unpackPageMessage("", 1000))
        assertEquals(null, UrlPolicy.unpackPageMessage("not json", 1000))
        assertEquals(null, UrlPolicy.unpackPageMessage("""["comments","[]"]""", 1000))
        assertEquals(null, UrlPolicy.unpackPageMessage("""{"d":"[]"}""", 1000))
        assertEquals(null, UrlPolicy.unpackPageMessage("""{"k":"comments"}""", 1000))
        assertEquals(null, UrlPolicy.unpackPageMessage("""{"k":1,"d":"[]"}""", 1000))
        assertEquals(null, UrlPolicy.unpackPageMessage("""{"k":null,"d":"[]"}""", 1000))
        assertEquals(null, UrlPolicy.unpackPageMessage("""{"k":"comments","d":[]}""", 1000))
    }

    @Test fun pageMessageJsonIsCapped() {
        assertEquals(Pair("ended", "xxxxx"), UrlPolicy.unpackPageMessage("""{"k":"ended","d":"xxxxx"}""", 5))
        assertEquals(null, UrlPolicy.unpackPageMessage("""{"k":"ended","d":"xxxxxx"}""", 5))
    }
}
