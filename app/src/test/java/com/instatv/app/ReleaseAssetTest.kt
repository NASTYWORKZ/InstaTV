package com.instatv.app

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.URL
import java.nio.file.Files
import java.security.cert.Certificate
import javax.net.ssl.HttpsURLConnection

class ReleaseAssetTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun selectsExactStableAsset() {
        val other = asset().put("name", "InstaTV-1.2.3-debug.apk")
        val metadata = metadata().put("assets", JSONArray().put(other).put(asset()))
        assertEquals("v1.2.3", ReleaseAsset.parse(metadata)?.tag)
    }

    @Test fun rejectsDraftsPrereleasesAndNonVersionTags() {
        for (flag in listOf("draft", "prerelease")) {
            assertNull(ReleaseAsset.parse(metadata().put(flag, true)))
            assertNull(ReleaseAsset.parse(metadata().apply { remove(flag) }))
        }
        for (tag in listOf("1.2.3", "v1.2.3-rc.1", "v1.2.3+build", "v1.02.3", "v1.2.3/../v1.2.3")) {
            assertNull(ReleaseAsset.parse(metadata().put("tag_name", tag)))
        }
    }

    @Test fun rejectsMissingInvalidOrAmbiguousAssets() {
        val invalid = listOf(
            asset().put("name", "instatv-1.2.3.apk"),
            asset().put("browser_download_url", "$DOWNLOAD?extra=1"),
            asset().put("browser_download_url", DOWNLOAD.replace("NASTYWORKZ", "another-owner")),
            asset().put("browser_download_url", DOWNLOAD.replace("https", "http")),
            asset().put("browser_download_url", DOWNLOAD.replace("github.com", "github.com@elsewhere.example")),
            asset().apply { remove("digest") },
            asset().put("digest", "sha256:abcd"),
            asset().put("digest", "sha512:${"a".repeat(64)}"),
            asset().put("size", 0),
            asset().put("size", -1),
            asset().put("size", "3"),
            asset().put("size", 3.5),
            asset().put("size", 128L * 1024 * 1024 + 1),
        )
        for (candidate in invalid) assertNull(candidate.toString(), ReleaseAsset.parse(metadata(candidate)))
        assertNull(ReleaseAsset.parse(metadata().put("assets", JSONArray().put(asset()).put(asset()))))
    }

    @Test fun followsTrustedRedirectThenReusesVerifiedFile() {
        val release = requireNotNull(ReleaseAsset.parse(metadata()))
        val requested = mutableListOf<String>()
        val file = release.download(temp.root) { url ->
            requested.add(url.toExternalForm())
            if (url.toExternalForm() == DOWNLOAD) Response(url, 302, mapOf("Location" to CDN))
            else Response(url, 200, mapOf("Content-Length" to "3"), "abc")
        }
        assertEquals(listOf(DOWNLOAD, CDN), requested)
        assertEquals(NAME, file.name)
        assertArrayEquals("abc".toByteArray(), file.readBytes())
        assertEquals(file, release.download(temp.root) { error("Verified cache must avoid network") })
        assertEquals(listOf(NAME), temp.root.list()?.toList())
    }

    @Test fun blocksUntrustedRedirectsBeforeOpeningThem() {
        val release = requireNotNull(ReleaseAsset.parse(metadata()))
        val blocked = listOf(
            CDN.replace("https", "http"),
            CDN.replace(".com", ".com.example"),
            CDN.replace(".com", ".com:444"),
            CDN.replace("https://", "https://user@"),
            "https://raw.githubusercontent.com/NASTYWORKZ/InstaTV/main/$NAME",
            "https://github.com/another/project/releases/download/v1.2.3/$NAME",
            "$DOWNLOAD#fragment",
        )
        for (location in blocked) {
            assertThrows(IOException::class.java) {
                release.download(temp.root) { url ->
                    assertEquals(DOWNLOAD, url.toExternalForm())
                    Response(url, 302, mapOf("Location" to location))
                }
            }
        }
        assertTrue(temp.root.list().orEmpty().isEmpty())
    }

    @Test fun limitsRedirects() {
        val release = requireNotNull(ReleaseAsset.parse(metadata()))
        var requests = 0
        assertThrows(IOException::class.java) {
            release.download(temp.root) { url ->
                requests++
                Response(url, 302, mapOf("Location" to CDN))
            }
        }
        assertEquals(6, requests)
        assertTrue(temp.root.list().orEmpty().isEmpty())
    }

    @Test fun rejectsBadDownloadAndCleansTempFile() {
        val release = requireNotNull(ReleaseAsset.parse(metadata()))
        for (body in listOf("ab", "abd", "abcd")) {
            assertThrows(IOException::class.java) {
                release.download(temp.root) { url -> Response(url, 200, body = body) }
            }
            assertTrue(temp.root.list().orEmpty().isEmpty())
        }
        assertThrows(IOException::class.java) {
            release.download(temp.root) { url -> Response(url, 200, mapOf("Content-Length" to "4"), "abc") }
        }
        assertTrue(temp.root.list().orEmpty().isEmpty())
    }

    @Test fun replacesSameSizeCorruptCacheOnlyAfterVerification() {
        val release = requireNotNull(ReleaseAsset.parse(metadata()))
        val stale = File(temp.root, NAME).apply { writeText("abd") }
        assertThrows(IOException::class.java) {
            release.download(temp.root) { url -> Response(url, 200, body = "bad") }
        }
        assertEquals("abd", stale.readText())
        assertEquals(stale, release.download(temp.root) { url -> Response(url, 200, body = "abc") })
        assertEquals("abc", stale.readText())
        assertEquals(listOf(NAME), temp.root.list()?.toList())
    }

    private class Response(
        url: URL,
        private val status: Int,
        private val headers: Map<String, String> = emptyMap(),
        private val body: String = "",
    ) : HttpsURLConnection(url) {
        override fun getResponseCode(): Int {
            assertTrue(!instanceFollowRedirects && connectTimeout > 0 && readTimeout > 0)
            return status
        }
        override fun getHeaderField(name: String): String? = headers[name]
        override fun getInputStream() = body.byteInputStream()
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
        override fun getCipherSuite() = "unused"
        override fun getLocalCertificates(): Array<Certificate>? = null
        override fun getServerCertificates(): Array<Certificate> = emptyArray()
    }

    companion object {
        private const val NAME = "InstaTV-1.2.3.apk"
        private const val DOWNLOAD = "https://github.com/NASTYWORKZ/InstaTV/releases/download/v1.2.3/$NAME"
        private const val CDN = "https://release-assets.githubusercontent.com/github-production-release-asset-2/asset?token=test"

        private fun asset() = JSONObject()
            .put("name", NAME)
            .put("browser_download_url", DOWNLOAD)
            .put("size", 3)
            .put("digest", "sha256:ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")

        private fun metadata(asset: JSONObject = asset()) = JSONObject()
            .put("tag_name", "v1.2.3")
            .put("draft", false)
            .put("prerelease", false)
            .put("assets", JSONArray().put(asset))

        /** Standalone live smoke check. Pipe the repository's latest-release JSON into this entry point. */
        @JvmStatic fun main(args: Array<String>) {
            val metadata = JSONObject(System.`in`.bufferedReader().use { it.readText() })
            val release = requireNotNull(ReleaseAsset.parse(metadata)) { "No eligible live release APK" }
            val directory = Files.createTempDirectory("instatv-release-smoke-").toFile()
            try {
                val downloaded = release.download(directory)
                assertEquals(downloaded, release.download(directory) { error("Live APK cache failed verification") })
                println("Verified ${release.tag}: ${downloaded.name}, ${downloaded.length()} bytes")
            } finally {
                directory.deleteRecursively()
            }
        }
    }
}
