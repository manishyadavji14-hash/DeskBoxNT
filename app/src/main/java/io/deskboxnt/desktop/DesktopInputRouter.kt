package io.deskboxnt.desktop

class DesktopInputRouter(private val sink: DesktopInputSink) {
    fun absolutePointer(
        deviceId: Int,
        timestampNanos: Long,
        x: Float,
        y: Float,
        flags: Int,
    ) = emit(
        DesktopInputEvent(
            kind = DesktopInputKind.POINTER_ABSOLUTE,
            flags = flags,
            deviceId = deviceId.coerceAtLeast(0),
            timestampNanos = timestampNanos,
            xFixed = DesktopWireProtocol.toFixed16(x),
            yFixed = DesktopWireProtocol.toFixed16(y),
        ),
    )

    fun relativePointer(
        deviceId: Int,
        timestampNanos: Long,
        deltaX: Float,
        deltaY: Float,
        flags: Int = DesktopInputFlags.FROM_TOUCHPAD,
    ) = emit(
        DesktopInputEvent(
            kind = DesktopInputKind.POINTER_RELATIVE,
            flags = flags,
            deviceId = deviceId.coerceAtLeast(0),
            timestampNanos = timestampNanos,
            deltaXFixed = DesktopWireProtocol.toFixed16(deltaX),
            deltaYFixed = DesktopWireProtocol.toFixed16(deltaY),
        ),
    )

    fun pointerButton(
        deviceId: Int,
        timestampNanos: Long,
        button: Int,
        pressed: Boolean,
        flags: Int,
    ) = emit(
        DesktopInputEvent(
            kind = DesktopInputKind.POINTER_BUTTON,
            flags = flags or if (pressed) DesktopInputFlags.DOWN else DesktopInputFlags.UP,
            deviceId = deviceId.coerceAtLeast(0),
            timestampNanos = timestampNanos,
            valueA = button,
        ),
    )

    fun scroll(
        deviceId: Int,
        timestampNanos: Long,
        horizontal: Float,
        vertical: Float,
        flags: Int,
    ) = emit(
        DesktopInputEvent(
            kind = DesktopInputKind.POINTER_SCROLL,
            flags = flags,
            deviceId = deviceId.coerceAtLeast(0),
            timestampNanos = timestampNanos,
            deltaXFixed = DesktopWireProtocol.toFixed16(horizontal),
            deltaYFixed = DesktopWireProtocol.toFixed16(vertical),
        ),
    )

    fun touchContact(
        deviceId: Int,
        timestampNanos: Long,
        contactId: Int,
        x: Float,
        y: Float,
        pressure: Float,
        flags: Int,
    ) = emit(
        DesktopInputEvent(
            kind = DesktopInputKind.TOUCH_CONTACT,
            flags = flags or DesktopInputFlags.FROM_TOUCHSCREEN,
            deviceId = deviceId.coerceAtLeast(0),
            timestampNanos = timestampNanos,
            xFixed = DesktopWireProtocol.toFixed16(x),
            yFixed = DesktopWireProtocol.toFixed16(y),
            valueA = contactId,
            valueB = (pressure.coerceIn(0f, 1f) * PRESSURE_MAX).toInt(),
        ),
    )

    fun key(
        deviceId: Int,
        timestampNanos: Long,
        androidKeyCode: Int,
        scanCode: Int,
        pressed: Boolean,
        repeat: Boolean,
        codePoint: Int,
    ) = emit(
        DesktopInputEvent(
            kind = DesktopInputKind.KEY,
            flags = (if (pressed) DesktopInputFlags.DOWN else DesktopInputFlags.UP) or
                (if (repeat) DesktopInputFlags.REPEAT else 0),
            deviceId = deviceId.coerceAtLeast(0),
            timestampNanos = timestampNanos,
            valueA = androidKeyCode.coerceAtLeast(0),
            valueB = scanCode.coerceAtLeast(0),
            codePoint = codePoint.takeIf(Character::isValidCodePoint) ?: 0,
        ),
    )

    fun text(deviceId: Int, timestampNanos: Long, text: CharSequence) {
        text.codePoints().forEach { codePoint ->
            emit(
                DesktopInputEvent(
                    kind = DesktopInputKind.TEXT,
                    flags = 0,
                    deviceId = deviceId.coerceAtLeast(0),
                    timestampNanos = timestampNanos,
                    codePoint = codePoint,
                ),
            )
        }
    }

    private fun emit(event: DesktopInputEvent) {
        sink.send(event.validated())
    }

    companion object {
        private const val PRESSURE_MAX = 65_535
    }
}
