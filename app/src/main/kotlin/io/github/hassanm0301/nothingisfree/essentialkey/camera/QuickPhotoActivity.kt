package io.github.hassanm0301.nothingisfree.essentialkey.camera

import android.app.Activity
import android.os.Bundle
import android.widget.Toast

/**
 * The quick photo's fallback, for a phone that won't give the camera to the key's service while
 * no screen of the app is showing: an invisible activity, so the app is in the foreground for the
 * moment the photo takes, then gone. Shows over the lock screen like a camera app does.
 */
class QuickPhotoActivity : Activity() {

    private var started = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
        overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
    }

    override fun onResume() {
        super.onResume()
        if (started) return
        started = true
        QuickPhoto.take(this, inBackground = false) { result ->
            result.message()?.let { Toast.makeText(applicationContext, it, Toast.LENGTH_SHORT).show() }
            finish()
        }
    }
}
