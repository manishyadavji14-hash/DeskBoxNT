package io.deskboxnt.desktop

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The keys of a PC that a phone's keyboard has not, in a row above it, as PocketNT's KeyRow. Ctrl, Alt, Shift and Win wait for
 * the next key, also one typed on Android's keyboard; tapped twice they let go.
 */
@SuppressLint("ViewConstructor")  // made in code only, for one desktop
class DesktopKeyRow(context: Context, private val desktop: DesktopView, dark: Boolean) : HorizontalScrollView(context) {
    private data class Key(val name: String, val code: Int)

    private val buttons = mutableListOf<Pair<Key, TextView>>()
    private val ink = if (dark) Color.WHITE else 0xFF1B1B1B.toInt()
    private val back = if (dark) 0xF0202020.toInt() else 0xF0F3F3F3.toInt()

    init {
        isHorizontalScrollBarEnabled = false
        setBackgroundColor(back)
        val row = LinearLayout(context)
        val density = resources.displayMetrics.density
        for (key in KEYS) {
            val button = if (key.code != -DesktopView.WIN) TextView(context) else object : TextView(context) {
                override fun onDraw(canvas: Canvas) = drawWindowsKey(this, canvas)
            }
            button.text = key.name
            button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            button.gravity = Gravity.CENTER
            button.minWidth = (44 * density).toInt()
            button.setPadding((10 * density).toInt(), 0, (10 * density).toInt(), 0)
            button.isFocusable = false
            button.setTextColor(ink)
            button.setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                when {
                    key.code == COPY -> desktop.combo(0x11, 0x43)
                    key.code == PASTE -> desktop.combo(0x11, 0x56)
                    key.code == -DesktopView.WIN && desktop.latched and DesktopView.WIN != 0 -> {
                        desktop.latch(DesktopView.WIN)  // Win twice: Start
                        desktop.press(WindowsKeys.VK_LWIN)
                    }
                    key.code < 0 -> desktop.latch(-key.code)
                    else -> desktop.press(key.code)
                }
            }
            buttons += key to button
            row.addView(button, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT))
        }
        addView(row, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        showLatched()
    }

    /** Held keys are blue until the next key. */
    fun showLatched() {
        for ((key, button) in buttons) {
            if (key.code >= 0 || key.code == COPY || key.code == PASTE) continue
            val held = desktop.latched and -key.code != 0
            button.setBackgroundColor(if (held) ACCENT else Color.TRANSPARENT)
            button.setTextColor(if (held) Color.WHITE else ink)
        }
    }

    companion object {
        private const val COPY = -100
        private const val PASTE = -101
        private const val ACCENT = 0xFF0067C0.toInt()
        private val KEYS = listOf(
            Key("Esc", 0x1B), Key("Tab", 0x09), Key("Ctrl", -DesktopView.CTRL), Key("Alt", -DesktopView.ALT),
            Key("Shift", -DesktopView.SHIFT), Key("Win", -DesktopView.WIN), Key("^C", COPY), Key("^V", PASTE),
            Key("←", 0x25), Key("↑", 0x26), Key("↓", 0x28), Key("→", 0x27), Key("Del", 0x2E), Key("Home", 0x24),
            Key("End", 0x23), Key("PgUp", 0x21), Key("PgDn", 0x22),
            Key("F1", 0x70), Key("F2", 0x71), Key("F3", 0x72), Key("F4", 0x73), Key("F5", 0x74), Key("F6", 0x75),
            Key("F7", 0x76), Key("F8", 0x77), Key("F9", 0x78), Key("F10", 0x79), Key("F11", 0x7A), Key("F12", 0x7B),
        )

        /** Four squares, as on the key of a PC's keyboard. */
        fun drawWindowsKey(key: TextView, canvas: Canvas) {
            var cx = key.width / 2f
            var cy = key.height / 2f
            val size = minOf(7 * key.resources.displayMetrics.density, minOf(cx, cy) * .66f)
            cx += key.scrollX
            cy += key.scrollY
            val gap = maxOf(.5f, size / 10)
            val paint = key.paint
            paint.color = key.currentTextColor
            canvas.drawRect(cx - size, cy - size, cx - gap, cy - gap, paint)
            canvas.drawRect(cx + gap, cy - size, cx + size, cy - gap, paint)
            canvas.drawRect(cx - size, cy + gap, cx - gap, cy + size, paint)
            canvas.drawRect(cx + gap, cy + gap, cx + size, cy + size, paint)
        }
    }
}
