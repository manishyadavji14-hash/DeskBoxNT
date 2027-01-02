package io.deskboxnt.desktop

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.text.InputType
import android.view.HapticFeedbackConstants
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.widget.OverScroller
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Shows the Windows desktop that the session host composes, scaled to fit, and turns Android input into the host's lines.
 * Nothing here is a simulated Windows UI: every pixel drawn comes from the NT core's frame memory.
 *
 * Touch follows PocketNT's PanelView. A tap clicks. A finger that moves scrolls the content under it, like on a phone,
 * except where there is something to take hold of: a title bar, a slider, a scroll bar, the desktop's icons. The host decides
 * which by hit-testing the point the finger went down on ("g" lines). A long press alone is a right click; a long press and
 * then a move always drags. Two fingers scroll, and a two-finger tap is a right click. A scroll that is let go keeps going.
 * A mouse, a touchpad and a hardware keyboard go straight through.
 */
class DesktopView(context: Context) : View(context) {
    var link: SessionLink? = null
        set(value) {
            field = value
            invalidate()
        }

    /** The frame's size in Windows pixels and its DPI: what input coordinates and scroll steps map into. */
    var desktopWidth = 0
    var desktopHeight = 0
    var desktopDpi = 96

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val target = RectF()
    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val fling = OverScroller(context)

    private enum class Doing { NOTHING, WAITING, SCROLLING, DRAGGING, HELD, TWO }

    private var doing = Doing.NOTHING
    private var downX = 0f
    private var downY = 0f
    private var atX = 0f
    private var atY = 0f
    private var downTime = 0L
    private var twoDownTime = 0L
    private var leftX = 0f  // of a scroll, less than a step, in desktop pixels
    private var leftY = 0f
    private var sideways = false
    private var kindX = -1
    private var kindY = -1
    private var kindDrags = false
    private var tapX = 0f
    private var tapY = 0f
    private var tapTime = 0L
    private var flungX = 0f
    private var flungY = 0f
    private var speed: VelocityTracker? = null
    private var mouseButtons = 0

    private val longPress = Runnable { onLongPress() }
    private val decide = Runnable { decide() }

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

    private fun frameSize(): Pair<Int, Int> {
        val frame = link?.frame
        return (frame?.width ?: desktopWidth) to (frame?.height ?: desktopHeight)
    }

    private fun desktopX(x: Float): Int {
        val (w, h) = frameSize()
        if (w <= 0 || h <= 0) return 0
        fit(w, h)
        return ((x - target.left) / target.width() * w).toInt().coerceIn(0, w - 1)
    }

    private fun desktopY(y: Float): Int {
        val (w, h) = frameSize()
        if (w <= 0 || h <= 0) return 0
        fit(w, h)
        return ((y - target.top) / target.height() * h).toInt().coerceIn(0, h - 1)
    }

    private fun press(x: Float, y: Float, buttons: Int) {
        link?.pointer(desktopX(x), desktopY(y), buttons)
    }

    private fun click(x: Float, y: Float, button: Int) {
        press(x, y, 0)
        press(x, y, button)
        press(x, y, 0)
    }

    // ---- Fingers ----

    /** The host's answer for the point the finger went down on. */
    fun setTouchKind(drags: Boolean, x: Int, y: Int) {
        kindDrags = drags
        kindX = x
        kindY = y
        if (doing == Doing.WAITING && hypot(atX - downX, atY - downY) > slop) decide()
    }

    private fun onLongPress() {
        if (doing != Doing.WAITING) return
        doing = Doing.HELD
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }

    private fun startDrag() {
        doing = Doing.DRAGGING
        removeCallbacks(longPress)
        press(downX, downY, 0)
        press(downX, downY, BUTTON_LEFT)
        press(atX, atY, BUTTON_LEFT)
    }

    /** The finger has moved: takes hold of what is there, or scrolls. The host knows which. */
    private fun decide() {
        removeCallbacks(decide)
        if (doing != Doing.WAITING || link == null) return
        val known = kindX == desktopX(downX) && kindY == desktopY(downY)
        if (!known && SystemClock.uptimeMillis() - downTime < ANSWER_WAIT_MILLIS) {
            postDelayed(decide, ANSWER_POLL_MILLIS)
            return
        }
        removeCallbacks(longPress)
        if (known && kindDrags) {
            startDrag()
            return
        }
        doing = Doing.SCROLLING
        sideways = abs(atX - downX) > abs(atY - downY)
        leftX = 0f
        leftY = 0f
        scroll(atX - downX, atY - downY)
    }

