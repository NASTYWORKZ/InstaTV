package com.instatv.app

import org.junit.Assert.assertEquals
import org.junit.Test

class ResumePointTest {
    @Test fun samePkResumesAtTheSavedPosition() {
        val r = ResumePoint()
        r.save("111", 4_500L)
        assertEquals(4_500L, r.positionFor("111"))
    }

    @Test fun otherPkStartsAtZero() {
        val r = ResumePoint()
        r.save("111", 4_500L)
        assertEquals(0L, r.positionFor("222"))
    }

    @Test fun nothingSavedStartsAtZero() {
        assertEquals(0L, ResumePoint().positionFor("111"))
    }

    @Test fun saveWithoutReelStartsAtZeroForAnyPk() {
        val r = ResumePoint()
        r.save(null, 4_500L)
        assertEquals(0L, r.positionFor("111"))
        assertEquals(0L, r.positionFor("222"))
    }

    @Test fun laterSaveReplacesTheEarlierOne() {
        val r = ResumePoint()
        r.save("111", 4_500L)
        r.save("222", 900L)
        assertEquals(0L, r.positionFor("111"))
        assertEquals(900L, r.positionFor("222"))
    }
}
