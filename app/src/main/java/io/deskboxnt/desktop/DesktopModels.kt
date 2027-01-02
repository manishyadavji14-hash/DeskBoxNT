package io.deskboxnt.desktop

/** The desktop Windows draws: its pixels, how large it shows things, and how often the screen can show a new picture. */
data class DesktopDisplayConfiguration(
    val width: Int,
    val height: Int,
    val dpi: Int,
    val refreshHertz: Int,
) {
    init {
        require(width in MIN_WIDTH..MAX_SIDE) { "Desktop width $width is outside the supported range" }
        require(height in MIN_HEIGHT..MAX_SIDE) { "Desktop height $height is outside the supported range" }
        require(width.toLong() * height <= MAX_PIXELS) { "Desktop pixel count is too large" }
        require(dpi in MIN_DPI..MAX_DPI) { "Desktop DPI is outside the supported range" }
        require(refreshHertz in MIN_REFRESH_HERTZ..MAX_REFRESH_HERTZ) { "Desktop refresh rate is outside the supported range" }
    }

    companion object {
        const val MIN_WIDTH = 320
        const val MIN_HEIGHT = 240
        const val MAX_SIDE = 4096
        const val MAX_PIXELS = 4096L * 2160L
        const val MIN_DPI = 96
        const val MAX_DPI = 480
        const val MIN_REFRESH_HERTZ = 30
        const val MAX_REFRESH_HERTZ = 165
    }
}

/** What the user chose under Display. */
data class DisplayChoices(
    /** 100 for every pixel of the screen, or fewer: 75 or 50, which draws faster and looks softer. */
    val resolutionPercent: Int = 100,
    /** 0 chooses the size of text and icons by itself; otherwise Windows' scale, 100 to 350 percent. */
    val textPercent: Int = 0,
) {
    companion object {
        val RESOLUTIONS = listOf(100, 75, 50)
        val TEXT_SIZES = listOf(0, 100, 125, 150, 175, 200, 250, 300)
    }
}
