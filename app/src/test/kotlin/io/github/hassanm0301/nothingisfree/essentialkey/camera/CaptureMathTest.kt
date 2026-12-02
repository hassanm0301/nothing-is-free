package io.github.hassanm0301.nothingisfree.essentialkey.camera

import android.hardware.camera2.CameraMetadata
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureMathTest {

    @Test
    fun `the photo is the largest jpeg size up to a binned 50 MP sensor's`() {
        val sizes = listOf(Dim(1920, 1080), Dim(8160, 6120), Dim(4080, 3060), Dim(4000, 3000), Dim(640, 480))
        assertEquals(Dim(4080, 3060), CaptureMath.pickPhotoSize(sizes))
        assertEquals(Dim(8160, 6120), CaptureMath.pickPhotoSize(listOf(Dim(8160, 6120), Dim(9000, 7000))))
        assertNull(CaptureMath.pickPhotoSize(emptyList()))
    }

    @Test
    fun `the preview is the largest small size with the photo's shape`() {
        val sizes = listOf(Dim(4080, 3060), Dim(1920, 1080), Dim(1280, 960), Dim(1280, 720), Dim(640, 480))
        assertEquals(Dim(1280, 960), CaptureMath.pickPreviewSize(sizes, Dim(4080, 3060)))
        assertEquals(Dim(1280, 720), CaptureMath.pickPreviewSize(sizes, Dim(3840, 2160)))
    }

    @Test
    fun `without a matching shape the preview is the largest small size, then the smallest`() {
        assertEquals(Dim(1280, 720), CaptureMath.pickPreviewSize(listOf(Dim(1280, 720), Dim(3000, 3000)), Dim(4000, 3000)))
        assertEquals(Dim(1920, 1440), CaptureMath.pickPreviewSize(listOf(Dim(4000, 3000), Dim(1920, 1440)), Dim(4000, 3000)))
    }

    @Test
    fun `the photo waits for exposure and focus to settle`() {
        val ae = CameraMetadata.CONTROL_AE_STATE_CONVERGED
        val af = CameraMetadata.CONTROL_AF_STATE_PASSIVE_FOCUSED
        assertTrue(CaptureMath.settled(ae, af, fixedFocus = false, sinceFirstFrameMs = 0))
        assertFalse(CaptureMath.settled(CameraMetadata.CONTROL_AE_STATE_SEARCHING, af, false, 100))
        assertFalse(CaptureMath.settled(ae, CameraMetadata.CONTROL_AF_STATE_PASSIVE_SCAN, false, 100))
        assertFalse(CaptureMath.settled(ae, CameraMetadata.CONTROL_AF_STATE_INACTIVE, false, 100))
        assertTrue(CaptureMath.settled(CameraMetadata.CONTROL_AE_STATE_FLASH_REQUIRED, CameraMetadata.CONTROL_AF_STATE_PASSIVE_UNFOCUSED, false, 100))
    }

    @Test
    fun `a fixed focus lens or an unreported state doesn't hold the photo up`() {
        val ae = CameraMetadata.CONTROL_AE_STATE_CONVERGED
        assertTrue(CaptureMath.settled(ae, CameraMetadata.CONTROL_AF_STATE_INACTIVE, fixedFocus = true, sinceFirstFrameMs = 0))
        assertTrue(CaptureMath.settled(null, null, fixedFocus = false, sinceFirstFrameMs = 0))
    }

    @Test
    fun `the photo is taken anyway once the wait runs out`() {
        val searching = CameraMetadata.CONTROL_AE_STATE_SEARCHING
        val scanning = CameraMetadata.CONTROL_AF_STATE_PASSIVE_SCAN
        assertFalse(CaptureMath.settled(searching, scanning, false, CaptureMath.MAX_SETTLE_MS - 1))
        assertTrue(CaptureMath.settled(searching, scanning, false, CaptureMath.MAX_SETTLE_MS))
    }

    @Test
    fun `orientation from gravity matches the orientation listener`() {
        // The accelerometer reads +9.8 along whichever axis points up. Upright, that's y.
        assertEquals(0, CaptureMath.orientationFromGravity(0f, 9.8f, 0f))
        // Turned clockwise, the left edge (-x) is on top: 90, as OrientationEventListener says.
        assertEquals(90, CaptureMath.orientationFromGravity(-9.8f, 0f, 0f))
        // Turned anticlockwise, the right edge (+x) is on top.
        assertEquals(270, CaptureMath.orientationFromGravity(9.8f, 0f, 0f))
        assertEquals(180, CaptureMath.orientationFromGravity(0f, -9.8f, 0f))
        assertEquals(CaptureMath.ORIENTATION_UNKNOWN, CaptureMath.orientationFromGravity(0.5f, 0.5f, 9.8f))
    }

    @Test
    fun `display rotation counts the other way`() {
        assertEquals(0, CaptureMath.orientationFromDisplayRotation(0))
        assertEquals(270, CaptureMath.orientationFromDisplayRotation(1))
        assertEquals(180, CaptureMath.orientationFromDisplayRotation(2))
        assertEquals(90, CaptureMath.orientationFromDisplayRotation(3))
    }

    @Test
    fun `jpeg orientation adds the phone's turn to the sensor's`() {
        assertEquals(90, CaptureMath.jpegOrientation(90, 0))
        assertEquals(90, CaptureMath.jpegOrientation(90, 30))
        assertEquals(180, CaptureMath.jpegOrientation(90, 60))
        assertEquals(0, CaptureMath.jpegOrientation(90, 270))
        assertEquals(90, CaptureMath.jpegOrientation(90, 350))
        assertEquals(90, CaptureMath.jpegOrientation(90, CaptureMath.ORIENTATION_UNKNOWN))
    }
}
