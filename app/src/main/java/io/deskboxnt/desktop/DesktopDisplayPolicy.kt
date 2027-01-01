package io.deskboxnt.desktop

import kotlin.math.roundToInt

object DesktopDisplayPolicy {
    fun resolve(
        metrics: SurfaceMetrics,
        preferences: RenderPreferences,
        generation: Int,
    ): DesktopDisplayConfiguration {
        require(metrics.width > 0 && metrics.height > 0) { "Surface dimensions must be positive" }
        require(metrics.densityDpi > 0) { "Surface density must be positive" }
        require(metrics.refreshRateHertz.isFinite() && metrics.refreshRateHertz > 0f) {
            "Surface refresh rate must be positive"
        }
        require(preferences.renderScale.isFinite()) { "Render scale must be finite" }
        require(preferences.logicalDpiScale.isFinite()) { "Logical DPI scale must be finite" }
        require(generation > 0) { "Display generation must be positive" }

        val renderScale = preferences.renderScale.coerceIn(MIN_RENDER_SCALE, MAX_RENDER_SCALE)
        var width = aligned((metrics.width * renderScale).roundToInt()).coerceAtLeast(
            DesktopDisplayConfiguration.MIN_WIDTH,
        )
        var height = aligned((metrics.height * renderScale).roundToInt()).coerceAtLeast(
            DesktopDisplayConfiguration.MIN_HEIGHT,
        )

        val dimensionScale = minOf(
            1.0,
            DesktopDisplayConfiguration.MAX_WIDTH.toDouble() / width,
            DesktopDisplayConfiguration.MAX_HEIGHT.toDouble() / height,
        )
        if (dimensionScale < 1.0) {
            width = aligned((width * dimensionScale).toInt())
            height = aligned((height * dimensionScale).toInt())
        }

        val pixels = width.toLong() * height
        if (pixels > DesktopDisplayConfiguration.MAX_PIXELS) {
            val pixelScale = kotlin.math.sqrt(
                DesktopDisplayConfiguration.MAX_PIXELS.toDouble() / pixels,
            )
            width = aligned((width * pixelScale).toInt())
            height = aligned((height * pixelScale).toInt())
        }

        width = width.coerceIn(
            DesktopDisplayConfiguration.MIN_WIDTH,
            DesktopDisplayConfiguration.MAX_WIDTH,
        )
        height = height.coerceIn(
            DesktopDisplayConfiguration.MIN_HEIGHT,
            DesktopDisplayConfiguration.MAX_HEIGHT,
        )
        val dpi = (metrics.densityDpi * preferences.logicalDpiScale)
            .roundToInt()
            .coerceIn(DesktopDisplayConfiguration.MIN_DPI, DesktopDisplayConfiguration.MAX_DPI)
        val refresh = (metrics.refreshRateHertz * 1000f)
            .roundToInt()
            .coerceIn(
                DesktopDisplayConfiguration.MIN_REFRESH_MILLIHERTZ,
                DesktopDisplayConfiguration.MAX_REFRESH_MILLIHERTZ,
            )
        return DesktopDisplayConfiguration(
            width = width,
            height = height,
            dpi = dpi,
            refreshMilliHertz = refresh,
            generation = generation,
            orientationDegrees = normalizeRotation(metrics.rotationDegrees),
        ).validated()
    }

    private fun aligned(value: Int): Int = value.coerceAtLeast(0) and
        (DesktopDisplayConfiguration.PIXEL_ALIGNMENT - 1).inv()

    private fun normalizeRotation(value: Int): Int {
        val normalized = ((value % 360) + 360) % 360
        return when (normalized) {
            in 45 until 135 -> 90
            in 135 until 225 -> 180
            in 225 until 315 -> 270
            else -> 0
        }
    }

    private const val MIN_RENDER_SCALE = 0.5f
    private const val MAX_RENDER_SCALE = 1.0f
}
