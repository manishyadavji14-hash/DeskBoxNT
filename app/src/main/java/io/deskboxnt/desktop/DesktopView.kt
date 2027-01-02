package io.deskboxnt.desktop

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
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
import android.view.WindowInsets
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.OverScroller
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Shows the Windows desktop that the session host composes, scaled to fit, and turns Android input into the host's lines.
 * Nothing here is a simulated Windows UI: every pixel drawn comes from the NT core's frame memory, or from the GPU's own
 * pictures that the host hands over without a copy.
 *
 * Touch follows PocketNT's PanelView. A tap clicks. A finger that moves scrolls the content under it, like on a phone,
 * except where there is something to take hold of: a title bar, a slider, a scroll bar, the desktop's icons. The host decides
 * which by hit-testing the point the finger went down on ("g" lines). A long press alone is a right click; a long press and
 * then a move always drags. Two fingers scroll, and a two-finger tap is a right click. A scroll that is let go keeps going.
 *
 * With the mouse on, the screen is a trackpad for a pointer drawn over the picture: a finger moves it, faster the faster it
 * goes, a tap clicks where it points, a long press holds the left button, two fingers turn the wheel and a two-finger tap is
 * the right button. A mouse, a touchpad and a hardware keyboard go straight through.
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

    /** A finger went down: true if that touch is for something else (it closes the menu), and not for Windows. */
    var onTouched: () -> Boolean = { false }

    /** The modifiers that the row of PC keys holds for the next key changed. */
    var onLatched: () -> Unit = {}

    /** Whether Android's keyboard is wanted, as the user or a text field asked. */
    var keyboardWanted = false
        private set

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val target = RectF()
    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val density = resources.displayMetrics.density
    private val fling = OverScroller(context)

    private enum class Doing { NOTHING, WAITING, SCROLLING, DRAGGING, HELD, TWO, CLOSING }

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
        val session = link ?: return
        val frame: Bitmap = session.frame ?: return
        fit(frame.width, frame.height)
        SessionLink.draw(canvas, frame, target, paint)
        session.drawDirect(canvas, target.left, target.top, target.width() / frame.width, target.height() / frame.height, paint)
        if (mouseMode) drawPointer(canvas, frame.width, frame.height)
    }

    /** How much of the view Android's keyboard and the row of PC keys cover, from the bottom. */
    var covered = 0
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    private fun fit(frameWidth: Int, frameHeight: Int) {
        val scale = minOf(width / frameWidth.toFloat(), height / frameHeight.toFloat())
        val w = frameWidth * scale
        val h = frameHeight * scale
        var left = (width - w) / 2f
        var top = (height - h) / 2f
        // Above the keyboard, enough of the desktop slides up to keep the caret, or else the taskbar, in sight (PocketNT).
        if (covered > 0) {
            val visibleBottom = height - covered.toFloat()
            if (!caret.isEmpty) {
                val below = top + (caret.bottom + 24 * desktopDpi / 96f) * scale - visibleBottom
                if (below > 0) top -= below
            } else if (top + h > visibleBottom) {
                top = max(0f, visibleBottom - h)
            }
        }
        val exact = kotlin.math.abs(scale - 1f) < 0.005f
        if (exact) {
            left = kotlin.math.round(left)
            top = kotlin.math.round(top)
            target.set(left, top, left + frameWidth, top + frameHeight)
        } else {
            target.set(left, top, left + w, top + h)
        }
        paint.isFilterBitmap = !exact  // a pixel of Windows on one of the screen stays sharp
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
        performClick()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.isFromSource(InputDevice.SOURCE_MOUSE)) return if (link == null) true else mouse(event)
        if (event.actionMasked == MotionEvent.ACTION_DOWN && onTouched()) {
            doing = Doing.CLOSING
            return true
        }
        if (doing == Doing.CLOSING) {
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) doing = Doing.NOTHING
            return true
        }
        if (link == null) return true
        if (mouseMode) return trackpad(event)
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
        var sum = 0f
        for (i in 0 until event.pointerCount) sum += if (horizontal) event.getX(i) else event.getY(i)
        return sum / event.pointerCount
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    // ---- The trackpad: a pointer of our own over the picture ----

    var mouseMode = false
        private set
    private var cursorX = -1f  // in desktop pixels
    private var cursorY = -1f
    private var cursorKnown = false
    private var virtualButtons = 0
    private var lastLocalCursor = 0L
    private var padDoing = PadDoing.NONE
    private var padDownX = 0f
    private var padDownY = 0f
    private var padLastX = 0f
    private var padLastY = 0f
    private var padMoved = false
    private var padHeld = false
    private var padTwoDownTime = 0L
    private var padSpeed = 0f
    private var padMoveAt = 0L
    private val padLongPress = Runnable {
        if (padDoing == PadDoing.ONE && !padMoved) {
            padHeld = true
            virtualButtons = virtualButtons or BUTTON_LEFT
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            sendCursor()
        }
    }
    private val pointerPath = Path()
    private val pointerFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.FILL }
    private val pointerLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
    }

    private enum class PadDoing { NONE, ONE, TWO, SCROLL, DONE }

    fun setMouseMode(on: Boolean) {
        if (on == mouseMode) return
        removeCallbacks(longPress)
        removeCallbacks(decide)
        removeCallbacks(padLongPress)
        fling.forceFinished(true)
        if (!on && virtualButtons != 0) {
            virtualButtons = 0
            sendCursor()
        }
        mouseMode = on
        doing = Doing.NOTHING
        padDoing = PadDoing.NONE
        if (on) ensureCursor()
        invalidate()
    }

    /** The host says where the pointer is. While a finger drives it here, its word is a little behind. */
    fun setCursor(x: Int, y: Int) {
        if (x != 0 || y != 0) cursorKnown = true
        if (mouseMode && (padDoing != PadDoing.NONE || SystemClock.uptimeMillis() - lastLocalCursor < 120)) return
        cursorX = x.toFloat()
        cursorY = y.toFloat()
        clampCursor()
        if (mouseMode) invalidate()
    }

    private fun ensureCursor() {
        val (w, h) = frameSize()
        if (w <= 0 || h <= 0) return
        if (!cursorKnown || cursorX < 0) {
            cursorX = w / 2f
            cursorY = h / 2f
            cursorKnown = true
        }
        clampCursor()
    }

    private fun clampCursor() {
        val (w, h) = frameSize()
        if (w <= 0 || h <= 0 || !cursorKnown) return
        cursorX = cursorX.coerceIn(0f, w - 1f)
        cursorY = cursorY.coerceIn(0f, h - 1f)
    }

    private fun sendCursor() {
        val session = link ?: return
        if (cursorX < 0 || cursorY < 0) return
        session.pointer(cursorX.roundToInt(), cursorY.roundToInt(), virtualButtons)
        lastLocalCursor = SystemClock.uptimeMillis()
    }

    private fun clickAtCursor(button: Int) {
        val session = link ?: return
        ensureCursor()
        val (w, h) = frameSize()
        if (button == BUTTON_LEFT && w > 0 && h > 0) {
            // Where a text field is tapped, for the keyboard that comes with its caret.
            fit(w, h)
            tapX = target.left + cursorX * target.width() / w
            tapY = target.top + cursorY * target.height() / h
            tapTime = SystemClock.uptimeMillis()
        }
        val x = cursorX.roundToInt()
        val y = cursorY.roundToInt()
        session.pointer(x, y, virtualButtons)
        session.pointer(x, y, virtualButtons or button)
        session.pointer(x, y, virtualButtons)
        lastLocalCursor = SystemClock.uptimeMillis()
    }

    /** Moves the pointer by a finger's travel in the view; faster fingers go further (PocketNT's gain). */
    private fun moveCursorBy(dx: Float, dy: Float) {
        val (w, h) = frameSize()
        if (w <= 0 || h <= 0) return
        fit(w, h)
        if (target.width() <= 0f) return
        val now = SystemClock.uptimeMillis()
        val travel = hypot(dx, dy)
        if (travel > 0) {
            val gap = if (padMoveAt == 0L) 0L else now - padMoveAt
            if (gap > 80) {
                padSpeed = 0f
            } else if (gap > 0) {
                val dt = gap.coerceIn(4, 80).toFloat()
                val fingerSpeed = travel / density / dt
                padSpeed = if (padSpeed > 0) padSpeed * 0.55f + fingerSpeed * 0.45f else fingerSpeed
            }
        } else {
            padSpeed = 0f
        }
        padMoveAt = now
        val gain = 1 + 0.6f * smooth((padSpeed - 0.35f) / 1.15f)
        cursorX += dx * w / target.width() * gain
        cursorY += dy * h / target.height() * gain
        clampCursor()
        sendCursor()
        invalidate()
    }

    private fun smooth(value: Float): Float {
        val t = value.coerceIn(0f, 1f)
        return t * t * (3 - 2 * t)
    }

    private fun trackpad(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                requestFocus()
                fling.forceFinished(true)
                ensureCursor()
                padSpeed = 0f
                padMoveAt = 0L
                padDownX = event.x
                padLastX = event.x
                padDownY = event.y
                padLastY = event.y
                padMoved = false
                padHeld = false
                padDoing = PadDoing.ONE
                sendCursor()
                postDelayed(padLongPress, PAD_LONG_PRESS_MILLIS)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                removeCallbacks(padLongPress)
                if (padDoing == PadDoing.SCROLL) {
                    padLastX = average(event, true)
                    padLastY = average(event, false)
                    return true
                }
                releasePadDrag()
                padDownX = average(event, true)
                padLastX = padDownX
                padDownY = average(event, false)
                padLastY = padDownY
                padTwoDownTime = event.eventTime
                padMoved = false
                padDoing = PadDoing.TWO
            }
            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount > 1) {
                    val x = average(event, true)
                    val y = average(event, false)
                    if (padDoing == PadDoing.TWO && hypot(x - padDownX, y - padDownY) > dp(12f)) {
                        padDoing = PadDoing.SCROLL
                        padMoved = true
                        sideways = abs(x - padDownX) > abs(y - padDownY)
                        leftX = 0f
                        leftY = 0f
                    }
                    if (padDoing == PadDoing.SCROLL) scroll(x - padLastX, y - padLastY)
                    padLastX = x
                    padLastY = y
                    return true
                }
                if (padDoing != PadDoing.ONE) return true
                val x = event.x
                val y = event.y
                var dx = x - padLastX
                var dy = y - padLastY
                if (!padMoved && hypot(x - padDownX, y - padDownY) > dp(3f)) {
                    padMoved = true
                    if (!padHeld) removeCallbacks(padLongPress)
                    dx = x - padDownX
                    dy = y - padDownY
                }
                if (padMoved && (dx != 0f || dy != 0f)) moveCursorBy(dx, dy)
                padLastX = x
                padLastY = y
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (padDoing == PadDoing.TWO && !padMoved && event.pointerCount == 2 && event.eventTime - padTwoDownTime < TWO_TAP_MILLIS + 50) {
                    clickAtCursor(BUTTON_RIGHT)
                }
                if (padDoing == PadDoing.SCROLL && event.pointerCount == 2) {
                    val keep = if (event.actionIndex == 0) 1 else 0
                    padLastX = event.getX(keep)
                    padLastY = event.getY(keep)
                    return true
                }
                padDoing = PadDoing.DONE
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(padLongPress)
                if (padDoing == PadDoing.ONE) {
                    if (padHeld) releasePadDrag()
                    else if (!padMoved) clickAtCursor(BUTTON_LEFT)
                } else if (padHeld) {
                    releasePadDrag()
                }
                padDoing = PadDoing.NONE
                padHeld = false
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(padLongPress)
                releasePadDrag()
                padDoing = PadDoing.NONE
            }
        }
        return true
    }

    private fun releasePadDrag() {
        if (padHeld && virtualButtons and BUTTON_LEFT != 0) {
            virtualButtons = virtualButtons and BUTTON_LEFT.inv()
            sendCursor()
        }
        padHeld = false
    }

    /** An arrow where Windows' pointer is, as large as a mouse pointer is at this DPI. */
    private fun drawPointer(canvas: Canvas, frameWidth: Int, frameHeight: Int) {
        if (!cursorKnown || cursorX < 0) return
        val x = target.left + cursorX * target.width() / frameWidth
        val y = target.top + cursorY * target.height() / frameHeight
        val size = max(dp(18f), 20f * desktopDpi / 96f * target.width() / frameWidth)
        val u = size / 20f
        pointerPath.reset()
        pointerPath.moveTo(x, y)
        pointerPath.lineTo(x, y + 17 * u)
        pointerPath.lineTo(x + 4.2f * u, y + 13.2f * u)
        pointerPath.lineTo(x + 7 * u, y + 19.5f * u)
        pointerPath.lineTo(x + 9.6f * u, y + 18.4f * u)
        pointerPath.lineTo(x + 6.9f * u, y + 12.3f * u)
        pointerPath.lineTo(x + 12.2f * u, y + 12.3f * u)
        pointerPath.close()
        pointerLine.strokeWidth = max(1f, 1.3f * u)
        canvas.drawPath(pointerPath, pointerFill)
        canvas.drawPath(pointerPath, pointerLine)
    }

    private fun dp(value: Float): Float = value * density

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

    // ---- Android's keyboard: it comes when a text field is tapped, and goes with the caret ----

    private val caret = Rect()
    private val caretWindow = Rect()
    private var byItself = false  // it came up for a text field, and goes with it
    private val matchKeyboard = Runnable { matchKeyboard() }

    /** Where the host says the caret is, and the window it is in. */
    fun setCaret(at: Rect, window: Rect) {
        caret.set(at)
        caretWindow.set(window)
        if (covered > 0) invalidate()
        removeCallbacks(matchKeyboard)
        postDelayed(matchKeyboard, CARET_SETTLE_MILLIS)  // it goes and comes as the focus moves
    }

    private fun matchKeyboard() {
        val c = resources.configuration
        val hardware = c.keyboard == Configuration.KEYBOARD_QWERTY && c.hardKeyboardHidden == Configuration.HARDKEYBOARDHIDDEN_NO
        if (hardware) return
        if (caret.isEmpty) {
            if (byItself && keyboardWanted) showKeyboard(false)
            byItself = false
        } else if (!keyboardWanted && SystemClock.uptimeMillis() - tapTime < CARET_AFTER_TAP_MILLIS &&
            caretWindow.contains(desktopX(tapX), desktopY(tapY))
        ) {
            byItself = true
            tapTime = 0
            showKeyboard(true)
        }
    }

    fun toggleKeyboard() {
        byItself = false
        showKeyboard(!keyboardWanted)
    }

    fun showKeyboard(show: Boolean) {
        val methods = context.getSystemService(InputMethodManager::class.java) ?: return
        keyboardWanted = show
        if (show) {
            requestFocus()
            methods.restartInput(this)
            if (!methods.showSoftInput(this, 0)) windowInsetsController?.show(WindowInsets.Type.ime())
        } else {
            methods.hideSoftInputFromWindow(windowToken, 0)
        }
    }

    /** The keyboard was swiped away, or closed with Back. */
    fun keyboardGone() {
        keyboardWanted = false
        byItself = false
    }

    // ---- Keys ----

    /** Ctrl, Alt, Shift and Win that the row of PC keys holds for the next key: [SHIFT], [CTRL], [ALT], [WIN] bits. */
    var latched = 0
        private set

    fun latch(which: Int) {
        latched = latched xor which
        onLatched()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = key(keyCode, event, true) || super.onKeyDown(keyCode, event)

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean = key(keyCode, event, false) || super.onKeyUp(keyCode, event)

    private fun key(keyCode: Int, event: KeyEvent, down: Boolean): Boolean {
        val session = link ?: return false
        if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN ||
            keyCode == KeyEvent.KEYCODE_VOLUME_MUTE || keyCode == KeyEvent.KEYCODE_POWER || keyCode == KeyEvent.KEYCODE_SYSRQ
        ) {
            return false  // Android's: the volume, the screenshot chord, the screenshot key
        }
        val vk = WindowsKeys.virtualKey(keyCode)
        if (vk != 0) {
            if (latched != 0 && down && event.repeatCount == 0) {
                press(vk)
                return true
            }
            // Only printable keys say what they type; Enter must reach Windows as VK_RETURN, not as a '\n' character.
            val types = event.getUnicodeChar(event.metaState).takeIf { it >= 0x20 && it != 0x7F } ?: 0
            session.key(vk, down, types)
            return true
        }
        val character = event.getUnicodeChar(event.metaState)
        if (down && character > 0) {
            type(String(Character.toChars(character)))
            return true
        }
        return false
    }

    /** Presses a key with what the row holds for it, and lets go of that. */
    fun press(vk: Int) {
        val session = link ?: return
        val held = MODIFIERS.filter { (bit, _) -> latched and bit != 0 }
        held.forEach { (_, modifier) -> session.key(modifier, true) }
        session.key(vk, true)
        session.key(vk, false)
        held.reversed().forEach { (_, modifier) -> session.key(modifier, false) }
        if (latched != 0) {
            latched = 0
            onLatched()
        }
    }

    /** Presses a chord such as Ctrl+C, with whatever the row holds as well. */
    fun combo(modifier: Int, vk: Int) {
        val session = link ?: return
        val held = MODIFIERS.filter { (bit, key) -> latched and bit != 0 && key != modifier }.map { it.second } + modifier
        held.forEach { session.key(it, true) }
        session.key(vk, true)
        session.key(vk, false)
        held.reversed().forEach { session.key(it, false) }
        if (latched != 0) {
            latched = 0
            onLatched()
        }
    }

    /** Text from Android's keyboard. With Ctrl or the like held, a single character goes as its key, so that Ctrl+C copies. */
    private fun type(text: String) {
        val session = link ?: return
        if (latched != 0 && text.length == 1) {
            val vk = WindowsKeys.virtualKeyOf(text[0])
            if (vk != 0) {
                press(vk)
                return
            }
        }
        text.split('\n').forEachIndexed { index, part ->
            if (index > 0) {
                session.key(WindowsKeys.VK_RETURN, true)
                session.key(WindowsKeys.VK_RETURN, false)
            }
            session.text(part)
        }
    }

    override fun onCheckIsTextEditor(): Boolean = true

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
        return object : BaseInputConnection(this, false) {
            override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
                type(text.toString())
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
        const val SHIFT = 1
        const val CTRL = 2
        const val ALT = 4
        const val WIN = 8
        private val MODIFIERS = listOf(CTRL to 0x11, ALT to 0x12, SHIFT to 0x10, WIN to WindowsKeys.VK_LWIN)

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
        private const val PAD_LONG_PRESS_MILLIS = 480L
        private const val CARET_SETTLE_MILLIS = 250L
        private const val CARET_AFTER_TAP_MILLIS = 2500L
    }
}
