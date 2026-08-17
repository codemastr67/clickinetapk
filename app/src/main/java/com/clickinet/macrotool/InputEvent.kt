package com.clickinet.macrotool

/**
 * Mirrors the packed 20-byte record used by the Windows, Linux, and macOS
 * builds: int32 type, int32 x, int32 y, int64 delayMs.
 *
 * Encoding/decoding is done byte-by-byte in little-endian order (matching
 * x86/x64/ARM native order on all four platforms), so .cnet files recorded
 * on any of the desktop ports load and play back here, and vice versa.
 */
data class InputEvent(
    val type: Int,
    val x: Int,
    val y: Int,
    val delayMs: Long
) {
    companion object {
        const val EV_MOUSE_PRESS = 0
        const val EV_MOUSE_RELEASE = 1
        const val EV_MOUSE_MOVE = 2

        const val BYTE_SIZE = 20

        fun decode(bytes: ByteArray, offset: Int): InputEvent {
            val type = le32(bytes, offset)
            val x = le32(bytes, offset + 4)
            val y = le32(bytes, offset + 8)
            val delay = le64(bytes, offset + 12)
            return InputEvent(type, x, y, delay)
        }

        private fun le32(bytes: ByteArray, offset: Int): Int {
            return (bytes[offset].toInt() and 0xFF) or
                ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
                ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
                ((bytes[offset + 3].toInt() and 0xFF) shl 24)
        }

        private fun le64(bytes: ByteArray, offset: Int): Long {
            var result = 0L
            for (i in 0 until 8) {
                result = result or ((bytes[offset + i].toLong() and 0xFF) shl (8 * i))
            }
            return result
        }
    }

    fun encode(): ByteArray {
        val out = ByteArray(BYTE_SIZE)
        writeLe32(out, 0, type)
        writeLe32(out, 4, x)
        writeLe32(out, 8, y)
        writeLe64(out, 12, delayMs)
        return out
    }

    private fun writeLe32(out: ByteArray, offset: Int, v: Int) {
        out[offset] = (v and 0xFF).toByte()
        out[offset + 1] = ((v shr 8) and 0xFF).toByte()
        out[offset + 2] = ((v shr 16) and 0xFF).toByte()
        out[offset + 3] = ((v shr 24) and 0xFF).toByte()
    }

    private fun writeLe64(out: ByteArray, offset: Int, v: Long) {
        for (i in 0 until 8) {
            out[offset + i] = ((v shr (8 * i)) and 0xFF).toByte()
        }
    }
}
