package io.deskboxnt.desktop

import android.content.Context
import android.graphics.Color
import android.util.AttributeSet
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import kotlin.math.hypot

class DesktopSurfaceView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : SurfaceView(context, attrs), SurfaceHolder.Callback {
    var sessionBridge: DesktopSessionBridge? = null
    var pointerMode: PointerMode = PointerMode.TRACKPAD
    var renderPreferences: RenderPreferences = RenderPreferences()

    private var generation = 0
    private var configuration: DesktopDisplayConfiguration? = null
    private var trackpadPointerId = MotionEvent.INVALID_POINTER_ID
    private var trackpadX = 0f
    private var trackpadY = 0f
    private var trackpadDistance = 0f
    private var trackpadDownNanos = 0L

    private val inputRouter = DesktopInputRouter(
        object : DesktopInputSink {
            override fun send(event: DesktopInputEvent) {
                sessionBridge?.send(event)
            }
        },
    )

    init {
        holder.addCallback(this)
        setBackgroundColor(Color.BLACK)
        isFocusable = true
        isFocusableInTouchMode = true
        contentDescription = "DeskBoxNT Windows desktop surface"
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        publishSurface(holder.surface, width, height, firstAttachment = true)
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        publishSurface(holder.surface, width, height, firstAttachment = configuration == null)
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        configuration = null
        sessionBridge?.onSurfaceDestroyed()
    }

