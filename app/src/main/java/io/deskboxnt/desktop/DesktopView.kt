package io.deskboxnt.desktop

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.text.InputType
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Shows the Windows desktop that the session host composes, scaled to fit, and turns Android input into the host's lines.
 * Nothing here is a simulated Windows UI: every pixel drawn comes from the NT core's frame memory.
 *
 * Touch works like a touchscreen mouse: tap clicks, a held finger right-clicks, a moved finger drags, two fingers scroll.
 * A mouse, a touchpad and a hardware keyboard go straight through.
 */
class DesktopView(context: Context) : View(context) {
    var link: SessionLink? = null
        set(value) {
            field = value
            invalidate()
        }

    /** The frame's size in Windows pixels: what input coordinates map into. */
    var desktopWidth = 0
    var desktopHeight = 0

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val target = RectF()
    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val longPress = ViewConfiguration.getLongPressTimeout().toLong()
    private val scrollStep = 40f * resources.displayMetrics.density

    private var downX = 0f
    private var downY = 0f
    private var downAt = 0L
    private var dragging = false
    private var scrolling = false
    private var scrollAccumulator = 0f
    private var lastScrollY = 0f
    private var rebaseScroll = false
    private var rightClicked = false
    private var mouseButtons = 0

    private val rightClick = Runnable {
        if (!dragging && !scrolling) {
            rightClicked = true
            val (x, y) = toDesktop(downX, downY)
            link?.pointer(x, y, 0)
            link?.pointer(x, y, BUTTON_RIGHT)
            link?.pointer(x, y, 0)
            performHapticFeedback(LONG_PRESS_FEEDBACK)
        }
    }

    init {
        setBackgroundColor(Color.BLACK)
        isFocusable = true
        isFocusableInTouchMode = true
        contentDescription = "Windows desktop"
    }

    fun onFrame() = postInvalidateOnAnimation()

    override fun onDraw(canvas: Canvas) {
        val frame: Bitmap = link?.frame ?: return
        fit(frame.width, frame.height)
        SessionLink.draw(canvas, frame, target, paint)
    }

    private fun fit(frameWidth: Int, frameHeight: Int) {
        val scale = minOf(width / frameWidth.toFloat(), height / frameHeight.toFloat())
        val w = frameWidth * scale
        val h = frameHeight * scale
        val left = (width - w) / 2f
        val top = (height - h) / 2f
        target.set(left, top, left + w, top + h)
    }

