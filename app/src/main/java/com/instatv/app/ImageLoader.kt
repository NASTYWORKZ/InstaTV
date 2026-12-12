package com.instatv.app

import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.View
import android.widget.ImageView
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.util.concurrent.Executors

/**
 * Loads comment GIFs / collection covers into ImageViews off the main thread. Only URLs passing
 * [UrlPolicy.isMediaUrl] are fetched; bytes are kept in a small in-memory LRU cache and decoded
 * per view (animated GIF / WebP on API 28+, first frame below that).
 */
object ImageLoader {
    private const val MAX_BYTES = 6 * 1024 * 1024        // per image
    private const val CACHE_BYTES = 16 * 1024 * 1024
    private const val MAX_SIDE = 640                      // decoded size cap (px)

    private val io = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())
    private val cache = object : LruCache<String, ByteArray>(CACHE_BYTES) {
        override fun sizeOf(key: String, value: ByteArray) = value.size
    }
    private val jobs = LatestJobs<ImageView>()   // the running download per view: cancelled on rebind / recycle

    /**
     * Shows [url] in [view] (GONE while loading / on failure if [hideUntilLoaded]). A download still running for
     * [view] is cancelled. Main thread only: it is called from RecyclerView binding, and [jobs] is not synchronized.
     */
    fun load(view: ImageView, url: String?, hideUntilLoaded: Boolean) {
        jobs.cancel(view)
        view.tag = url
        if (Build.VERSION.SDK_INT >= 28) (view.drawable as? AnimatedImageDrawable)?.stop()
        view.setImageDrawable(null)
        if (hideUntilLoaded) view.visibility = View.GONE
        if (url == null || !UrlPolicy.isMediaUrl(url)) return
        val res = view.resources
        val tmpDir = File(view.context.cacheDir, "img")
        jobs.replace(view, io.submit {
            val d = try {
                val bytes = cache.get(url) ?: fetch(url)?.also { cache.put(url, it) }
                bytes?.let { decode(it, res, url, tmpDir) }
            } catch (e: Exception) {
                null
            }
            main.post {
                if (view.tag != url || d == null) return@post
                view.setImageDrawable(d)
                view.visibility = View.VISIBLE
                if (Build.VERSION.SDK_INT >= 28 && d is AnimatedImageDrawable) d.start()
            }
        })
    }

    /** Stops the download for [view]: its row was recycled or no longer shows an image in it. */
    fun cancel(view: ImageView) = jobs.cancel(view)

    private fun fetch(url: String): ByteArray? {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 8000
            c.readTimeout = 10000
            c.instanceFollowRedirects = false   // a redirect could leave the allowed hosts
            if (c.responseCode != 200) return null
            val out = ByteArrayOutputStream()
            c.inputStream.use { input ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (Thread.currentThread().isInterrupted) return null   // cancelled: stop, nothing partial is cached
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > MAX_BYTES) return null
                }
            }
            return out.toByteArray()
        } finally {
            c.disconnect()
        }
    }

    private fun decode(bytes: ByteArray, res: android.content.res.Resources, url: String, tmpDir: File): Drawable? {
        if (Build.VERSION.SDK_INT >= 28) {
            // Android 9 crashes the process when an animated image decodes from a ByteBuffer on its
            // animation thread (no JNI env there): give it a file instead.
            val src = if (Build.VERSION.SDK_INT == 28) {
                tmpDir.mkdirs()
                val f = File(tmpDir, Integer.toHexString(url.hashCode()) + "_" + bytes.size)
                if (!f.exists()) {
                    f.writeBytes(bytes)
                    tmpDir.listFiles()?.takeIf { it.size > 60 }?.let { all ->
                        all.sortedBy { it.lastModified() }.take(all.size - 40).forEach { it.delete() }
                    }
                }
                ImageDecoder.createSource(f)
            } else {
                ImageDecoder.createSource(ByteBuffer.wrap(bytes))
            }
            return ImageDecoder.decodeDrawable(src) { decoder, info, _ ->
                val w = info.size.width
                val h = info.size.height
                val scale = minOf(1f, MAX_SIDE.toFloat() / maxOf(w, h))
                if (scale < 1f) decoder.setTargetSize((w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1))
            }
        }
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        var sample = 1
        while (maxOf(opts.outWidth, opts.outHeight) / sample > MAX_SIDE) sample *= 2
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return null
        return BitmapDrawable(res, bmp)
    }
}
