package com.instatv.app

enum class VideoQuality { AUTO, P720, P1080, DATA_SAVER }

/** Chooses a progressive source or a set of DASH video representations. */
object Renditions {
    data class Rep(val width: Int, val height: Int, val bandwidth: Int)

    sealed class Choice {
        abstract val width: Int
        abstract val height: Int
        data class Progressive(val url: String, override val width: Int, override val height: Int) : Choice()
        /** [width] and [height] estimate the display size until Media3 reports the decoded size. */
        data class Dash(val manifest: String, override val width: Int, override val height: Int) : Choice()
    }

    fun capShort(lowEnd: Boolean) = if (lowEnd) 720 else 1080
    fun capLong(lowEnd: Boolean) = if (lowEnd) 1280 else 1920

    fun fits(w: Int, h: Int, lowEnd: Boolean): Boolean = fits(w, h, lowEnd, VideoQuality.AUTO)

    private fun fits(w: Int, h: Int, lowEnd: Boolean, quality: VideoQuality): Boolean {
        if (w <= 0 || h <= 0) return false
        val cappedAt720 = quality == VideoQuality.P720 || (quality == VideoQuality.AUTO && lowEnd)
        return minOf(w, h) <= capShort(cappedAt720) && maxOf(w, h) <= capLong(cappedAt720)
    }

    fun choose(reel: Reel, lowEnd: Boolean, quality: VideoQuality = VideoQuality.AUTO): Choice? =
        choose(reel.videos, reel.dash, lowEnd, quality)

    fun choose(videos: List<Video>, dash: String?, lowEnd: Boolean, quality: VideoQuality = VideoQuality.AUTO): Choice? =
        choose(videos, dash, lowEnd, quality, ::dashVideoReps)

    internal fun choose(
        videos: List<Video>,
        dash: String?,
        lowEnd: Boolean,
        quality: VideoQuality,
        videoReps: (String) -> List<Rep>,
    ): Choice? {
        val progressive = videos.filter { fits(it.width, it.height, lowEnd, quality) }
            .maxByOrNull { area(it.width, it.height) }
        if (quality == VideoQuality.AUTO && progressive != null) return progressive.toChoice()

        val reps = dash?.let(videoReps).orEmpty()
        val rep = dashVideoIndices(reps, lowEnd, quality).map(reps::get).maxByOrNull { area(it.width, it.height) }
        if (quality != VideoQuality.DATA_SAVER) {
            if (dash != null && rep != null && fits(rep.width, rep.height, lowEnd, quality) &&
                (progressive == null || area(rep.width, rep.height) > area(progressive.width, progressive.height))
            ) return Choice.Dash(dash, rep.width, rep.height)
            if (progressive != null) return progressive.toChoice()
        }

        val smallest = videos.minByOrNull { area(it.width, it.height) }
        if (dash != null && rep != null &&
            (smallest == null || area(rep.width, rep.height) < area(smallest.width, smallest.height))
        ) return Choice.Dash(dash, rep.width, rep.height)
        return smallest?.toChoice()
    }

    /** Applied per DASH period. Keep compatible alternatives within the preset's cap. */
    internal fun dashVideoIndices(reps: List<Rep>, lowEnd: Boolean, quality: VideoQuality): List<Int> {
        if (quality != VideoQuality.DATA_SAVER) {
            val fitting = reps.indices.filter { fits(reps[it].width, reps[it].height, lowEnd, quality) }
            if (fitting.isNotEmpty()) return fitting
        }
        val smallest = reps.minOfOrNull { area(it.width, it.height) } ?: return emptyList()
        val matching = reps.indices.filter { area(reps[it].width, reps[it].height) == smallest }
        if (quality != VideoQuality.DATA_SAVER) return matching

        val lowestBitrate = matching.map { reps[it].bandwidth }.filter { it > 0 }.minOrNull() ?: return matching
        return matching.filter { reps[it].bandwidth == lowestBitrate }
    }

    private fun Video.toChoice() = Choice.Progressive(url, width, height)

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
