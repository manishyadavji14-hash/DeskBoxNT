package io.deskboxnt.desktop

data class DesktopDisplayConfiguration(
    val width: Int,
    val height: Int,
    val dpi: Int,
    val refreshMilliHertz: Int,
    val generation: Int,
    val orientationDegrees: Int,
) {
    fun validated(): DesktopDisplayConfiguration {
        require(width in MIN_WIDTH..MAX_WIDTH && width % PIXEL_ALIGNMENT == 0) {
            "Desktop width is outside the supported aligned range"
        }
        require(height in MIN_HEIGHT..MAX_HEIGHT && height % PIXEL_ALIGNMENT == 0) {
            "Desktop height is outside the supported aligned range"
        }
        require(width.toLong() * height <= MAX_PIXELS) { "Desktop pixel count is too large" }
        require(dpi in MIN_DPI..MAX_DPI) { "Desktop DPI is outside the supported range" }
        require(refreshMilliHertz in MIN_REFRESH_MILLIHERTZ..MAX_REFRESH_MILLIHERTZ) {
            "Desktop refresh rate is outside the supported range"
        }
        require(generation > 0) { "Display generation must be positive" }
        require(orientationDegrees in ORIENTATIONS) { "Display orientation is unsupported" }
        return this
    }

    companion object {
        const val PIXEL_ALIGNMENT = 8
        const val MIN_WIDTH = 640
        const val MIN_HEIGHT = 400
        const val MAX_WIDTH = 4096
        const val MAX_HEIGHT = 4096
        const val MAX_PIXELS = 4096L * 2160L
        const val MIN_DPI = 96
        const val MAX_DPI = 480
        const val MIN_REFRESH_MILLIHERTZ = 30_000
        const val MAX_REFRESH_MILLIHERTZ = 165_000
        private val ORIENTATIONS = setOf(0, 90, 180, 270)
    }
}

enum class DesktopInputKind(val wireId: Int) {
    POINTER_ABSOLUTE(1),
    POINTER_RELATIVE(2),
    POINTER_BUTTON(3),
    POINTER_SCROLL(4),
    TOUCH_CONTACT(5),
    KEY(6),
    TEXT(7),
    ;

    companion object {
        fun fromWireId(value: Int): DesktopInputKind = entries.firstOrNull { it.wireId == value }
            ?: throw ProtocolException("Unknown desktop input kind $value")
    }
}

object DesktopInputFlags {
    const val DOWN = 1
    const val UP = 1 shl 1
    const val PRIMARY = 1 shl 2
    const val HOVER = 1 shl 3
    const val REPEAT = 1 shl 4
    const val FROM_MOUSE = 1 shl 5
    const val FROM_TOUCHPAD = 1 shl 6
    const val FROM_TOUCHSCREEN = 1 shl 7
    const val KNOWN_MASK = DOWN or UP or PRIMARY or HOVER or REPEAT or FROM_MOUSE or
        FROM_TOUCHPAD or FROM_TOUCHSCREEN
}

data class DesktopInputEvent(
    val kind: DesktopInputKind,
    val flags: Int,
    val deviceId: Int,
    val timestampNanos: Long,
    val xFixed: Int = 0,
    val yFixed: Int = 0,
    val deltaXFixed: Int = 0,
    val deltaYFixed: Int = 0,
    val valueA: Int = 0,
    val valueB: Int = 0,
    val codePoint: Int = 0,
) {
    fun validated(): DesktopInputEvent {
        require(flags and DesktopInputFlags.KNOWN_MASK.inv() == 0) { "Input event flags are invalid" }
        require(deviceId >= 0) { "Input device ID is invalid" }
        require(timestampNanos >= 0L) { "Input timestamp is invalid" }
        require(codePoint == 0 || Character.isValidCodePoint(codePoint)) { "Input code point is invalid" }
        if (kind == DesktopInputKind.KEY) {
            require(valueA >= 0 && valueB >= 0) { "Key code or scan code is invalid" }
        }
        if (kind == DesktopInputKind.TEXT) require(codePoint != 0) { "Text input has no code point" }
        return this
    }
}

enum class PointerMode {
    TRACKPAD,
    DIRECT_TOUCH,
}

data class SurfaceMetrics(
    val width: Int,
    val height: Int,
    val densityDpi: Int,
    val refreshRateHertz: Float,
    val rotationDegrees: Int,
)

data class RenderPreferences(
    val renderScale: Float = 1.0f,
    val logicalDpiScale: Float = 1.0f,
)
