package com.instatv.app

import android.app.ActivityManager
import android.content.Context

/** Low-RAM / low-end devices (e.g. a Fire TV Stick) get lighter background work. */
object DeviceTier {
    private const val LOW_END_TOTAL_RAM = 2_500_000_000L

    fun isLowEnd(context: Context): Boolean {
        val am = context.getSystemService(ActivityManager::class.java) ?: return false
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        return am.isLowRamDevice || mi.totalMem < LOW_END_TOTAL_RAM
    }
}