    /** Moves the content along with the finger: the wheel turned away moves it down. */
    private fun scroll(dx: Float, dy: Float) {
        val session = link ?: return
        val (w, h) = frameSize()
        if (w <= 0 || h <= 0) return
        fit(w, h)
        if (target.width() <= 0f) return
        val each = w / target.width()
        val step = STEP * desktopDpi / 96f
        if (sideways) leftX += dx * each else leftY += dy * each
        val nx = (leftX / step).toInt()
        val ny = (leftY / step).toInt()
        leftX -= nx * step
        leftY -= ny * step
        if (ny != 0) session.wheel(ny * STEP_WHEEL)
        if (nx != 0) session.wheelSideways(-nx * STEP_WHEEL)
    }

    override fun computeScroll() {
        if (!fling.computeScrollOffset()) return
        scroll(fling.currX - flungX, fling.currY - flungY)
        flungX = fling.currX.toFloat()
        flungY = fling.currY.toFloat()
        postInvalidateOnAnimation()
    }

    private fun tap(x: Float, y: Float) {
        var tx = x
        var ty = y
        val now = SystemClock.uptimeMillis()
        // The second tap of a double click lands where the first did, or Windows sees two single clicks.
        if (now - tapTime < DOUBLE_TAP_MILLIS && hypot(x - tapX, y - tapY) < slop * 3) {
            tx = tapX
            ty = tapY
        }
        tapX = tx
        tapY = ty
        tapTime = now
        click(tx, ty, BUTTON_LEFT)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (link == null) return true
        if (event.isFromSource(InputDevice.SOURCE_MOUSE)) return mouse(event)
        val x = event.x
        val y = event.y
        val tracker = speed ?: VelocityTracker.obtain().also { speed = it }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                requestFocus()
                fling.forceFinished(true)
                tracker.clear()
                tracker.addMovement(event)
                downX = x
                atX = x
                downY = y
                atY = y
                downTime = SystemClock.uptimeMillis()
                doing = Doing.WAITING
                press(x, y, 0)  // what is there says what a finger does
                postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                removeCallbacks(longPress)
                removeCallbacks(decide)
                if (doing == Doing.DRAGGING) press(atX, atY, 0)
                if (doing != Doing.SCROLLING) doing = Doing.TWO
                twoDownTime = event.eventTime
                downX = average(event, true)
                atX = downX
                downY = average(event, false)
                atY = downY
            }
            MotionEvent.ACTION_MOVE -> {
                tracker.addMovement(event)
                if (event.pointerCount > 1) {
                    twoFingers(event)
                    return true
                }
                when (doing) {
                    Doing.WAITING -> {
                        atX = x
                        atY = y
                        if (hypot(x - downX, y - downY) > slop) decide()
                        return true
                    }
                    Doing.HELD -> {
                        atX = x
                        atY = y
                        if (hypot(x - downX, y - downY) > slop) startDrag()
                        return true
                    }
                    Doing.DRAGGING -> press(x, y, BUTTON_LEFT)
                    Doing.SCROLLING -> scroll(x - atX, y - atY)
                    else -> return true
                }
                atX = x
                atY = y
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (doing == Doing.TWO && event.pointerCount == 2 && event.eventTime - twoDownTime < TWO_TAP_MILLIS) {
                    click(downX, downY, BUTTON_RIGHT)  // a tap with two fingers
                }
                if (doing == Doing.SCROLLING && event.pointerCount == 2) {
                    // Follow the finger that stays, without a jump.
                    val keep = if (event.actionIndex == 0) 1 else 0
                    atX = event.getX(keep)
                    atY = event.getY(keep)
                    tracker.clear()
                } else if (doing != Doing.SCROLLING) {
                    doing = Doing.NOTHING
                }
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPress)
                removeCallbacks(decide)
                when (doing) {
                    Doing.WAITING -> tap(x, y)
                    Doing.HELD -> click(downX, downY, BUTTON_RIGHT)
                    Doing.DRAGGING -> {
                        press(x, y, BUTTON_LEFT)
                        press(x, y, 0)
                    }
                    Doing.SCROLLING -> {
                        tracker.computeCurrentVelocity(1000)
                        flungX = 0f
                        flungY = 0f
                        fling.fling(
                            0, 0,
                            if (sideways) tracker.xVelocity.toInt() else 0,
                            if (sideways) 0 else tracker.yVelocity.toInt(),
                            -FLING_LIMIT, FLING_LIMIT, -FLING_LIMIT, FLING_LIMIT,
                        )
                        postInvalidateOnAnimation()
                    }
                    else -> Unit
                }
                doing = Doing.NOTHING
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPress)
                removeCallbacks(decide)
                if (doing == Doing.DRAGGING) press(atX, atY, 0)
                doing = Doing.NOTHING
            }
        }
        return true
    }

    /** Two fingers that move together scroll. */
    private fun twoFingers(event: MotionEvent) {
        if (doing != Doing.TWO && doing != Doing.SCROLLING) return
        val x = average(event, true)
        val y = average(event, false)
        if (doing == Doing.TWO) {
            if (hypot(x - downX, y - downY) <= slop) return
            doing = Doing.SCROLLING
            sideways = abs(x - downX) > abs(y - downY)
            leftX = 0f
            leftY = 0f
        }
        scroll(x - atX, y - atY)
        atX = x
        atY = y
    }

    private fun average(event: MotionEvent, horizontal: Boolean): Float {
        if (event.pointerCount < 2) return if (horizontal) event.x else event.y
        return if (horizontal) (event.getX(0) + event.getX(1)) / 2 else (event.getY(0) + event.getY(1)) / 2
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    // ---- Mouse ----

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        val session = link ?: return false
        if (!event.isFromSource(InputDevice.SOURCE_CLASS_POINTER)) return super.onGenericMotionEvent(event)
        return when (event.actionMasked) {
            MotionEvent.ACTION_HOVER_MOVE, MotionEvent.ACTION_HOVER_ENTER -> {
                session.pointer(desktopX(event.x), desktopY(event.y), mouseButtons)
                true
            }
            MotionEvent.ACTION_SCROLL -> {
                val vertical = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
                val horizontal = event.getAxisValue(MotionEvent.AXIS_HSCROLL)
                if (vertical != 0f) session.wheel((vertical * WHEEL_NOTCH).roundToInt())
                if (horizontal != 0f) session.wheelSideways((horizontal * WHEEL_NOTCH).roundToInt())
                true
            }
            else -> mouse(event)
        }
    }

    private fun mouse(event: MotionEvent): Boolean {
        val session = link ?: return true
        val state = event.buttonState
        mouseButtons = (if (state and MotionEvent.BUTTON_PRIMARY != 0) BUTTON_LEFT else 0) or
            (if (state and MotionEvent.BUTTON_SECONDARY != 0) BUTTON_RIGHT else 0) or
            (if (state and MotionEvent.BUTTON_TERTIARY != 0) BUTTON_MIDDLE else 0)
        if (event.actionMasked == MotionEvent.ACTION_UP) mouseButtons = 0
        session.pointer(desktopX(event.x), desktopY(event.y), mouseButtons)
        return true
    }

    // ---- Keys ----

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

    /** Presses a key and lets it go, or a chord such as Alt+Tab. */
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

    override fun onDetachedFromWindow() {
        speed?.recycle()
        speed = null
        super.onDetachedFromWindow()
    }

    companion object {
        private const val BUTTON_LEFT = 1
        private const val BUTTON_RIGHT = 2
        private const val BUTTON_MIDDLE = 4
        private const val WHEEL_NOTCH = 120
        private const val MAX_DELETE = 64

        /** A line of text is about 18 pixels high and scrolls by a third of a notch (PocketNT's numbers). */
        private const val STEP = 4.5f
        private const val STEP_WHEEL = 10  // smooth sub-notch wheel ticks

        private const val ANSWER_WAIT_MILLIS = 200L  // how long the host's "scroll or drag" answer is waited for
        private const val ANSWER_POLL_MILLIS = 30L
        private const val DOUBLE_TAP_MILLIS = 400L
        private const val TWO_TAP_MILLIS = 300L
        private const val FLING_LIMIT = 100_000
    }
}
