package io.deskboxnt.desktop

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.hardware.HardwareBuffer
import android.util.Log

/**
 * The GPU's pictures without a copy, as PocketNT's DirectFrame: a program that presents with Direct3D draws into
 * AHardwareBuffers that the session host passes over a companion SEQPACKET socket ("<session>.ahb"). They are shown as hardware
 * bitmaps over the desktop's frame, where the host says ("H" and "D" lines of [SessionLink]).
 */
internal object DirectFrame {
    private val loaded: Boolean = try {
        System.loadLibrary("deskboxframe")
        true
    } catch (error: Throwable) {
        Log.i(TAG, "direct frames unavailable: ${error.message}")
        false
    }

    class Swapchain(val id: Int, private val buffers: List<HardwareBuffer>, val bitmaps: List<Bitmap>) {
        fun close() {
            buffers.forEach { runCatching { it.close() } }
        }
    }

    val available: Boolean get() = loaded

    /** The companion socket for the desktop (window 0), or -1. */
    fun connect(session: String, window: Long = 0): Int =
        if (!loaded || session.isEmpty()) -1 else nativeConnect("$session.ahb", window)

    /** The buffers of a swap chain that the host announced with an "H" line; null if they did not all come. */
    fun receive(fd: Int, id: Int, count: Int): Swapchain? {
        if (!loaded || fd < 0 || count !in 1..MAX_SLOTS) return null
        val buffers = ArrayList<HardwareBuffer>(count)
        val bitmaps = ArrayList<Bitmap>(count)
        val srgb = ColorSpace.get(ColorSpace.Named.SRGB)
        repeat(count) {
            val buffer = nativeReceive(fd)
            val bitmap = buffer?.let { Bitmap.wrapHardwareBuffer(it, srgb) }
            if (buffer == null || bitmap == null) {
                buffer?.close()
                buffers.forEach(HardwareBuffer::close)
                return null
            }
            buffers += buffer
            bitmaps += bitmap
        }
        return Swapchain(id, buffers, bitmaps)
    }

    fun close(fd: Int) {
        if (loaded && fd >= 0) nativeClose(fd)
    }

    @JvmStatic private external fun nativeConnect(name: String, window: Long): Int
    @JvmStatic private external fun nativeReceive(fd: Int): HardwareBuffer?
    @JvmStatic private external fun nativeClose(fd: Int)

    private const val TAG = "DeskBoxNT"
    private const val MAX_SLOTS = 8
}
