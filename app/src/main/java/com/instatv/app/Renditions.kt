package com.instatv.app

/**
 * Picks what the native player decodes for a reel. Pure, no android.*.
 *
 * The size cap is a portrait 1080x1920 frame (720x1280 on low-RAM devices, which is the middle
 * Instagram rendition for HD sources): nothing larger is decoded. A progressive MP4 inside the cap
 * is preferred (one file with audio: fastest start). Otherwise the DASH manifest is played with the
 * video track limited to the largest representation inside the cap. If nothing fits, the smallest
 * available rendition is used.
 */
object Renditions {
    data class Rep(val width: Int, val height: Int, val bandwidth: Int)

    sealed class Choice {
        abstract val width: Int
        abstract val height: Int
        data class Progressive(val url: String, override val width: Int, override val height: Int) : Choice()
        /** Play [manifest] with video limited to [width] x [height] (the chosen representation). */
        data class Dash(val manifest: String, override val width: Int, override val height: Int) : Choice()
    }

    fun capShort(lowEnd: Boolean) = if (lowEnd) 720 else 1080
    fun capLong(lowEnd: Boolean) = if (lowEnd) 1280 else 1920

    fun fits(w: Int, h: Int, lowEnd: Boolean): Boolean {
        if (w <= 0 || h <= 0) return false
        return minOf(w, h) <= capShort(lowEnd) && maxOf(w, h) <= capLong(lowEnd)
    }

    fun choose(reel: Reel, lowEnd: Boolean): Choice? = choose(reel.videos, reel.dash, lowEnd)

    fun choose(videos: List<Video>, dash: String?, lowEnd: Boolean): Choice? {
        val prog = videos.filter { fits(it.width, it.height, lowEnd) }.maxByOrNull { it.width.toLong() * it.height }
        if (prog != null) return Choice.Progressive(prog.url, prog.width, prog.height)
        val reps = if (dash != null) dashVideoReps(dash) else emptyList()
        val rep = reps.filter { fits(it.width, it.height, lowEnd) }.maxByOrNull { it.width.toLong() * it.height }
        if (rep != null && dash != null) return Choice.Dash(dash, rep.width, rep.height)
        // Nothing inside the cap: the smallest of what there is.
        val smallestProg = videos.minByOrNull { area(it.width, it.height) }
        val smallestRep = reps.minByOrNull { area(it.width, it.height) }
        return when {
            smallestRep != null && dash != null &&
                (smallestProg == null || area(smallestRep.width, smallestRep.height) < area(smallestProg.width, smallestProg.height)) ->
                Choice.Dash(dash, smallestRep.width, smallestRep.height)
            smallestProg != null -> Choice.Progressive(smallestProg.url, smallestProg.width, smallestProg.height)
            else -> null
        }
    }

    private fun area(w: Int, h: Int): Long = if (w <= 0 || h <= 0) Long.MAX_VALUE else w.toLong() * h

    private val REP = Regex("<Representation\\b([^>]*)>")
    private fun attr(attrs: String, name: String): String? =
        Regex("\\b$name=\"([^\"]*)\"").find(attrs)?.groupValues?.get(1)

    /** Video representations of an Instagram MPD (width, height, bandwidth). */
    fun dashVideoReps(mpd: String): List<Rep> {
        val out = ArrayList<Rep>()
        for (m in REP.findAll(mpd)) {
            val a = m.groupValues[1]
            val mime = attr(a, "mimeType") ?: ""
            val w = attr(a, "width")?.toIntOrNull() ?: continue
            val h = attr(a, "height")?.toIntOrNull() ?: continue
            if (mime.isNotEmpty() && !mime.startsWith("video/")) continue
            out.add(Rep(w, h, attr(a, "bandwidth")?.toIntOrNull() ?: 0))
            if (out.size >= 16) break
        }
        return out
    }

    private val DURATION = Regex("mediaPresentationDuration=\"PT(?:([0-9.]+)H)?(?:([0-9.]+)M)?(?:([0-9.]+)S)?\"")

    /** mediaPresentationDuration of an MPD in ms; 0 if absent. */
    fun dashDurationMs(mpd: String): Long {
        val m = DURATION.find(mpd) ?: return 0L
        val h = m.groupValues[1].toDoubleOrNull() ?: 0.0
        val min = m.groupValues[2].toDoubleOrNull() ?: 0.0
        val s = m.groupValues[3].toDoubleOrNull() ?: 0.0
        return ((h * 3600 + min * 60 + s) * 1000).toLong()
    }
}