    fun refreshDisplayConfiguration() {
        if (holder.surface.isValid) publishSurface(holder.surface, width, height, firstAttachment = false)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        requestFocus()
        return when (pointerMode) {
            PointerMode.TRACKPAD -> routeTrackpad(event)
            PointerMode.DIRECT_TOUCH -> routeDirectTouch(event)
        }
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.source and InputDevice.SOURCE_MOUSE != InputDevice.SOURCE_MOUSE) {
            return super.onGenericMotionEvent(event)
        }
        val timestamp = event.eventTime * NANOS_PER_MILLISECOND
        val flags = DesktopInputFlags.FROM_MOUSE
        when (event.actionMasked) {
            MotionEvent.ACTION_HOVER_MOVE,
            MotionEvent.ACTION_MOVE -> inputRouter.absolutePointer(
                event.deviceId,
                timestamp,
                guestX(event.x),
                guestY(event.y),
                flags or DesktopInputFlags.HOVER,
            )
            MotionEvent.ACTION_SCROLL -> inputRouter.scroll(
                event.deviceId,
                timestamp,
                event.getAxisValue(MotionEvent.AXIS_HSCROLL),
                event.getAxisValue(MotionEvent.AXIS_VSCROLL),
                flags,
            )
            MotionEvent.ACTION_BUTTON_PRESS,
            MotionEvent.ACTION_BUTTON_RELEASE -> inputRouter.pointerButton(
                event.deviceId,
                timestamp,
                event.actionButton,
                event.actionMasked == MotionEvent.ACTION_BUTTON_PRESS,
                flags,
            )
            else -> return super.onGenericMotionEvent(event)
        }
        return true
    }

    override fun onCapturedPointerEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_MOVE) {
            val configuration = configuration ?: return true
            val scaleX = configuration.width.toFloat() / width.coerceAtLeast(1)
            val scaleY = configuration.height.toFloat() / height.coerceAtLeast(1)
            inputRouter.relativePointer(
                event.deviceId,
                event.eventTime * NANOS_PER_MILLISECOND,
                event.x * scaleX,
                event.y * scaleY,
                DesktopInputFlags.FROM_MOUSE,
            )
            return true
        }
        return super.onCapturedPointerEvent(event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        routeKey(event, pressed = true)
        return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        routeKey(event, pressed = false)
        return true
    }

    override fun onCheckIsTextEditor(): Boolean = true

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        outAttrs.inputType = android.text.InputType.TYPE_CLASS_TEXT or
            android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_NONE
        return object : BaseInputConnection(this, false) {
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                if (!text.isNullOrEmpty()) inputRouter.text(0, System.nanoTime(), text)
                return true
            }
        }
    }

    private fun publishSurface(surface: Surface, width: Int, height: Int, firstAttachment: Boolean) {
        if (!surface.isValid || width <= 0 || height <= 0) return
        val rotation = when (display?.rotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        val next = DesktopDisplayPolicy.resolve(
            SurfaceMetrics(
                width = width,
                height = height,
                densityDpi = resources.displayMetrics.densityDpi,
                refreshRateHertz = display?.refreshRate?.takeIf { it > 0f } ?: DEFAULT_REFRESH_HERTZ,
                rotationDegrees = rotation,
            ),
            renderPreferences,
            ++generation,
        )
        configuration = next
        if (firstAttachment) {
            sessionBridge?.onSurfaceAvailable(surface, next)
        } else {
            sessionBridge?.onDisplayConfigurationChanged(next)
        }
    }

    private fun routeTrackpad(event: MotionEvent): Boolean {
        val timestamp = event.eventTime * NANOS_PER_MILLISECOND
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                trackpadPointerId = event.getPointerId(0)
                trackpadX = event.x
                trackpadY = event.y
                trackpadDistance = 0f
                trackpadDownNanos = timestamp
            }
            MotionEvent.ACTION_MOVE -> {
                val index = event.findPointerIndex(trackpadPointerId)
                if (index < 0) return true
                val x = event.getX(index)
                val y = event.getY(index)
                val dx = x - trackpadX
                val dy = y - trackpadY
                trackpadDistance += hypot(dx, dy)
                trackpadX = x
                trackpadY = y
                val config = configuration
                if (config != null) {
                    inputRouter.relativePointer(
                        event.deviceId,
                        timestamp,
                        dx * config.width / width.coerceAtLeast(1),
                        dy * config.height / height.coerceAtLeast(1),
                    )
                }
            }
            MotionEvent.ACTION_UP -> {
                if (trackpadDistance <= TAP_SLOP_PIXELS &&
                    timestamp - trackpadDownNanos <= TAP_TIMEOUT_NANOS
                ) {
                    inputRouter.pointerButton(
                        event.deviceId,
                        timestamp,
                        MotionEvent.BUTTON_PRIMARY,
                        pressed = true,
                        flags = DesktopInputFlags.FROM_TOUCHPAD or DesktopInputFlags.PRIMARY,
                    )
                    inputRouter.pointerButton(
                        event.deviceId,
                        timestamp,
                        MotionEvent.BUTTON_PRIMARY,
                        pressed = false,
                        flags = DesktopInputFlags.FROM_TOUCHPAD or DesktopInputFlags.PRIMARY,
                    )
                }
                trackpadPointerId = MotionEvent.INVALID_POINTER_ID
            }
            MotionEvent.ACTION_CANCEL -> trackpadPointerId = MotionEvent.INVALID_POINTER_ID
        }
        return true
    }

    private fun routeDirectTouch(event: MotionEvent): Boolean {
        val timestamp = event.eventTime * NANOS_PER_MILLISECOND
        val changedIndex = event.actionIndex
        for (index in 0 until event.pointerCount) {
            val changed = index == changedIndex
            val flags = when (event.actionMasked) {
                MotionEvent.ACTION_DOWN,
                MotionEvent.ACTION_POINTER_DOWN -> if (changed) DesktopInputFlags.DOWN else 0
                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_POINTER_UP -> if (changed) DesktopInputFlags.UP else 0
                MotionEvent.ACTION_CANCEL -> DesktopInputFlags.UP
                else -> 0
            } or if (index == 0) DesktopInputFlags.PRIMARY else 0
            inputRouter.touchContact(
                event.deviceId,
                timestamp,
                event.getPointerId(index),
                guestX(event.getX(index)),
                guestY(event.getY(index)),
                event.getPressure(index),
                flags,
            )
        }
        return true
    }

    private fun routeKey(event: KeyEvent, pressed: Boolean) {
        inputRouter.key(
            deviceId = event.deviceId,
            timestampNanos = event.eventTime * NANOS_PER_MILLISECOND,
            androidKeyCode = event.keyCode,
            scanCode = event.scanCode,
            pressed = pressed,
            repeat = event.repeatCount > 0,
            codePoint = event.unicodeChar,
        )
    }

    private fun guestX(value: Float): Float = value *
        (configuration?.width ?: width.coerceAtLeast(1)) / width.coerceAtLeast(1)

    private fun guestY(value: Float): Float = value *
        (configuration?.height ?: height.coerceAtLeast(1)) / height.coerceAtLeast(1)

    companion object {
        private const val DEFAULT_REFRESH_HERTZ = 60f
        private const val NANOS_PER_MILLISECOND = 1_000_000L
        private const val TAP_TIMEOUT_NANOS = 250L * NANOS_PER_MILLISECOND
        private const val TAP_SLOP_PIXELS = 24f
    }
}
