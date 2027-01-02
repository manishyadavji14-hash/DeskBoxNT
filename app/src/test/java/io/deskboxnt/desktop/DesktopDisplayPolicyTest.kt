package io.deskboxnt.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopDisplayPolicyTest {
    @Test
    fun gpuGivesEveryScreenPixelAtAWindowsScaleStep() {
        // A 1440p phone at Android density 3.5: 250 % in Windows, one Windows pixel per screen pixel.
        val result = DesktopDisplayPolicy.resolve(3168, 1440, 3.5f, gpu = true, refreshHertz = 144)
        assertEquals(3168, result.width)
        assertEquals(1440, result.height)
        assertEquals(240, result.dpi)
        assertEquals(144, result.refreshHertz)
    }

    @Test
    fun cpuDrawsFewerLargerPixelsAt96Dpi() {
        val result = DesktopDisplayPolicy.resolve(3168, 1440, 3.5f, gpu = false)
        assertEquals(96, result.dpi)
        assertEquals(1267, result.width)  // 3168 / 2.5
        assertEquals(576, result.height)
    }

    @Test
    fun fewerPixelsKeepTheSameSizeOfThings() {
        val result = DesktopDisplayPolicy.resolve(3168, 1440, 3.5f, gpu = true, choices = DisplayChoices(resolutionPercent = 50))
        assertEquals(1584, result.width)
        assertEquals(720, result.height)
        assertEquals(120, result.dpi)
    }

    @Test
    fun chosenTextSizeSetsTheDpi() {
        val result = DesktopDisplayPolicy.resolve(2400, 1080, 2.75f, gpu = true, choices = DisplayChoices(textPercent = 150))
        assertEquals(144, result.dpi)
        assertEquals(2400, result.width)
        assertEquals(1080, result.height)
    }

    @Test
    fun uprightScreensWork() {
        val result = DesktopDisplayPolicy.resolve(1440, 3168, 3.5f, gpu = false)
        assertEquals(576, result.width)
        assertEquals(1267, result.height)
    }

    @Test
    fun clampsExtremeSurfaces() {
        val huge = DesktopDisplayPolicy.resolve(9000, 5000, 1f, gpu = true, refreshHertz = 240)
        assertTrue(huge.width <= DesktopDisplayConfiguration.MAX_SIDE)
        assertTrue(huge.width.toLong() * huge.height <= DesktopDisplayConfiguration.MAX_PIXELS)
        assertEquals(DesktopDisplayConfiguration.MAX_REFRESH_HERTZ, huge.refreshHertz)
        val tiny = DesktopDisplayPolicy.resolve(200, 100, 4f, gpu = false, refreshHertz = 10)
        assertEquals(DesktopDisplayConfiguration.MIN_WIDTH, tiny.width)
        assertEquals(DesktopDisplayConfiguration.MIN_HEIGHT, tiny.height)
        assertEquals(DesktopDisplayConfiguration.MIN_REFRESH_HERTZ, tiny.refreshHertz)
    }

    @Test
    fun deskModeIsLikeAMonitor() {
        assertEquals(96, DesktopDisplayPolicy.autoDpi(DesktopDisplayPolicy.scale(3.5f, desk = true), gpu = true))
        assertEquals(480, DesktopDisplayPolicy.autoDpi(8f, gpu = true))
    }
}
