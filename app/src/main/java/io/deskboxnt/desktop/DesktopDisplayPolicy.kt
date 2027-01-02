package io.deskboxnt.desktop

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * How many pixels Windows gets, and at what DPI, the way PocketNT's PanelActivity decides (autoDpi, configuredDpi, desktopSize).
 * On a phone Windows shows things about twice as large as on a monitor, so that they can be touched. With the GPU a pixel of
 * Windows is one of the screen, at one of Windows' own scale steps, so text is sharp. When the CPU draws everything, fewer and
 * larger pixels at 96 DPI matter more than sharp ones.
 */
object DesktopDisplayPolicy {
    fun resolve(
        viewWidth: Int,
        viewHeight: Int,
        density: Float,
        gpu: Boolean,
        choices: DisplayChoices = DisplayChoices(),
        refreshHertz: Int = 60,
        desk: Boolean = false,
    ): DesktopDisplayConfiguration {
        require(viewWidth > 0 && viewHeight > 0) { "The view has no size" }
        require(density.isFinite() && density > 0f) { "The screen density must be positive" }
        val resolution = choices.resolutionPercent.takeIf { it in DisplayChoices.RESOLUTIONS } ?: 100
        val text = choices.textPercent.takeIf { it == 0 || it in MIN_TEXT..MAX_TEXT } ?: 0
        val scale = scale(density, desk)
        val automatic = autoDpi(scale, gpu)

        val dpi = when {
            text > 0 -> (96f * text / 100f).roundToInt()
            resolution < 100 -> (automatic * resolution / 100f).roundToInt()
            else -> automatic
        }.coerceIn(DesktopDisplayConfiguration.MIN_DPI, DesktopDisplayConfiguration.MAX_DPI)

        var width: Int
        var height: Int
        if (text > 0) {
            width = (viewWidth * resolution / 100f).roundToInt()
            height = (viewHeight * resolution / 100f).roundToInt()
        } else {
            var each = max(1f, scale * 96f / automatic)
            if (each < 1.2f) each = 1f  // things are a little larger or smaller, but sharp
            width = (viewWidth / each * resolution / 100f).roundToInt()
            height = (viewHeight / each * resolution / 100f).roundToInt()
        }

        val side = min(1.0, DesktopDisplayConfiguration.MAX_SIDE.toDouble() / max(width, height))
        val pixels = width.toLong() * height
        val area = if (pixels > DesktopDisplayConfiguration.MAX_PIXELS) sqrt(DesktopDisplayConfiguration.MAX_PIXELS.toDouble() / pixels) else 1.0
        val shrink = min(side, area)
        if (shrink < 1.0) {
            width = (width * shrink).toInt()
            height = (height * shrink).toInt()
        }
        return DesktopDisplayConfiguration(
            width = width.coerceIn(DesktopDisplayConfiguration.MIN_WIDTH, DesktopDisplayConfiguration.MAX_SIDE),
            height = height.coerceIn(DesktopDisplayConfiguration.MIN_HEIGHT, DesktopDisplayConfiguration.MAX_SIDE),
            dpi = dpi,
            refreshHertz = refreshHertz.coerceIn(DesktopDisplayConfiguration.MIN_REFRESH_HERTZ, DesktopDisplayConfiguration.MAX_REFRESH_HERTZ),
        )
    }

    /** How much larger than on a monitor: Android's density over 1.4, at least 1. A desk dock shows things as a monitor does. */
    fun scale(density: Float, desk: Boolean): Float = if (desk) 1f else max(1f, density / 1.4f)

    /** The DPI of Windows' scale steps that makes a pixel of it one of the screen; 96 without the GPU. */
    fun autoDpi(scale: Float, gpu: Boolean): Int =
        if (!gpu) 96 else min(DesktopDisplayConfiguration.MAX_DPI, 24 * (4 * scale + 0.25f).toInt())

    private const val MIN_TEXT = 100
    private const val MAX_TEXT = 350
}
