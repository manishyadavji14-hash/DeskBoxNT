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
