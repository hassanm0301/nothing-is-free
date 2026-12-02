package io.github.hassanm0301.nothingisfree.essentialkey.camera

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.hardware.display.DisplayManager
import android.media.ImageReader
import android.media.MediaActionSound
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.view.Display
import androidx.core.os.HandlerCompat
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executor

/** How a quick photo went, reported on the main thread. */
enum class PhotoResult {
    SAVED,

    /** A photo is already being taken; this press is ignored. */
    BUSY,
    NO_PERMISSION,
    NO_CAMERA,

    /** Another app has the camera. */
    IN_USE,

    /**
     * Android refused the camera to an app without a screen showing. The caller can try again from
     * an activity ([QuickPhotoActivity]).
     */
    BLOCKED,
    FAILED,
}

/**
 * Takes a photo with the main back camera as fast as Camera2 allows, without opening a camera app:
 * open the camera, stream a small preview only so auto exposure and focus can settle (at most
 * [CaptureMath.MAX_SETTLE_MS]), take one full-size JPEG, close the camera and save it to
 * DCIM/Camera. A press of the key can [warmUp] the camera while the gesture is still being worked
 * out, so the photo itself only waits for the shutter.
 *
 * One photo at a time. Everything camera-side runs on one background thread; results come back on
 * the main thread.
 */
object QuickPhoto {

    private const val TAG = "QuickPhoto"

    /** A camera warmed for a press that didn't turn into a photo closes after this. */
    private const val WARM_IDLE_MS = 1_500L

    /** If a photo isn't saved by now, something is stuck: give up and close the camera. */
    private const val WATCHDOG_MS = 6_000L

    private const val JPEG_QUALITY: Byte = 95
    private const val ALBUM = "Camera"

    private val thread by lazy { HandlerThread("QuickPhoto").apply { start() } }
    private val camera: Handler by lazy { HandlerCompat.createAsync(thread.looper) }
    private val cameraExecutor = Executor { camera.post(it) }
    private val main = Handler(Looper.getMainLooper())

    // Camera thread only from here on.
    private var lens: Lens? = null
    private var sound: MediaActionSound? = null
    // Shot only ever holds the application context.
    @SuppressLint("StaticFieldLeak")
    private var shot: Shot? = null

    /**
     * Android has refused the camera to the key's service once, so photos go straight to
     * [QuickPhotoActivity] from then on rather than being refused again first.
     */
    @Volatile
    var blockedInBackground: Boolean = false
        private set

    /** The parts of the back camera's setup worth looking up once. */
    private class Lens(
        val id: String,
        val photo: Dim,
        val preview: Dim,
        val sensorOrientation: Int,
        val fixedFocus: Boolean,
        val continuousAf: Boolean,
    )

