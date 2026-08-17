package com.clickinet.macrotool

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import kotlin.math.abs

/**
 * Foreground service that owns two overlay windows:
 *
 *  1. A small draggable "bubble" that's always visible once the service
 *     is running — tap it to start/stop recording without returning to
 *     the app. Equivalent in spirit to the always-on-top control panel
 *     the Windows/Linux/macOS ports show in their own window.
 *
 *  2. A full-screen transparent capture layer, added only while
 *     recording, that intercepts every touch on screen so it can be
 *     logged as an InputEvent. Because intercepting the touch also
 *     prevents it from reaching the app underneath, each completed
 *     gesture is immediately replayed via the accessibility service so
 *     the user's tap/drag still takes effect (small replay latency
 *     instead of true real-time pass-through).
 */
class OverlayService : Service() {

    companion object {
        const val ACTION_START_RECORDING = "com.clickinet.macrotool.START_RECORDING"
        const val ACTION_STOP_RECORDING = "com.clickinet.macrotool.STOP_RECORDING"
        const val ACTION_STOP_SERVICE = "com.clickinet.macrotool.STOP_SERVICE"

        private const val CHANNEL_ID = "clickinet_overlay"
        private const val NOTIFICATION_ID = 1001
        private const val CLICK_DRAG_THRESHOLD = 12
    }

    private lateinit var windowManager: WindowManager

    private var bubbleView: TextView? = null
    private var bubbleParams: WindowManager.LayoutParams? = null

    private var captureView: FrameLayout? = null

    private val overlayType =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        startForeground(NOTIFICATION_ID, buildNotification())
        showBubble()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_RECORDING -> beginRecording()
            ACTION_STOP_RECORDING -> endRecording()
            ACTION_STOP_SERVICE -> {
                endRecording()
                stopSelf()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        removeCaptureLayer()
        removeBubble()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // -- Notification (required to run as a foreground service) --

    private fun buildNotification(): Notification {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID, "Clickinet overlay", NotificationManager.IMPORTANCE_LOW
            )
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Clickinet")
            .setContentText("Overlay active — tap the floating dot to start/stop recording.")
            .setSmallIcon(android.R.drawable.ic_menu_myplaces)
            .setOngoing(true)
            .build()
    }

    // -- Floating control bubble --

    private fun showBubble() {
        if (bubbleView != null) return

        val bubble = TextView(this).apply {
            text = "\u25CF"
            textSize = 22f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#802D6CDF"))
            setPadding(28, 28, 28, 28)
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 200
        }

        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var moved = false

        bubble.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dx) > CLICK_DRAG_THRESHOLD || abs(dy) > CLICK_DRAG_THRESHOLD) moved = true
                    params.x = initialX + dx
                    params.y = initialY + dy
                    windowManager.updateViewLayout(bubble, params)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) toggleRecordingFromBubble()
                    true
                }
                else -> false
            }
        }

        windowManager.addView(bubble, params)
        bubbleView = bubble
        bubbleParams = params
    }

    private fun toggleRecordingFromBubble() {
        if (MacroManager.isRecording) endRecording() else beginRecording()
    }

    private fun removeBubble() {
        bubbleView?.let { runCatching { windowManager.removeView(it) } }
        bubbleView = null
    }

    private fun updateBubbleAppearance(recording: Boolean) {
        bubbleView?.setBackgroundColor(Color.parseColor(if (recording) "#CCE53935" else "#802D6CDF"))
    }

    // -- Full-screen touch capture layer (present only while recording) --

    private fun beginRecording() {
        MacroManager.startRecording()
        updateBubbleAppearance(true)
        addCaptureLayer()
    }

    private fun endRecording() {
        MacroManager.stopRecording()
        updateBubbleAppearance(false)
        removeCaptureLayer()
    }

    private fun addCaptureLayer() {
        if (captureView != null) return

        val layer = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#332D6CDF"))
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }

        // (x, y, InputEvent type) triples for the gesture currently in progress.
        val gesturePoints = mutableListOf<Triple<Int, Int, Int>>()

        layer.setOnTouchListener { _, event ->
            val x = event.rawX.toInt()
            val y = event.rawY.toInt()
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    gesturePoints.clear()
                    gesturePoints.add(Triple(x, y, InputEvent.EV_MOUSE_PRESS))
                }
                MotionEvent.ACTION_MOVE -> {
                    gesturePoints.add(Triple(x, y, InputEvent.EV_MOUSE_MOVE))
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    gesturePoints.add(Triple(x, y, InputEvent.EV_MOUSE_RELEASE))
                    val captured = gesturePoints.toList()
                    MacroManager.recordGesture(captured)
                    passThroughGesture(captured)
                    gesturePoints.clear()
                }
            }
            true
        }

        windowManager.addView(layer, params)
        captureView = layer
    }

    private fun removeCaptureLayer() {
        captureView?.let { runCatching { windowManager.removeView(it) } }
        captureView = null
    }

    /**
     * Replays a just-captured gesture to whatever app is underneath the
     * capture layer, since capturing the raw touch necessarily prevented
     * it from reaching that app directly.
     */
    private fun passThroughGesture(points: List<Triple<Int, Int, Int>>) {
        val service = MacroAccessibilityService.instance ?: return
        if (points.isEmpty()) return

        val path = Path()
        path.moveTo(points[0].first.toFloat(), points[0].second.toFloat())
        for (p in points.drop(1)) path.lineTo(p.first.toFloat(), p.second.toFloat())

        val duration = if (points.size > 1) 80L else 40L
        service.dispatchPath(path, duration) { /* no-op */ }
    }
}
