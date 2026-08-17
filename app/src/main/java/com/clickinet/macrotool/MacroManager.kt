package com.clickinet.macrotool

import android.graphics.Path
import android.graphics.PointF
import android.os.SystemClock

/**
 * Shared, in-process singleton (MainActivity, OverlayService, and
 * MacroAccessibilityService all run in the same app process, so a plain
 * object works fine here — no cross-process IPC needed).
 *
 * Mirrors the MacroManager class in the Windows/Linux/macOS ports:
 * holds the recorded event buffer, handles start/stop recording,
 * (de)serializes the .cnet format, and drives playback.
 */
object MacroManager {

    interface Listener {
        fun onLog(line: String)
        fun onBufferChanged(count: Int)
        fun onRecordingStateChanged(recording: Boolean)
        fun onPlaybackProgress(current: Int, total: Int)
        fun onPlaybackFinished()
    }

    private val buffer = mutableListOf<InputEvent>()
    private val lock = Object()

    var isRecording = false
        private set

    private var lastEventTime = 0L
    private var listener: Listener? = null

    fun setListener(l: Listener?) {
        listener = l
    }

    private fun now(): Long = SystemClock.elapsedRealtime()

    fun startRecording() {
        synchronized(lock) {
            buffer.clear()
            isRecording = true
            lastEventTime = now()
        }
        listener?.onRecordingStateChanged(true)
        listener?.onBufferChanged(0)
    }

    fun stopRecording() {
        isRecording = false
        listener?.onRecordingStateChanged(false)
    }

    fun eventCount(): Int = synchronized(lock) { buffer.size }

    fun snapshot(): List<InputEvent> = synchronized(lock) { buffer.toList() }

    fun replaceBuffer(events: List<InputEvent>) {
        synchronized(lock) {
            buffer.clear()
            buffer.addAll(events)
        }
        listener?.onBufferChanged(events.size)
    }

    /**
     * Called by OverlayService's full-screen capture layer as it observes
     * a completed touch gesture (down -> optional moves -> up) on top of
     * whatever app is currently open.
     */
    fun recordGesture(points: List<Triple<Int, Int, Int>>) {
        // points: list of (x, y, eventType) already timestamped by the caller
        if (points.isEmpty()) return
        synchronized(lock) {
            for ((x, y, type) in points) {
                val t = now()
                buffer.add(InputEvent(type, x, y, t - lastEventTime))
                lastEventTime = t
            }
        }
        listener?.onBufferChanged(eventCount())
    }

    // -- .cnet serialization (identical byte layout to the desktop ports) --

    fun serialize(): ByteArray {
        val events = snapshot()
        val out = ByteArray(8 + events.size * InputEvent.BYTE_SIZE)
        writeLe64(out, 0, events.size.toLong())
        var offset = 8
        for (e in events) {
            e.encode().copyInto(out, offset)
            offset += InputEvent.BYTE_SIZE
        }
        return out
    }

    fun deserialize(bytes: ByteArray): List<InputEvent>? {
        if (bytes.size < 8) return null
        val count = readLe64(bytes, 0)
        val events = mutableListOf<InputEvent>()
        var offset = 8
        var i = 0L
        while (i < count && offset + InputEvent.BYTE_SIZE <= bytes.size) {
            events.add(InputEvent.decode(bytes, offset))
            offset += InputEvent.BYTE_SIZE
            i++
        }
        return events
    }

    private fun writeLe64(out: ByteArray, offset: Int, v: Long) {
        for (i in 0 until 8) out[offset + i] = ((v shr (8 * i)) and 0xFF).toByte()
    }

    private fun readLe64(bytes: ByteArray, offset: Int): Long {
        var result = 0L
        for (i in 0 until 8) result = result or ((bytes[offset + i].toLong() and 0xFF) shl (8 * i))
        return result
    }

    // -- Playback --

    /**
     * Groups consecutive PRESS -> MOVE* -> RELEASE events into single
     * gestures and replays each one via the accessibility service's
     * dispatchGesture, sleeping first for the recorded inter-gesture
     * delay. Runs synchronously on whatever thread it's called from —
     * callers should invoke this from a background thread.
     */
    fun playback() {
        val events = snapshot()
        val total = events.count { it.type == InputEvent.EV_MOUSE_PRESS }
        var completed = 0

        var i = 0
        while (i < events.size) {
            val e = events[i]
            if (e.type != InputEvent.EV_MOUSE_PRESS) {
                i++
                continue
            }

            // Sleep for the delay recorded before this gesture started.
            if (e.delayMs > 0) Thread.sleep(e.delayMs)

            val points = mutableListOf(PointF(e.x.toFloat(), e.y.toFloat()))
            var totalDuration = 0L
            var j = i + 1
            while (j < events.size && events[j].type == InputEvent.EV_MOUSE_MOVE) {
                points.add(PointF(events[j].x.toFloat(), events[j].y.toFloat()))
                totalDuration += events[j].delayMs
                j++
            }
            if (j < events.size && events[j].type == InputEvent.EV_MOUSE_RELEASE) {
                points.add(PointF(events[j].x.toFloat(), events[j].y.toFloat()))
                totalDuration += events[j].delayMs
                j++
            }
            // A tap (no intervening moves/short release delay) still needs
            // a non-zero duration for dispatchGesture to register as a click.
            if (totalDuration <= 0L) totalDuration = 50L

            val path = Path()
            path.moveTo(points[0].x, points[0].y)
            for (p in points.drop(1)) path.lineTo(p.x, p.y)

            val latch = java.util.concurrent.CountDownLatch(1)
            val service = MacroAccessibilityService.instance
            if (service != null) {
                service.dispatchPath(path, totalDuration) { latch.countDown() }
                // Don't block forever if the callback never fires.
                latch.await(totalDuration + 2000, java.util.concurrent.TimeUnit.MILLISECONDS)
            }

            completed++
            listener?.onPlaybackProgress(completed, total)
            i = j
        }

        listener?.onPlaybackFinished()
    }
}
