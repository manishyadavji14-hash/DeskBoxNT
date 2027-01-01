package io.deskboxnt.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopDisplayPolicyTest {
    @Test
    fun resolvesPhoneSurfaceWithAlignmentAndDeviceRefresh() {
        val result = DesktopDisplayPolicy.resolve(
            metrics = SurfaceMetrics(3168, 1440, 480, 144f, 90),
            preferences = RenderPreferences(renderScale = 0.75f, logicalDpiScale = 0.9f),
            generation = 7,
        )
        assertEquals(0, result.width % DesktopDisplayConfiguration.PIXEL_ALIGNMENT)
        assertEquals(0, result.height % DesktopDisplayConfiguration.PIXEL_ALIGNMENT)
        assertEquals(432, result.dpi)
        assertEquals(144_000, result.refreshMilliHertz)
        assertEquals(90, result.orientationDegrees)
        assertEquals(7, result.generation)
        assertTrue(result.width.toLong() * result.height <= DesktopDisplayConfiguration.MAX_PIXELS)
    }

    @Test
    fun clampsExtremeMetricsAndPreferences() {
        val result = DesktopDisplayPolicy.resolve(
            metrics = SurfaceMetrics(9000, 5000, 900, 240f, -90),
            preferences = RenderPreferences(renderScale = 4f, logicalDpiScale = 2f),
            generation = 1,
        )
        assertTrue(result.width <= DesktopDisplayConfiguration.MAX_WIDTH)
        assertTrue(result.height <= DesktopDisplayConfiguration.MAX_HEIGHT)
        assertTrue(result.width.toLong() * result.height <= DesktopDisplayConfiguration.MAX_PIXELS)
        assertEquals(DesktopDisplayConfiguration.MAX_DPI, result.dpi)
        assertEquals(DesktopDisplayConfiguration.MAX_REFRESH_MILLIHERTZ, result.refreshMilliHertz)
        assertEquals(270, result.orientationDegrees)
    }

    @Test
    fun raisesSmallSurfaceToMinimumGuestDesktop() {
        val result = DesktopDisplayPolicy.resolve(
            metrics = SurfaceMetrics(320, 240, 72, 20f, 0),
            preferences = RenderPreferences(renderScale = 0.1f, logicalDpiScale = 0.2f),
            generation = 2,
        )
        assertEquals(DesktopDisplayConfiguration.MIN_WIDTH, result.width)
        assertEquals(DesktopDisplayConfiguration.MIN_HEIGHT, result.height)
        assertEquals(DesktopDisplayConfiguration.MIN_DPI, result.dpi)
        assertEquals(DesktopDisplayConfiguration.MIN_REFRESH_MILLIHERTZ, result.refreshMilliHertz)
    }
}
