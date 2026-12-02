package io.github.hassanm0301.nothingisfree.essentialkey.camera

import kotlin.math.atan2
import kotlin.math.roundToInt

/** A width and height in pixels: android.util.Size without the Android runtime, so it tests on the JVM. */
data class Dim(val width: Int, val height: Int) {
    val area: Long get() = width.toLong() * height
    val aspect: Float get() = width.toFloat() / height
}

/**
 * The quick photo's decisions that need no camera: which sizes to stream, when the picture is good
 * enough to take, and which way up it is.
 */
object CaptureMath {

    /** The preview only feeds auto exposure and focus, so it stays small: about 720p at most. */
    private const val MAX_PREVIEW_AREA = 1280L * 960

    /** The photo is taken this long after the first preview frame even if exposure or focus hasn't settled. */
    const val MAX_SETTLE_MS = 700L

    /** The orientation listener's "unknown": the phone is lying flat. */
    const val ORIENTATION_UNKNOWN = -1

    /**
     * Photos stop at about 12.5 MP, what a 50 MP sensor makes by binning: a full-resolution
     * readout takes noticeably longer to capture and encode.
     */
    private const val MAX_PHOTO_AREA = 4096L * 3072

    /** The photo: the largest JPEG size up to [MAX_PHOTO_AREA], or the smallest if all are larger. */
    fun pickPhotoSize(sizes: List<Dim>): Dim? =
        sizes.filter { it.area <= MAX_PHOTO_AREA }.maxByOrNull { it.area } ?: sizes.minByOrNull { it.area }

    /**
     * The preview: the largest small size with the photo's shape, so exposure and focus look at
     * the same scene; failing that the largest small size, and failing that the smallest of all.
     */
    fun pickPreviewSize(sizes: List<Dim>, photo: Dim): Dim? {
        val small = sizes.filter { it.area <= MAX_PREVIEW_AREA }
        return small.filter { kotlin.math.abs(it.aspect - photo.aspect) < 0.01f }.maxByOrNull { it.area }
            ?: small.maxByOrNull { it.area }
            ?: sizes.minByOrNull { it.area }
    }

    /**
     * Whether to take the photo now. Auto exposure must have settled (converged, locked, or wanting
     * the flash, which the quick photo doesn't wait for), and a lens that focuses must have stopped
     * scanning. A camera that doesn't report a state counts as settled, and [MAX_SETTLE_MS] after
     * the first frame the photo is taken whatever the states say.
     *
     * @param aeState CaptureResult.CONTROL_AE_STATE, or null if not reported.
     * @param afState CaptureResult.CONTROL_AF_STATE, or null if not reported.
     * @param fixedFocus the lens can't focus, so its focus state means nothing.
     */
    fun settled(aeState: Int?, afState: Int?, fixedFocus: Boolean, sinceFirstFrameMs: Long): Boolean {
        if (sinceFirstFrameMs >= MAX_SETTLE_MS) return true
        val exposure = aeState == null || aeState == AE_CONVERGED || aeState == AE_LOCKED || aeState == AE_FLASH_REQUIRED
        val focus = fixedFocus || afState == null || afState == AF_PASSIVE_FOCUSED ||
            afState == AF_PASSIVE_UNFOCUSED || afState == AF_FOCUSED_LOCKED || afState == AF_NOT_FOCUSED_LOCKED
        return exposure && focus
    }

    /**
     * How far the phone is turned clockwise from upright, 0 to 359, from the accelerometer's x, y
     * and z: the same sum as android.view.OrientationEventListener. [ORIENTATION_UNKNOWN] when it
     * lies too flat to tell.
     */
    fun orientationFromGravity(x: Float, y: Float, z: Float): Int {
        val gx = -x
        val gy = -y
        val gz = -z
        if ((gx * gx + gy * gy) * 4 < gz * gz) return ORIENTATION_UNKNOWN
        val angle = Math.toDegrees(atan2(-gy, gx).toDouble()).toFloat()
        return Math.floorMod(90 - angle.roundToInt(), 360)
    }

    /** How far the phone is turned clockwise, from the display's Surface.ROTATION_* (0 to 3). */
    fun orientationFromDisplayRotation(rotation: Int): Int = Math.floorMod(-rotation * 90, 360)

    /**
     * CaptureRequest.JPEG_ORIENTATION for a back camera, as its documentation works it out: the
     * phone's turn to the nearest quarter, plus the sensor's own mounting angle.
     */
    fun jpegOrientation(sensorOrientation: Int, deviceOrientation: Int): Int {
        if (deviceOrientation == ORIENTATION_UNKNOWN) return Math.floorMod(sensorOrientation, 360)
        val quarter = (deviceOrientation + 45) / 90 * 90
        return Math.floorMod(sensorOrientation + quarter, 360)
    }

    // CaptureResult state values (CameraMetadata), copied so this file needs no Android classes.
    private const val AE_CONVERGED = 2
    private const val AE_LOCKED = 3
    private const val AE_FLASH_REQUIRED = 4
    private const val AF_PASSIVE_FOCUSED = 2
    private const val AF_FOCUSED_LOCKED = 4
    private const val AF_NOT_FOCUSED_LOCKED = 5
    private const val AF_PASSIVE_UNFOCUSED = 6
}
