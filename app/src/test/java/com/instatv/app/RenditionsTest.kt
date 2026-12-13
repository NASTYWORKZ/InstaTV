package com.instatv.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RenditionsTest {
    private fun mpd(vararg reps: Pair<Int, Int>): String =
        "<?xml version=\"1.0\"?><MPD mediaPresentationDuration=\"PT1M2.5S\"><Period><AdaptationSet contentType=\"video\">" +
            reps.joinToString("") { (w, h) ->
                "<Representation id=\"1v\" bandwidth=\"${w * 1000}\" mimeType=\"video/mp4\" width=\"$w\" height=\"$h\"><BaseURL>https://x</BaseURL></Representation>"
            } +
            "</AdaptationSet><AdaptationSet contentType=\"audio\"><Representation id=\"2a\" bandwidth=\"64000\" mimeType=\"audio/mp4\"/></AdaptationSet></Period></MPD>"

    private fun v(w: Int, h: Int) = Video("https://scontent.cdninstagram.com/$w.mp4", w, h)

    @Test fun progressiveInsideCapIsPreferred() {
        val c = Renditions.choose(listOf(v(720, 1280)), mpd(1080 to 1920, 720 to 1280), lowEnd = false)
        assertEquals(Renditions.Choice.Progressive("https://scontent.cdninstagram.com/720.mp4", 720, 1280), c)
    }

    @Test fun neverAbove1080WidePortrait() {
        // 1440-wide progressive is too big: DASH limited to the 1080 representation.
        val c = Renditions.choose(listOf(v(1440, 2560)), mpd(1440 to 2560, 1080 to 1920, 540 to 960), lowEnd = false)
        assertTrue(c is Renditions.Choice.Dash)
        assertEquals(1080, c!!.width)
        assertEquals(1920, c.height)
    }

    @Test fun lowEndPrefersTheMiddleRendition() {
        val c = Renditions.choose(listOf(v(1080, 1920)), mpd(1080 to 1920, 720 to 1280, 360 to 640), lowEnd = true)
        assertTrue(c is Renditions.Choice.Dash)
        assertEquals(720, c!!.width)
        // ... and a 720 progressive is fine as is.
        val p = Renditions.choose(listOf(v(720, 1280)), mpd(720 to 1280, 360 to 640), lowEnd = true)
        assertTrue(p is Renditions.Choice.Progressive)
    }

    @Test fun landscapeUsesTheShortSide() {
        val c = Renditions.choose(listOf(v(1280, 590)), null, lowEnd = true)
        assertEquals(1280, c!!.width)
        val big = Renditions.choose(listOf(v(1920, 1080)), null, lowEnd = true)
        assertEquals(1920, big!!.width)   // nothing smaller exists: smallest available
    }

    @Test fun nothingFitsTakesTheSmallest() {
        val c = Renditions.choose(listOf(v(2160, 3840)), mpd(1440 to 2560, 2160 to 3840), lowEnd = false)
        assertTrue(c is Renditions.Choice.Dash)
        assertEquals(1440, c!!.width)
        assertNull(Renditions.choose(emptyList(), null, lowEnd = false))
    }

    @Test fun explicitPresetsChooseTheBestAvailableSourceInsideTheirCaps() {
        val videos = listOf(v(360, 640), v(1440, 2560))
        val dash = mpd(1440 to 2560, 1080 to 1920, 1280 to 720)
        assertEquals(Renditions.Choice.Dash(dash, 1280, 720), Renditions.choose(videos, dash, false, VideoQuality.P720))
        assertEquals(Renditions.Choice.Dash(dash, 1080, 1920), Renditions.choose(videos, dash, true, VideoQuality.P1080))
        assertEquals(Renditions.Choice.Progressive(videos[0].url, 360, 640), Renditions.choose(videos, dash, true))
    }

    @Test fun dataSaverChoosesTheSmallestAvailableSource() {
        val videos = listOf(v(1080, 1920), v(540, 960))
        val smallerDash = mpd(720 to 1280, 360 to 640)
        val largerDash = mpd(720 to 1280)
        assertEquals(Renditions.Choice.Dash(smallerDash, 360, 640), Renditions.choose(videos, smallerDash, false, VideoQuality.DATA_SAVER))
        assertEquals(Renditions.Choice.Progressive(videos[1].url, 540, 960), Renditions.choose(videos, largerDash, false, VideoQuality.DATA_SAVER))
    }

    @Test fun dashTrackFilteringKeepsAdaptiveTracksOrEnforcesTheRequestedPreset() {
        val reps = listOf(
            Renditions.Rep(1440, 2560, 6_000_000),
            Renditions.Rep(1080, 1920, 4_000_000),
            Renditions.Rep(1280, 720, 2_000_000),
            Renditions.Rep(360, 640, 600_000),
            Renditions.Rep(360, 640, 300_000),
        )
        assertEquals(listOf(1, 2, 3, 4), Renditions.dashVideoIndices(reps, false, VideoQuality.AUTO))
        assertEquals(listOf(2, 3, 4), Renditions.dashVideoIndices(reps, true, VideoQuality.AUTO))
        assertEquals(listOf(2, 3, 4), Renditions.dashVideoIndices(reps, false, VideoQuality.P720))
        assertEquals(listOf(1, 2, 3, 4), Renditions.dashVideoIndices(reps, true, VideoQuality.P1080))
        assertEquals(listOf(4), Renditions.dashVideoIndices(reps, false, VideoQuality.DATA_SAVER))
        assertEquals(listOf(1), Renditions.dashVideoIndices(reps.take(2), false, VideoQuality.P720))
    }

    @Test fun parsesManifest() {
        val reps = Renditions.dashVideoReps(mpd(720 to 1280, 360 to 640))
        assertEquals(listOf(Renditions.Rep(720, 1280, 720000), Renditions.Rep(360, 640, 360000)), reps)
        assertEquals(62500L, Renditions.dashDurationMs(mpd(1 to 1)))
    }

    @Test fun realSampleManifest() {
        val r = IgParse.feedPage(javaClass.classLoader!!.getResource("ig/feed_page.json")!!.readText()).items[3]
        assertEquals(listOf(720 to 1280, 360 to 640), Renditions.dashVideoReps(r.dash!!).map { it.width to it.height })
        assertTrue(Renditions.choose(r, lowEnd = true) is Renditions.Choice.Progressive)
    }
}