    private fun toDesktop(x: Float, y: Float): Pair<Int, Int> {
        val frame = link?.frame
        val w = frame?.width ?: desktopWidth
        val h = frame?.height ?: desktopHeight
        if (w <= 0 || h <= 0) return 0 to 0
        fit(w, h)
        val dx = ((x - target.left) / target.width() * w).roundToInt().coerceIn(0, w - 1)
        val dy = ((y - target.top) / target.height() * h).roundToInt().coerceIn(0, h - 1)
        return dx to dy
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val session = link ?: return false
        if (event.isFromSource(InputDevice.SOURCE_MOUSE)) return mouse(event, session)
        requestFocus()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                downAt = SystemClock.uptimeMillis()
                dragging = false
                scrolling = false
                rightClicked = false
                val (x, y) = toDesktop(event.x, event.y)
                session.pointer(x, y, 0)
                postDelayed(rightClick, longPress)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                removeCallbacks(rightClick)
                if (dragging) {
                    val (x, y) = toDesktop(event.getX(0), event.getY(0))
                    session.pointer(x, y, 0)
                    dragging = false
                }
                scrolling = true
                scrollAccumulator = 0f
                lastScrollY = averageY(event)
            }
            MotionEvent.ACTION_POINTER_UP -> rebaseScroll = true
            MotionEvent.ACTION_MOVE -> {
                if (scrolling) {
                    val y = averageY(event)
                    if (rebaseScroll) {
                        lastScrollY = y
                        rebaseScroll = false
                    }
                    scrollAccumulator += y - lastScrollY
                    lastScrollY = y
                    while (abs(scrollAccumulator) >= scrollStep) {
                        val up = scrollAccumulator > 0
                        session.wheel(if (up) WHEEL_NOTCH else -WHEEL_NOTCH)
                        scrollAccumulator += if (up) -scrollStep else scrollStep
                    }
                } else if (!rightClicked) {
                    if (!dragging && hypot(event.x - downX, event.y - downY) > slop) {
                        removeCallbacks(rightClick)
                        dragging = true
                        val (x, y) = toDesktop(downX, downY)
                        session.pointer(x, y, BUTTON_LEFT)
                    }
                    if (dragging) {
                        val (x, y) = toDesktop(event.x, event.y)
                        session.pointer(x, y, BUTTON_LEFT)
                    }
                }
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(rightClick)
                val (x, y) = toDesktop(event.x, event.y)
                when {
                    rightClicked || scrolling -> Unit
                    dragging -> session.pointer(x, y, 0)
                    else -> {
                        val (tx, ty) = toDesktop(downX, downY)
                        session.pointer(tx, ty, BUTTON_LEFT)
                        session.pointer(tx, ty, 0)
                    }
                }
                dragging = false
                scrolling = false
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(rightClick)
                if (dragging) {
                    val (x, y) = toDesktop(event.x, event.y)
                    session.pointer(x, y, 0)
                }
                dragging = false
                scrolling = false
            }
        }
        return true
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        val session = link ?: return false
        if (!event.isFromSource(InputDevice.SOURCE_CLASS_POINTER)) return super.onGenericMotionEvent(event)
        return when (event.actionMasked) {
            MotionEvent.ACTION_HOVER_MOVE, MotionEvent.ACTION_HOVER_ENTER -> {
                val (x, y) = toDesktop(event.x, event.y)
                session.pointer(x, y, mouseButtons)
                true
            }
            MotionEvent.ACTION_SCROLL -> {
                val vertical = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
                val horizontal = event.getAxisValue(MotionEvent.AXIS_HSCROLL)
                if (vertical != 0f) session.wheel((vertical * WHEEL_NOTCH).roundToInt())
                if (horizontal != 0f) session.wheelSideways((horizontal * WHEEL_NOTCH).roundToInt())
                true
            }
            else -> mouse(event, session)
        }
    }

    private fun mouse(event: MotionEvent, session: SessionLink): Boolean {
        val state = event.buttonState
        mouseButtons = (if (state and MotionEvent.BUTTON_PRIMARY != 0) BUTTON_LEFT else 0) or
            (if (state and MotionEvent.BUTTON_SECONDARY != 0) BUTTON_RIGHT else 0) or
            (if (state and MotionEvent.BUTTON_TERTIARY != 0) BUTTON_MIDDLE else 0)
        if (event.actionMasked == MotionEvent.ACTION_UP) mouseButtons = 0
        val (x, y) = toDesktop(event.x, event.y)
        session.pointer(x, y, mouseButtons)
        return true
    }

    private fun averageY(event: MotionEvent): Float {
        var sum = 0f
        for (i in 0 until event.pointerCount) sum += event.getY(i)
        return sum / event.pointerCount
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = key(keyCode, event, true) || super.onKeyDown(keyCode, event)

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean = key(keyCode, event, false) || super.onKeyUp(keyCode, event)

    private fun key(keyCode: Int, event: KeyEvent, down: Boolean): Boolean {
        val session = link ?: return false
        if (keyCode == KeyEvent.KEYCODE_BACK) return false
        val vk = WindowsKeys.virtualKey(keyCode)
        if (vk != 0) {
            // Only printable keys say what they type; Enter must reach Windows as VK_RETURN, not as a '\n' character.
            val types = event.getUnicodeChar(event.metaState).takeIf { it >= 0x20 && it != 0x7F } ?: 0
            session.key(vk, down, types)
            return true
        }
        val character = event.getUnicodeChar(event.metaState)
        if (down && character > 0) {
            session.text(String(Character.toChars(character)))
            return true
        }
        return false
    }

    /** Presses a key and lets it go, or a chord such as Win or Ctrl+Esc. */
    fun press(vararg keys: Int) {
        val session = link ?: return
        keys.forEach { session.key(it, true) }
        keys.reversed().forEach { session.key(it, false) }
    }

    override fun onCheckIsTextEditor(): Boolean = true

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
        return object : BaseInputConnection(this, false) {
            override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
                text.toString().split('\n').forEachIndexed { index, part ->
                    if (index > 0) press(WindowsKeys.VK_RETURN)
                    link?.text(part)
                }
                return true
            }

            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                repeat(beforeLength.coerceAtMost(MAX_DELETE)) { press(WindowsKeys.VK_BACK) }
                repeat(afterLength.coerceAtMost(MAX_DELETE)) { press(WindowsKeys.VK_DELETE) }
                return true
            }
        }
    }

    companion object {
        private const val BUTTON_LEFT = 1
        private const val BUTTON_RIGHT = 2
        private const val BUTTON_MIDDLE = 4
        private const val WHEEL_NOTCH = 120
        private const val MAX_DELETE = 64
        private const val LONG_PRESS_FEEDBACK = 0
    }
}
