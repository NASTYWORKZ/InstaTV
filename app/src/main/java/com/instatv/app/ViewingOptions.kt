package com.instatv.app

import android.content.SharedPreferences
import android.os.SystemClock

class ViewingOptions(private val prefs: SharedPreferences) {
    private fun index(key: String, count: Int, initial: Int = 0) =
        prefs.getInt(key, initial).coerceIn(0, count - 1)
    private fun cycle(key: String, count: Int, initial: Int = 0) {
        prefs.edit().putInt(key, (index(key, count, initial) + 1) % count).apply()
    }

    val quality get() = VideoQuality.values()[index("quality", VideoQuality.values().size)]
    val minimalist get() = index("minimal", 2) == 1
    val autoplay get() = index("loop", 2) == 0
    val history get() = index("private", 2) == 0
    val automaticUpdates get() = index("manualOnly", 2) == 0
    val brightness get() = listOf(0f, .3f, .6f, .85f)[index("light", 4, 2)]
    val intensity get() = listOf(.25f, .55f, .95f)[index("spread", 3, 1)]
    val response get() = listOf(280.0, AmbientGlow.TAU_MS, 50.0)[index("response", 3, 1)]
    private val durations = listOf(0, 15, 30, 45, 60, 90, 120)
    private var timerIndex = 0
    var deadline = 0L
        private set

    fun rows(version: String, newer: String?, status: String?, development: Boolean): List<PanelAdapter.Row> {
        fun option(key: String, label: String, value: String) = PanelAdapter.Row(label, value, key = key)
        fun state(on: Boolean) = if (on) "On" else "Off"
        val level = listOf("Low", "Medium", "High")
        val remaining = ((deadline - SystemClock.elapsedRealtime() + 59999) / 60000).coerceAtLeast(0)
        return listOf(
            PanelAdapter.Row("Playback", header = true),
            option("quality", "Video quality", when (quality) {
                VideoQuality.AUTO -> "Auto"
                VideoQuality.P720 -> "720p"
                VideoQuality.P1080 -> "1080p"
                VideoQuality.DATA_SAVER -> "Data saver"
            }),
            option("loop", "At the end of a reel", if (autoplay) "Play next" else "Loop"),
            option("sleep", "Sleep timer", if (remaining == 0L) "Off" else "$remaining min left"),
            option("minimal", "Minimal view", state(minimalist)),
            PanelAdapter.Row("Ambient glow", header = true),
            option("light", "Brightness", listOf("Off", "Low", "Medium", "High")[index("light", 4, 2)]),
            option("spread", "Intensity", level[index("spread", 3, 1)]),
            option("response", "Response", listOf("Slow", "Balanced", "Fast")[index("response", 3, 1)]),
            PanelAdapter.Row("Privacy and updates", header = true),
            option("private", "Watch history & resume", state(history)),
            option("manualOnly", if (development) "Check GitHub daily" else "Auto-download updates",
                if (automaticUpdates && !development) "Daily · Confirm on TV" else state(automaticUpdates)),
            option("update", if (newer != null && !development) "Install $newer" else "Check for updates",
                status ?: if (development) "Development build  $version" else "Installed  $version"),
            PanelAdapter.Row("Back to menu", key = "home")
        )
    }

    fun change(key: String) {
        when (key) {
            "quality" -> cycle(key, VideoQuality.values().size)
            "loop", "minimal", "private", "manualOnly" -> cycle(key, 2)
            "light" -> cycle(key, 4, 2)
            "spread", "response" -> cycle(key, 3, 1)
            "sleep" -> {
                timerIndex = (timerIndex + 1) % durations.size
                deadline = if (timerIndex == 0) 0L else SystemClock.elapsedRealtime() + durations[timerIndex] * 60000L
            }
        }
    }
    fun resetTimer() {
        deadline = 0L
        timerIndex = 0
    }
}
