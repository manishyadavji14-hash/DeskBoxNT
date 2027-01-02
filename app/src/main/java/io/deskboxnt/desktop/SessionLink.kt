package io.deskboxnt.desktop

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.system.ErrnoException
import android.system.Os
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.IOException
import java.nio.Buffer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.concurrent.Executors

/**
 * The app's end of the NT core's session socket (native/ntcore/src/win32k/host.cpp documents the protocol). The host composes
 * the desktop into shared memory whose descriptor comes with the "f" line; "d" lines say which part is new. Input goes back as
 * text lines. This is a Kotlin port of the part of PocketNT's Link.java that a single desktop needs.
 */
class SessionLink(
    private val socketName: String,
    width: Int,
    height: Int,
    dpi: Int,
    private val listener: Listener,
) {
    interface Listener {
        fun onFrame(frame: Bitmap) {}
        fun onCursor(x: Int, y: Int, buttons: Int) {}
        /** What a finger that moves does at x, y: drag what is there (title bar, slider), or scroll. */
        fun onTouchKind(drags: Boolean, x: Int, y: Int) {}
        fun onShellReady() {}
        fun onClipboard(text: String) {}
        fun onHandOver(verb: String, what: String) {}
        fun onEnded(restart: Boolean) {}
        fun onLost() {}
    }

    @Volatile private var open = true
    @Volatile private var ended = false
    @Volatile private var socket: LocalSocket? = null
    private val connected = Object()
    private val out = Executors.newSingleThreadExecutor { Thread(it, "deskboxnt-link-out") }

    private var width = width
    private var height = height
    private var dpi = dpi

    private var raw: ByteBuffer? = null
    private var frameWidth = 0
    private var frameHeight = 0
    private var strideBytes = 0
    private val ring = arrayOfNulls<Bitmap>(3)
    private val stale = Array(3) { Rect() }
    private var ringAt = 0
    private var patchBytes = ByteArray(0)
    private var patchBuffer: ByteBuffer = ByteBuffer.wrap(patchBytes)
    private var patch: Bitmap? = null

    @Volatile var frame: Bitmap? = null
        private set

    init {
        Thread(::run, "deskboxnt-link").start()
    }

    /** The view has another size; 0, 0 while nobody sees it. */
    fun size(width: Int, height: Int, dpi: Int) {
        synchronized(this) {
            if (width == this.width && height == this.height && dpi == this.dpi) return
            this.width = width
            this.height = height
            this.dpi = dpi
        }
        send(hello())
    }

    private fun hello(): String = synchronized(this) { "z $width $height" + if (dpi > 0) " $dpi" else "" }

    fun pointer(x: Int, y: Int, buttons: Int) = send("m $x $y $buttons")
    fun wheel(delta: Int) = send("w $delta")
    fun wheelSideways(delta: Int) = send("h $delta")
    fun key(vk: Int, down: Boolean, types: Int = 0) =
        send("k $vk ${if (down) 1 else 0}" + if (types != 0) " $types" else "")
    fun text(value: String) {
        val clean = value.replace("\r", "").replace("\n", "")
        if (clean.isNotEmpty()) send("t $clean")
    }
    fun clipboard(value: String) =
        send("p " + value.replace("\\", "\\\\").replace("\r", "").replace("\n", "\\n"))
    fun focus() = send("f")
    fun start(program: String) = send("r\t$program")

    fun close() {
        open = false
        runCatching { socket?.close() }
        synchronized(connected) { connected.notifyAll() }
        out.shutdownNow()
    }

    private fun run() {
        while (open) {
            val s = LocalSocket(LocalSocket.SOCKET_STREAM)
            var wasConnected = false
            try {
                s.connect(LocalSocketAddress(socketName, LocalSocketAddress.Namespace.ABSTRACT))
                // Frames in RGBA, the size, and that every "d" is acknowledged with "g" once copied.
                s.outputStream.write("F 1\n${hello()}\ng\n".toByteArray(Charsets.UTF_8))
                synchronized(connected) {
                    socket = s
                    connected.notifyAll()
                }
                wasConnected = true
                read(s)
            } catch (error: IOException) {
                if (wasConnected) Log.i(TAG, "link: $error")
            } catch (error: RuntimeException) {
                Log.w(TAG, "link", error)
            }
            val lost = wasConnected && open && !ended
            socket = null
            runCatching { s.close() }
            if (lost) {
                listener.onLost()
                return
            }
            try {
                Thread.sleep(RECONNECT_MILLIS)  // the host is still starting
            } catch (_: InterruptedException) {
                return
            }
        }
    }

    private fun read(s: LocalSocket) {
        val input = s.inputStream
        val line = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var descriptor: FileDescriptor? = null
        while (open) {
            val n = input.read(buffer)
            if (n <= 0) break
            s.ancillaryFileDescriptors?.firstOrNull()?.let { descriptor = it }
            for (i in 0 until n) {
                if (buffer[i] != '\n'.code.toByte()) {
                    if (line.size() < MAX_LINE_BYTES) line.write(buffer[i].toInt())
                    continue
                }
                val text = line.toString(Charsets.UTF_8.name())
                line.reset()
                if (text.startsWith("f ")) {
                    map(text, descriptor)
                    descriptor = null
                } else {
                    take(text)
                }
            }
        }
    }

    private fun numbers(line: String): IntArray =
        line.substring(2).trim().split(' ').filter(String::isNotEmpty).map(String::toInt).toIntArray()

    private fun map(line: String, descriptor: FileDescriptor?) {
        if (descriptor == null) throw IOException("The session sent no frame descriptor.")
        val v = numbers(line)  // width, height, bytes a row, where the pixels start[, 1 for RGBA]
        require(v.size >= 4 && v[0] in 1..MAX_FRAME && v[1] in 1..MAX_FRAME && v[2] >= v[0] * 4 && v[3] >= 0) {
            "The session sent an invalid frame: $line"
        }
        try {
            FileInputStream(descriptor).use { stream ->
                val mapped = stream.channel.map(FileChannel.MapMode.READ_ONLY, 0, v[3] + v[2].toLong() * v[1])
                (mapped as Buffer).position(v[3])
                raw = mapped.slice().order(ByteOrder.LITTLE_ENDIAN)
            }
        } finally {
            try {
                Os.close(descriptor)
            } catch (_: ErrnoException) {
            }
        }
        frameWidth = v[0]
        frameHeight = v[1]
        strideBytes = v[2]
        for (i in ring.indices) {
            ring[i] = Bitmap.createBitmap(frameWidth, frameHeight, Bitmap.Config.ARGB_8888).apply { setHasAlpha(false) }
            stale[i].setEmpty()
        }
        ringAt = 0
        frame = ring[0]
    }

    private fun take(line: String) {
        if (line.length < 2) return
        try {
            when (line[0]) {
                'd' -> numbers(line).let { if (it.size >= 4) copy(it[0], it[1], it[2], it[3]) }
                'c' -> numbers(line).let { if (it.size >= 3) listener.onCursor(it[0], it[1], it[2]) }
                'g' -> numbers(line).let { if (it.size >= 3) listener.onTouchKind(it[0] == 2, it[1], it[2]) }
                'h' -> listener.onShellReady()
                'p' -> listener.onClipboard(unescape(line.substring(2)))
                's' -> {
                    val space = line.indexOf(' ', 2)
                    if (space > 0) listener.onHandOver(line.substring(2, space), line.substring(space + 1))
                }
                'x' -> {
                    ended = true
                    listener.onEnded(numbers(line).firstOrNull() == 1)
                }
                else -> Unit
            }
        } catch (error: NumberFormatException) {
            Log.w(TAG, "Ignoring malformed session line")
        }
    }

    /** Copies the new part of the shared frame into a free bitmap of the triple-buffered ring, and shows it. */
    private fun copy(x: Int, y: Int, w: Int, h: Int) {
        val shared = raw ?: return
        val current = frame ?: return
        if (w <= 0 || h <= 0 || x < 0 || y < 0 || x + w > frameWidth || y + h > frameHeight) {
            send("g")
            return
        }
        val whole = strideBytes == frameWidth * 4 && w.toLong() * h * 2 >= frameWidth.toLong() * frameHeight
        val changed = if (whole) Rect(0, 0, frameWidth, frameHeight) else Rect(x, y, x + w, y + h)
        if (!whole) {
            val rowBytes = w * 4
            val needed = rowBytes * h
            if (patchBytes.size < needed) {
                patchBytes = ByteArray(needed)
                patchBuffer = ByteBuffer.wrap(patchBytes)
            }
            for (j in 0 until h) {
                (shared as Buffer).position((y + j) * strideBytes + x * 4)
                shared.get(patchBytes, j * rowBytes, rowBytes)
            }
            send("g")  // the host waits for this before it draws into the same memory again
        }
        var next: Int
        synchronized(DRAWN) {
            val first = (ringAt + 1) % ring.size
            val second = (ringAt + 2) % ring.size
            next = if (DRAWN.contains(ring[first]) && !DRAWN.contains(ring[second])) second else first
            try {
                while (DRAWN.contains(ring[next])) (DRAWN as Object).wait()
            } catch (_: InterruptedException) {
                if (whole) send("g")
                return
            }
            val target = ring[next] ?: return
            if (whole) {
                (shared as Buffer).clear()
                shared.limit(frameWidth * frameHeight * 4)
                target.copyPixelsFromBuffer(shared)
                (shared as Buffer).clear()
                send("g")
            } else {
                val missing = stale[next]
                if (!missing.isEmpty && !changed.contains(missing)) {
                    Canvas(target).apply {
                        clipRect(missing)
                        clipOutRect(changed)
                        drawBitmap(current, 0f, 0f, null)
                    }
                }
                val piece = patch?.takeIf { it.allocationByteCount >= w * h * 4 }?.apply {
                    if (width != w || height != h) reconfigure(w, h, Bitmap.Config.ARGB_8888)
                    setHasAlpha(false)
                } ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { setHasAlpha(false) }
                patch = piece
                (patchBuffer as Buffer).position(0)
                (patchBuffer as Buffer).limit(w * h * 4)
                piece.copyPixelsFromBuffer(patchBuffer)
                Canvas(target).drawBitmap(piece, x.toFloat(), y.toFloat(), null)
            }
            stale[next].setEmpty()
            for (i in ring.indices) if (i != next) stale[i].union(changed)
            ringAt = next
            frame = target
        }
        listener.onFrame(frame ?: return)
    }

    private fun send(line: String) {
        if (!open) return
        runCatching {
            out.execute {
                try {
                    synchronized(connected) {
                        while (open && socket == null) (connected as Object).wait()
                    }
                    socket?.outputStream?.write("$line\n".toByteArray(Charsets.UTF_8))
                } catch (error: IOException) {
                    Log.i(TAG, "link: $error")
                } catch (_: InterruptedException) {
                }
            }
        }
    }

    companion object {
        private const val TAG = "DeskBoxNT"
        private const val RECONNECT_MILLIS = 50L
        private const val MAX_LINE_BYTES = 1 shl 20
        private const val MAX_FRAME = 3840

        private val MAIN = Handler(Looper.getMainLooper())
        private val DRAWN = ArrayList<Bitmap>()  // what Android has not taken the pixels of yet

        /**
         * Draws a frame in onDraw. Android takes the pixels only after onDraw returns, before the main thread does anything
         * else; until then the ring must not write into this bitmap, or half of the next frame would be seen.
         */
        fun draw(canvas: Canvas, frame: Bitmap, to: RectF, paint: Paint?) {
            synchronized(DRAWN) { DRAWN.add(frame) }
            val taken = Message.obtain(MAIN) {
                synchronized(DRAWN) {
                    DRAWN.remove(frame)
                    (DRAWN as Object).notifyAll()
                }
            }
            taken.isAsynchronous = true
            MAIN.sendMessage(taken)
            canvas.drawBitmap(frame, null, to, paint)
        }

        private fun unescape(value: String): String {
            val builder = StringBuilder(value.length)
            var i = 0
            while (i < value.length) {
                var c = value[i]
                if (c == '\\' && i + 1 < value.length) {
                    i++
                    c = if (value[i] == 'n') '\n' else value[i]
                }
                builder.append(c)
                i++
            }
            return builder.toString()
        }
    }
}
