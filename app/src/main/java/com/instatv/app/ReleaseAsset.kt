package com.instatv.app

import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection

/** An APK described by stable release metadata from NASTYWORKZ/InstaTV. */
data class ReleaseAsset private constructor(
    val tag: String,
    private val size: Long,
    private val sha256: String,
) {
    init {
        require(TAG.matches(tag) && size in 1..MAX_BYTES && SHA256.matches(sha256))
    }

    private val fileName = "InstaTV-${tag.removePrefix("v")}.apk"
    private val downloadUrl = "$RELEASES/$tag/$fileName"

    /** Blocking. Returns a verified APK in [directory], or throws if it cannot be obtained. */
    @Throws(IOException::class)
    fun download(directory: File): File = download(directory) { it.openConnection() as HttpsURLConnection }

    internal fun download(directory: File, open: (URL) -> HttpsURLConnection): File {
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
            throw IOException("Cannot create release download directory")
        }
        val target = File(directory, fileName)
        if (isVerified(target)) return target

        val temp = File.createTempFile("instatv-", ".part", directory)
        try {
            fetch(temp, open)
            synchronized(publishLock) {
                if (isVerified(target)) return target
                if (!temp.renameTo(target)) {
                    // Some filesystems cannot rename over an existing file. The verified temp
                    // is already complete, so an invalid cache entry can be removed first.
                    if (!target.isFile || !target.delete() || !temp.renameTo(target)) {
                        throw IOException("Cannot publish verified release APK")
                    }
                }
            }
            return target
        } finally {
            temp.delete()
        }
    }

    private fun fetch(temp: File, open: (URL) -> HttpsURLConnection) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(120)
        var url = URL(downloadUrl)
        repeat(MAX_REDIRECTS + 1) { hop ->
            val connection = open(url)
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = remainingMillis(deadline, 10_000)
                connection.readTimeout = remainingMillis(deadline, 15_000)
                connection.setRequestProperty("Accept-Encoding", "identity")
                connection.setRequestProperty("User-Agent", "InstaTV")
                when (val status = connection.responseCode) {
                    HttpsURLConnection.HTTP_OK -> {
                        val length = connection.getHeaderField("Content-Length")
                        if (length != null && length.toLongOrNull() != size) {
                            throw IOException("Release APK content length does not match metadata")
                        }
                        connection.inputStream.use { input ->
                            temp.outputStream().use { output ->
                                val valid = verify(input) { buffer, count ->
                                    remainingMillis(deadline)
                                    output.write(buffer, 0, count)
                                }
                                if (!valid) {
                                    throw IOException("Release APK size or SHA-256 does not match metadata")
                                }
                            }
                        }
                        remainingMillis(deadline)
                        return
                    }
                    301, 302, 303, 307, 308 -> {
                        if (hop == MAX_REDIRECTS) throw IOException("Too many release APK redirects")
                        url = redirect(url, connection.getHeaderField("Location"))
                    }
                    else -> throw IOException("Release APK download returned HTTP $status")
                }
            } finally {
                connection.disconnect()
            }
        }
    }

    private fun redirect(current: URL, location: String?): URL {
        val next = try {
            current.toURI().resolve(URI(location ?: throw IOException("Release redirect has no Location")))
        } catch (_: java.net.URISyntaxException) {
            throw IOException("Invalid release APK redirect")
        }
        if (next.toString() == downloadUrl) return next.toURL()
        val host = next.host?.lowercase(Locale.ROOT)
        if (!next.scheme.equals("https", ignoreCase = true) || host !in RELEASE_CDNS ||
            next.rawUserInfo != null || next.rawFragment != null || next.port !in setOf(-1, 443) ||
            next.rawPath.isNullOrEmpty()
        ) {
            throw IOException("Untrusted release APK redirect")
        }
        return next.toURL()
    }

    private fun isVerified(file: File): Boolean {
        if (!file.isFile || file.length() != size) return false
        return try {
            file.inputStream().use { verify(it) }
        } catch (_: IOException) {
            false
        }
    }

    private fun verify(input: InputStream, write: (ByteArray, Int) -> Unit = { _, _ -> }): Boolean {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(32 * 1024)
        var remaining = size
        while (remaining > 0) {
            val count = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (count <= 0) return false
            digest.update(buffer, 0, count)
            write(buffer, count)
            remaining -= count
        }
        return input.read() == -1 && digest.digest().joinToString("") { "%02x".format(it) } == sha256
    }

    private fun remainingMillis(deadline: Long, maximum: Int = Int.MAX_VALUE): Int {
        val remaining = deadline - System.nanoTime()
        if (remaining <= 0 || Thread.currentThread().isInterrupted) {
            throw SocketTimeoutException("Release APK download deadline exceeded or interrupted")
        }
        return TimeUnit.NANOSECONDS.toMillis(remaining).coerceIn(1, maximum.toLong()).toInt()
    }

    companion object {
        private const val RELEASES = "https://github.com/NASTYWORKZ/InstaTV/releases/download"
        private const val MAX_BYTES = 128L * 1024 * 1024
        private const val MAX_REDIRECTS = 5
        private val TAG = Regex("v(0|[1-9][0-9]{0,9})\\.(0|[1-9][0-9]{0,9})\\.(0|[1-9][0-9]{0,9})")
        private val SHA256 = Regex("[0-9a-f]{64}")
        private val RELEASE_CDNS = setOf("release-assets.githubusercontent.com", "objects.githubusercontent.com", "github-releases.githubusercontent.com")
        private val publishLock = Any()

        fun parse(metadata: JSONObject): ReleaseAsset? {
            if (metadata.opt("draft") != false || metadata.opt("prerelease") != false) return null
            val tag = metadata.opt("tag_name") as? String ?: return null
            if (!TAG.matches(tag)) return null
            val fileName = "InstaTV-${tag.removePrefix("v")}.apk"
            val assets = metadata.optJSONArray("assets") ?: return null
            var result: ReleaseAsset? = null
            for (index in 0 until assets.length()) {
                val asset = assets.optJSONObject(index) ?: continue
                if (asset.opt("name") != fileName) continue
                if (result != null || asset.opt("browser_download_url") != "$RELEASES/$tag/$fileName") return null
                val size = when (val value = asset.opt("size")) {
                    is Int -> value.toLong()
                    is Long -> value
                    else -> return null
                }
                if (size !in 1..MAX_BYTES) return null
                val digest = asset.opt("digest") as? String ?: return null
                if (!digest.startsWith("sha256:")) return null
                val sha256 = digest.removePrefix("sha256:").lowercase(Locale.ROOT)
                if (!SHA256.matches(sha256)) return null
                result = ReleaseAsset(tag, size, sha256)
            }
            return result
        }
    }
}
