package io.github.hassanm0301.nothingisfree.essentialkey.shutter

/**
 * What the shutter search knows about one view of the camera app: plain data, so the matching
 * tests on the JVM. [viewId] is the full resource name (`com.nothing.camera:id/shutter_button`).
 */
data class ViewFacts(
    val viewId: String?,
    val description: CharSequence?,
    val text: CharSequence?,
    val enabled: Boolean = true,
    val visible: Boolean = true,
    val clickable: Boolean = true,
    val width: Int = 100,
    val height: Int = 100,
)

/**
 * Picks the camera app's shutter button out of its views. No camera app publishes how to press its
 * shutter, so this goes by what shutter buttons are called: an id with "shutter" in it first, then
 * a label such as "Shutter" or "Take photo". Anything about video, timers or settings is passed over.
 */
object ShutterMatch {

    private val ID_WORDS = listOf("shutter", "capture", "take_photo", "takephoto", "take_picture", "photo_button")
    private val LABEL_WORDS = listOf("shutter", "take photo", "take a photo", "take picture", "take a picture", "capture")
    private val NOT_A_SHUTTER = listOf("video", "record", "timer", "setting", "sound", "thumbnail", "gallery", "preview")

    /** How shutter-like [view] is: 0 if it isn't one at all, higher is surer. */
    fun score(view: ViewFacts): Int {
        if (!view.visible || !view.enabled || view.width <= 0 || view.height <= 0) return 0
        val id = view.viewId?.substringAfter(":id/")?.lowercase().orEmpty()
        val label = listOfNotNull(view.description, view.text).joinToString(" ").lowercase()
        if (NOT_A_SHUTTER.any { it in id || it in label }) return 0
        var score = when {
            "shutter" in id -> 200 // Outranks any label: ids are what the app itself calls the view.
            ID_WORDS.any { it in id } -> 60
            else -> 0
        }
        score += when {
            "shutter" in label -> 80
            LABEL_WORDS.any { it in label } -> 60
            else -> 0
        }
        if (score > 0 && view.clickable) score += 5
        return score
    }

    /** The index of the most shutter-like view, or null if none looks like one. */
    fun best(views: List<ViewFacts>): Int? =
        views.indices.filter { score(views[it]) > 0 }.maxByOrNull { score(views[it]) }
}
