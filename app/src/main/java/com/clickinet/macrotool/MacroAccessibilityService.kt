package com.clickinet.macrotool

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.view.accessibility.AccessibilityEvent

/**
 * Only used to perform synthetic gestures via dispatchGesture — the
 * macOS-equivalent of posting a synthetic CGEvent, the Linux-equivalent
 * of XTestFakeMotionEvent/XTestFakeButtonEvent, and the Windows-equivalent
 * of SendInput. This service does not read window content or listen to
 * accessibility events from other apps.
 *
 * Must be enabled manually by the user in
 * Settings > Accessibility > Clickinet, since Android does not allow an
 * app to enable its own accessibility service programmatically.
 */
class MacroAccessibilityService : AccessibilityService() {

    companion object {
        var instance: MacroAccessibilityService? = null
            private set
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Not used — this service exists purely to dispatch gestures.
    }

    override fun onInterrupt() {}

    /** Single tap-and-hold at one point for [durationMs]. */
    fun dispatchTap(x: Float, y: Float, durationMs: Long, callback: () -> Unit) {
        val path = Path().apply { moveTo(x, y) }
        dispatchPath(path, durationMs.coerceAtLeast(1), callback)
    }

    /** Replays a full press -> drag -> release as a single stroke over [durationMs]. */
    fun dispatchPath(path: Path, durationMs: Long, callback: () -> Unit) {
        val stroke = GestureDescription.StrokeDescription(path, 0, durationMs.coerceAtLeast(1))
        val gesture = GestureDescription.Builder().addStroke(stroke).build()

        val dispatched = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                callback()
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                callback()
            }
        }, null)

        if (!dispatched) {
            // dispatchGesture returned false immediately (e.g. service not
            // fully ready) — don't leave the caller waiting.
            callback()
        }
    }
}
