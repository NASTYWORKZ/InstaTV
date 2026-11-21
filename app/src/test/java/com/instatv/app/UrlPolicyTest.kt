package com.instatv.app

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
}
