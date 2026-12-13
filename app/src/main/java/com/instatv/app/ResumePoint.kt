package com.instatv.app

/** Where playback stopped, tied to the reel it was for: another reel starts from 0. */
class ResumePoint {
    private var savedPk: String? = null
    private var savedMs = 0L

    fun save(pk: String?, positionMs: Long) {
        savedPk = pk
        savedMs = positionMs
    }

    /** The saved position if [pk] is the saved reel, else 0. */
    fun positionFor(pk: String): Long = if (pk == savedPk) savedMs else 0L
}
