package com.instatv.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ColumnGeometryTest {
    @Test fun fullHdTvAtDensity2() {
        val g = ColumnGeometry.compute(1920, 1080, 2f)
        assertEquals(608, g.width)
        assertEquals(1080, g.height)
        assertEquals(656, g.left)
        assertEquals(656, g.side)
        // CSS viewport = px / (density * scale): 412 wide, about 9:16 tall
        assertEquals(412f, g.width / (2f * g.pageScale), 0.01f)
        assertEquals(732f, g.height / (2f * g.pageScale), 1f)
    }

    @Test fun viewportMetaContent() {
        val v = ColumnGeometry.compute(1920, 1080, 2f).viewportContent()
        assertTrue(v, v.startsWith("width=412, initial-scale=0.7379, minimum-scale=0.7379, maximum-scale=0.7379"))
    }

    @Test fun wideViewportFillsTheSameColumn() {
        val v = ColumnGeometry.compute(1920, 1080, 2f).viewportContent(1000)
        assertTrue(v, v.startsWith("width=1000, initial-scale=0.3040,"))
    }

    @Test fun mapsScreenPointsIntoTheWebView() {
        val g = ColumnGeometry.compute(1920, 1080, 2f)
        assertEquals(0f, g.toWebX(656f), 0.01f)
        assertEquals(608f, g.toWebX(656f + 608f), 0.01f)
        assertEquals(1080f, g.toWebY(1080f), 0.01f)
    }

    @Test fun narrowScreenIsClampedToScreenWidth() {
        val g = ColumnGeometry.compute(500, 1080, 1f)
        assertEquals(500, g.width)
        assertEquals(0, g.left)
    }
}