    fun hasPermission(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    /** Looks the back camera up and loads the shutter sound ahead of the first photo. */
    fun prewarm(context: Context) {
        val app = context.applicationContext
        camera.post {
            lensFor(app)
            loadSound()
        }
    }

    /**
     * Opens the camera and lets exposure and focus start settling, for a press that may yet become
     * a photo. Closes by itself after [WARM_IDLE_MS] if no photo is asked for; [coolDown] closes it
     * at once.
     */
    fun warmUp(context: Context) {
        if (blockedInBackground || !hasPermission(context)) return
        val app = context.applicationContext
        camera.post {
            val current = shot
            if (current != null) {
                current.keepWarm()
                return@post
            }
            val l = lensFor(app) ?: return@post
            loadSound()
            shot = Shot(app, l).also { it.open() }
        }
    }

    /** The press became something else: close a warmed camera that has no photo to take. */
    fun coolDown() {
        camera.post { shot?.takeIf { !it.wanted }?.close() }
    }

    /**
     * Takes a photo with the back camera; [onDone] runs on the main thread. [inBackground] says
     * no screen of this app is showing, so a [PhotoResult.BLOCKED] is remembered.
     */
    fun take(context: Context, inBackground: Boolean, onDone: (PhotoResult) -> Unit) {
        if (!hasPermission(context)) return onDone(PhotoResult.NO_PERMISSION)
        val app = context.applicationContext
        val done: (PhotoResult) -> Unit = { result ->
            if (inBackground && result == PhotoResult.BLOCKED) blockedInBackground = true
            onDone(result)
        }
        camera.post {
            val current = shot
            when {
                current?.wanted == true -> report(onDone, PhotoResult.BUSY)
                current != null -> current.request(done)
                else -> {
                    val l = lensFor(app) ?: return@post report(onDone, PhotoResult.NO_CAMERA)
                    loadSound()
                    shot = Shot(app, l).also {
                        it.request(done)
                        it.open()
                    }
                }
            }
        }
    }

    /** The key's service is going away: close the camera and free the sound. */
    fun release() {
        camera.post {
            shot?.close()
            sound?.release()
            sound = null
        }
    }

    private fun report(onDone: (PhotoResult) -> Unit, result: PhotoResult) {
        main.post { onDone(result) }
    }

    private fun loadSound() {
        if (sound == null) sound = MediaActionSound().apply { load(MediaActionSound.SHUTTER_CLICK) }
    }

    private fun lensFor(context: Context): Lens? {
        lens?.let { return it }
        val manager = context.getSystemService(CameraManager::class.java) ?: return null
        return try {
            manager.cameraIdList.firstNotNullOfOrNull { id -> lensOf(id, manager.getCameraCharacteristics(id)) }
        } catch (e: CameraAccessException) {
            Log.w(TAG, "Couldn't list cameras", e)
            null
        }?.also { lens = it }
    }

    /** The first back-facing camera an ordinary app can use; on phones that's the main one. */
    private fun lensOf(id: String, c: CameraCharacteristics): Lens? {
        if (c.get(CameraCharacteristics.LENS_FACING) != CameraCharacteristics.LENS_FACING_BACK) return null
        val caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: return null
        if (CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE !in caps) return null
        val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return null
        val photo = CaptureMath.pickPhotoSize(map.getOutputSizes(ImageFormat.JPEG).orEmpty().map { Dim(it.width, it.height) })
            ?: return null
        val preview = CaptureMath.pickPreviewSize(
            map.getOutputSizes(ImageFormat.PRIVATE).orEmpty().map { Dim(it.width, it.height) },
            photo,
        ) ?: return null
        val afModes = c.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: IntArray(0)
        return Lens(
            id = id,
            photo = photo,
            preview = preview,
            sensorOrientation = c.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90,
            fixedFocus = (c.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f) == 0f,
            continuousAf = CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE in afModes,
        )
    }

    /**
     * One opening of the camera: warm, then maybe one photo, then closed. Lives on the camera
     * thread; [close] is safe to call any number of times.
     */
    private class Shot(private val context: Context, private val lens: Lens) {

        private val manager = context.getSystemService(CameraManager::class.java)
        private val sensors = context.getSystemService(SensorManager::class.java)
        private val previewReader = ImageReader.newInstance(lens.preview.width, lens.preview.height, ImageFormat.PRIVATE, 3)
        private val jpegReader = ImageReader.newInstance(lens.photo.width, lens.photo.height, ImageFormat.JPEG, 1)
        private var device: CameraDevice? = null
        private var session: CameraCaptureSession? = null
        private var closed = false

        private var onDone: ((PhotoResult) -> Unit)? = null
        val wanted: Boolean get() = onDone != null
        private var fired = false

        private var firstFrameAt = 0L
        private var aeState: Int? = null
        private var afState: Int? = null
        private var orientation = CaptureMath.ORIENTATION_UNKNOWN

        private val idle = Runnable { if (!wanted) close() }
        private val watchdog = Runnable {
            Log.w(TAG, "The photo took too long; giving up")
            finish(PhotoResult.FAILED)
        }
        private val settleTimeout = Runnable { if (wanted && session != null) fire() }

        private val gravity = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val o = CaptureMath.orientationFromGravity(event.values[0], event.values[1], event.values[2])
                if (o != CaptureMath.ORIENTATION_UNKNOWN) orientation = o
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }

        fun open() {
            previewReader.setOnImageAvailableListener({ r -> r.acquireLatestImage()?.close() }, camera)
            jpegReader.setOnImageAvailableListener({ r -> onJpeg(r) }, camera)
            sensors?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
                sensors.registerListener(gravity, it, SensorManager.SENSOR_DELAY_GAME, camera)
            }
            if (!wanted) camera.postDelayed(idle, WARM_IDLE_MS)
            try {
                manager.openCamera(lens.id, cameraExecutor, deviceCallback)
            } catch (e: CameraAccessException) {
                Log.w(TAG, "Couldn't open the camera (${e.reason})", e)
                finish(
                    when (e.reason) {
                        CameraAccessException.CAMERA_DISABLED -> PhotoResult.BLOCKED
                        CameraAccessException.CAMERA_IN_USE, CameraAccessException.MAX_CAMERAS_IN_USE -> PhotoResult.IN_USE
                        else -> PhotoResult.FAILED
                    },
                )
            } catch (e: SecurityException) {
                // The permission is granted, so this is Android withholding it from the background.
                Log.w(TAG, "Camera refused", e)
                finish(PhotoResult.BLOCKED)
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "No camera ${lens.id}", e)
                QuickPhoto.lens = null
                finish(PhotoResult.NO_CAMERA)
            }
        }

        fun keepWarm() {
            if (wanted) return
            camera.removeCallbacks(idle)
            camera.postDelayed(idle, WARM_IDLE_MS)
        }

        /** A photo is wanted: take it as soon as the preview has settled. */
        fun request(callback: (PhotoResult) -> Unit) {
            onDone = callback
            camera.removeCallbacks(idle)
            camera.postDelayed(watchdog, WATCHDOG_MS)
            if (session != null) {
                scheduleSettleTimeout()
                if (firstFrameAt != 0L && isSettled()) fire()
            }
        }

        private fun scheduleSettleTimeout() {
            camera.removeCallbacks(settleTimeout)
            val waited = if (firstFrameAt == 0L) 0L else SystemClock.elapsedRealtime() - firstFrameAt
            camera.postDelayed(settleTimeout, (CaptureMath.MAX_SETTLE_MS - waited).coerceAtLeast(0L))
        }

        private val deviceCallback = object : CameraDevice.StateCallback() {
            override fun onOpened(cd: CameraDevice) {
                device = cd
                if (closed) return cd.close()
                configure(cd)
            }

            override fun onDisconnected(cd: CameraDevice) {
                device = cd
                // Taken by an app with more right to it, or by Android once we're in the background.
                finish(if (session == null) PhotoResult.BLOCKED else PhotoResult.IN_USE)
            }

            override fun onError(cd: CameraDevice, error: Int) {
                device = cd
                Log.w(TAG, "Camera error $error")
                finish(
                    when (error) {
                        CameraDevice.StateCallback.ERROR_CAMERA_DISABLED -> PhotoResult.BLOCKED
                        CameraDevice.StateCallback.ERROR_CAMERA_IN_USE,
                        CameraDevice.StateCallback.ERROR_MAX_CAMERAS_IN_USE,
                        -> PhotoResult.IN_USE
                        else -> PhotoResult.FAILED
                    },
                )
            }
        }

        private fun configure(cd: CameraDevice) {
            val outputs = listOf(OutputConfiguration(previewReader.surface), OutputConfiguration(jpegReader.surface))
            val config = SessionConfiguration(
                SessionConfiguration.SESSION_REGULAR,
                outputs,
                cameraExecutor,
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(s: CameraCaptureSession) {
                        session = s
                        if (closed) return s.close()
                        startPreview(cd, s)
                    }

                    override fun onConfigureFailed(s: CameraCaptureSession) {
                        Log.w(TAG, "Couldn't configure the camera")
                        finish(PhotoResult.FAILED)
                    }
                },
            )
            try {
                cd.createCaptureSession(config)
            } catch (e: CameraAccessException) {
                Log.w(TAG, "Couldn't start a session", e)
                finish(PhotoResult.FAILED)
            } catch (e: IllegalStateException) {
                // The camera closed meanwhile.
                finish(PhotoResult.FAILED)
            }
        }

        private fun CaptureRequest.Builder.auto() {
            set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
            set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
            if (lens.continuousAf) {
                set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            }
        }

        private fun startPreview(cd: CameraDevice, s: CameraCaptureSession) {
            try {
                val request = cd.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                    addTarget(previewReader.surface)
                    auto()
                }.build()
                s.setSingleRepeatingRequest(request, cameraExecutor, previewCallback)
                if (wanted) scheduleSettleTimeout()
            } catch (e: CameraAccessException) {
                Log.w(TAG, "Couldn't start the preview", e)
                finish(PhotoResult.FAILED)
            } catch (e: IllegalStateException) {
                finish(PhotoResult.FAILED)
            }
        }

        private val previewCallback = object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureCompleted(s: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
                if (firstFrameAt == 0L) {
                    firstFrameAt = SystemClock.elapsedRealtime()
                    if (wanted) scheduleSettleTimeout()
                }
                aeState = result.get(CaptureResult.CONTROL_AE_STATE)
                afState = result.get(CaptureResult.CONTROL_AF_STATE)
                if (wanted && !fired && isSettled()) fire()
            }
        }

        private fun isSettled() = CaptureMath.settled(
            aeState,
            afState,
            fixedFocus = lens.fixedFocus || !lens.continuousAf,
            sinceFirstFrameMs = SystemClock.elapsedRealtime() - firstFrameAt,
        )

        /** Takes the photo with whatever exposure and focus the preview has reached. */
        private fun fire() {
            if (fired || closed) return
            val cd = device ?: return
            val s = session ?: return
            fired = true
            camera.removeCallbacks(settleTimeout)
            try {
                val still = cd.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                    addTarget(jpegReader.surface)
                    auto()
                    set(CaptureRequest.JPEG_ORIENTATION, CaptureMath.jpegOrientation(lens.sensorOrientation, deviceOrientation()))
                    set(CaptureRequest.JPEG_QUALITY, JPEG_QUALITY)
                }.build()
                s.stopRepeating()
                s.capture(still, object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureStarted(s: CameraCaptureSession, r: CaptureRequest, timestamp: Long, frame: Long) {
                        sound?.play(MediaActionSound.SHUTTER_CLICK)
                    }

                    override fun onCaptureFailed(s: CameraCaptureSession, r: CaptureRequest, failure: CaptureFailure) {
                        Log.w(TAG, "Capture failed (${failure.reason})")
                        finish(PhotoResult.FAILED)
                    }
                }, camera)
            } catch (e: CameraAccessException) {
                Log.w(TAG, "Couldn't take the photo", e)
                finish(PhotoResult.FAILED)
            } catch (e: IllegalStateException) {
                finish(PhotoResult.FAILED)
            }
        }

        /** Which way up the phone is: the accelerometer if it has spoken, else the screen's rotation. */
        private fun deviceOrientation(): Int {
            if (orientation != CaptureMath.ORIENTATION_UNKNOWN) return orientation
            val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
            return CaptureMath.orientationFromDisplayRotation(display?.rotation ?: 0)
        }

        private fun onJpeg(reader: ImageReader) {
            val bytes = reader.acquireNextImage()?.use { image ->
                val buffer = image.planes[0].buffer
                ByteArray(buffer.remaining()).also { buffer.get(it) }
            } ?: return
            // The camera is done with: let other apps have it before the file is written.
            val callback = onDone
            onDone = null
            close()
            val uri = save(bytes)
            if (callback != null) report(callback, if (uri != null) PhotoResult.SAVED else PhotoResult.FAILED)
        }

        private fun save(jpeg: ByteArray): Uri? {
            val now = System.currentTimeMillis()
            val name = "IMG_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date(now)) + ".jpg"
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/$ALBUM")
                put(MediaStore.Images.Media.DATE_TAKEN, now)
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val uri = try {
                resolver.insert(collection, values)
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "Couldn't add the photo", e)
                null
            } ?: return null
            return try {
                resolver.openOutputStream(uri)?.use { it.write(jpeg) } ?: throw IOException("No stream for $uri")
                resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
                uri
            } catch (e: IOException) {
                Log.w(TAG, "Couldn't write the photo", e)
                resolver.delete(uri, null, null)
                null
            }
        }

        /** Ends this shot with [result], told to whoever asked for the photo. */
        private fun finish(result: PhotoResult) {
            val callback = onDone
            onDone = null
            close()
            if (callback != null) {
                report(callback, result)
            } else if (result == PhotoResult.BLOCKED) {
                // Only the key's service warms the camera up, so this was refused in the background.
                blockedInBackground = true
            }
        }

        fun close() {
            if (closed) return
            closed = true
            camera.removeCallbacks(idle)
            camera.removeCallbacks(watchdog)
            camera.removeCallbacks(settleTimeout)
            sensors?.unregisterListener(gravity)
            try {
                session?.close()
            } catch (e: IllegalStateException) {
                Log.w(TAG, "Session already closed", e)
            }
            device?.close()
            previewReader.close()
            jpegReader.close()
            if (shot === this) shot = null
            onDone?.let { callback ->
                onDone = null
                report(callback, PhotoResult.FAILED)
            }
        }
    }
}

/** What to tell the user about a quick photo, or null to say nothing. */
fun PhotoResult.message(): String? = when (this) {
    PhotoResult.SAVED -> "Photo saved"
    PhotoResult.BUSY -> null
    PhotoResult.NO_PERMISSION -> "Quick photo needs camera access: Essential key › Permissions"
    PhotoResult.NO_CAMERA -> "No back camera found"
    PhotoResult.IN_USE -> "The camera is in use"
    PhotoResult.BLOCKED -> "Android didn't allow the camera"
    PhotoResult.FAILED -> "Couldn't take the photo"
}
