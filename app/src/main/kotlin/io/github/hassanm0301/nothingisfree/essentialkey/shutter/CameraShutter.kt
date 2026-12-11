package io.github.hassanm0301.nothingisfree.essentialkey.shutter

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

/**
 * Quick photo's second half: once the camera app has been opened, find its shutter button and tap
 * it. Android has no intent that makes a camera app take the photo itself, so the key's
 * accessibility service presses the button the way a finger would.
 *
 * It looks at the active window only while a quick photo is under way, at most [TIMEOUT_MS], and
 * only at the camera app's window; it reads view ids and labels to find the button and nothing else.
 */
class CameraShutter(private val service: AccessibilityService) {

    private val handler = Handler(Looper.getMainLooper())
    private var poll: Runnable? = null

    /**
     * Starts looking for the shutter of [cameraPackage] (any app but this one if null, as when
     * Android asks which camera to use) and taps it once found. [onFail] runs if it never shows.
     */
    fun press(cameraPackage: String?, onFail: () -> Unit) {
        cancel()
        val started = SystemClock.uptimeMillis()
        var seenAt = 0L
        val step = object : Runnable {
            override fun run() {
                val now = SystemClock.uptimeMillis()
                val root = cameraWindow(cameraPackage)
                val shutter = root?.let(::findShutter)
                when {
                    shutter == null && now - started >= TIMEOUT_MS -> {
                        poll = null
                        root?.let(::logViews)
                        onFail()
                    }
                    shutter == null -> {
                        seenAt = 0L
                        handler.postDelayed(this, POLL_MS)
                    }
                    seenAt == 0L || now - seenAt < READY_MS -> {
                        // Camera apps draw the button before the camera is ready for it.
                        if (seenAt == 0L) seenAt = now
                        handler.postDelayed(this, POLL_MS)
                    }
                    else -> {
                        poll = null
                        tap(shutter)
                    }
                }
            }
        }
        poll = step
        handler.post(step)
    }

    fun cancel() {
        poll?.let(handler::removeCallbacks)
        poll = null
    }

    /** The camera's window: the active one if it's the camera's, else any app window of the camera's. */
    private fun cameraWindow(cameraPackage: String?): AccessibilityNodeInfo? {
        fun isCamera(root: AccessibilityNodeInfo?): Boolean {
            val pkg = root?.packageName?.toString() ?: return false
            return if (cameraPackage != null) pkg == cameraPackage else pkg != service.packageName
        }
        service.rootInActiveWindow?.takeIf(::isCamera)?.let { return it }
        if (cameraPackage == null) return null
        return service.windows
            .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            .firstNotNullOfOrNull { w -> w.root?.takeIf(::isCamera) }
    }

    /** Every view of the window, breadth first, up to [MAX_VIEWS] of them. */
    private fun views(root: AccessibilityNodeInfo): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>()
        val queue = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
        while (queue.isNotEmpty() && out.size < MAX_VIEWS) {
            val node = queue.removeFirst()
            out += node
            for (i in 0 until node.childCount) node.getChild(i)?.let(queue::addLast)
        }
        return out
    }

    private fun AccessibilityNodeInfo.facts(): ViewFacts {
        val r = Rect().also(::getBoundsInScreen)
        return ViewFacts(
            viewId = viewIdResourceName,
            description = contentDescription,
            text = text,
            enabled = isEnabled,
            visible = isVisibleToUser,
            clickable = isClickable,
            width = r.width(),
            height = r.height(),
        )
    }

    private fun findShutter(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val nodes = views(root)
        return ShutterMatch.best(nodes.map { it.facts() })?.let(nodes::get)
    }

    /** A finger's tap on the button's middle; if Android won't send it, a click on the view instead. */
    private fun tap(node: AccessibilityNodeInfo) {
        val r = Rect().also(node::getBoundsInScreen)
        val path = Path().apply { moveTo(r.exactCenterX(), r.exactCenterY()) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, TAP_MS))
            .build()
        val sent = service.dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
            override fun onCancelled(gestureDescription: GestureDescription?) {
                click(node)
            }
        }, null)
        if (!sent) click(node)
    }

    private fun click(node: AccessibilityNodeInfo) {
        var n: AccessibilityNodeInfo? = node
        while (n != null && !n.isClickable) n = n.parent
        if (n?.performAction(AccessibilityNodeInfo.ACTION_CLICK) != true) Log.w(TAG, "The shutter didn't take the click")
    }

    /** No shutter found: what the camera's window has, so the match can be taught its names. */
    private fun logViews(root: AccessibilityNodeInfo) {
        Log.i(TAG, "No shutter in ${root.packageName}; its labelled views:")
        views(root).map { it.facts() }
            .filter { it.viewId != null || !it.description.isNullOrBlank() }
            .forEach { Log.i(TAG, "  id=${it.viewId} desc=${it.description} clickable=${it.clickable} ${it.width}x${it.height}") }
    }

    private companion object {
        const val TAG = "CameraShutter"
        const val POLL_MS = 40L
        const val READY_MS = 250L
        const val TIMEOUT_MS = 5_000L
        const val TAP_MS = 50L
        const val MAX_VIEWS = 400
    }
}
