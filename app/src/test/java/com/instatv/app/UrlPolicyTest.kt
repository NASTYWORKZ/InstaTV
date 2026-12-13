package com.instatv.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UrlPolicyTest {
    @Test fun facebookNavigationShowsHelpWithoutGrantingAccess() {
        assertTrue(UrlPolicy.isFacebookSignInHost("https", "www.facebook.com"))
        assertTrue(UrlPolicy.isFacebookSignInHost("https", "facebook.com"))
        assertFalse(UrlPolicy.isFacebookSignInHost("https", "notfacebook.com"))
        assertFalse(UrlPolicy.isFacebookSignInHost("https", "facebook.com.example.org"))
        assertFalse(UrlPolicy.isFacebookSignInHost("http", "m.facebook.com"))
        assertFalse(UrlPolicy.isAllowedNavigation("https", "www.facebook.com"))
    }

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

}
