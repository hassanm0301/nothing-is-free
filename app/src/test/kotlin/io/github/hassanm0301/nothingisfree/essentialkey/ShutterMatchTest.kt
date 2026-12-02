package io.github.hassanm0301.nothingisfree.essentialkey

import io.github.hassanm0301.nothingisfree.essentialkey.shutter.ShutterMatch
import io.github.hassanm0301.nothingisfree.essentialkey.shutter.ViewFacts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShutterMatchTest {

    @Test
    fun `a shutter id wins over everything else`() {
        val views = listOf(
            ViewFacts("com.cam:id/mode_photo", "Photo", "Photo"),
            ViewFacts("com.cam:id/capture_hint", "Capture", null),
            ViewFacts("com.cam:id/shutter_button", null, null),
        )
        assertEquals(2, ShutterMatch.best(views))
    }

    @Test
    fun `a label finds the shutter when ids say nothing`() {
        val views = listOf(
            ViewFacts(null, "Gallery", null),
            ViewFacts(null, "Take photo", null),
            ViewFacts(null, "Switch camera", null),
        )
        assertEquals(1, ShutterMatch.best(views))
        assertEquals(0, ShutterMatch.best(listOf(ViewFacts(null, "Shutter", null))))
    }

    @Test
    fun `video, timer and settings buttons are never the shutter`() {
        val views = listOf(
            ViewFacts("com.cam:id/video_shutter", "Record video", null),
            ViewFacts("com.cam:id/shutter_timer", null, null),
            ViewFacts("com.cam:id/shutter_sound_setting", null, null),
            ViewFacts("com.cam:id/thumbnail", "Open gallery", null),
        )
        assertNull(ShutterMatch.best(views))
    }

    @Test
    fun `hidden, disabled or empty views don't count`() {
        assertEquals(0, ShutterMatch.score(ViewFacts("x:id/shutter", null, null, visible = false)))
        assertEquals(0, ShutterMatch.score(ViewFacts("x:id/shutter", null, null, enabled = false)))
        assertEquals(0, ShutterMatch.score(ViewFacts("x:id/shutter", null, null, width = 0)))
        assertTrue(ShutterMatch.score(ViewFacts("x:id/shutter", null, null)) > 0)
    }

    @Test
    fun `the package part of an id is ignored`() {
        // A camera package with "capture" in its name doesn't make every view a shutter.
        assertNull(ShutterMatch.best(listOf(ViewFacts("com.capture.cam:id/zoom", "Zoom", null))))
    }
}
