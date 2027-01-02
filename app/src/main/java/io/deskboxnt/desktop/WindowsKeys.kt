package io.deskboxnt.desktop

import android.view.KeyEvent

/** Android key codes to Windows virtual-key codes, as PocketNT's PanelView maps them. */
object WindowsKeys {
    const val VK_BACK = 0x08
    const val VK_TAB = 0x09
    const val VK_RETURN = 0x0D
    const val VK_CONTROL = 0x11
    const val VK_MENU = 0x12
    const val VK_ESCAPE = 0x1B
    const val VK_DELETE = 0x2E
    const val VK_LWIN = 0x5B

    private val MARKS = intArrayOf(
        KeyEvent.KEYCODE_COMMA, KeyEvent.KEYCODE_PERIOD, KeyEvent.KEYCODE_SLASH, KeyEvent.KEYCODE_SEMICOLON,
        KeyEvent.KEYCODE_APOSTROPHE, KeyEvent.KEYCODE_LEFT_BRACKET, KeyEvent.KEYCODE_RIGHT_BRACKET,
        KeyEvent.KEYCODE_BACKSLASH, KeyEvent.KEYCODE_MINUS, KeyEvent.KEYCODE_EQUALS, KeyEvent.KEYCODE_GRAVE,
    )
    private val MARK_KEYS = intArrayOf(0xBC, 0xBE, 0xBF, 0xBA, 0xDE, 0xDB, 0xDD, 0xDC, 0xBD, 0xBB, 0xC0)

    private const val PLAIN = ",./;'[]\\-=`"

    /** The key that types this character without Shift on a US keyboard, 0 if none does: for Ctrl+C and the like. */
    fun virtualKeyOf(c: Char): Int {
        val upper = c.uppercaseChar()
        return when {
            upper in 'A'..'Z' -> upper.code
            c in '0'..'9' -> c.code
            c == ' ' -> 0x20
            c == '\n' -> VK_RETURN
            PLAIN.indexOf(c) >= 0 -> MARK_KEYS[PLAIN.indexOf(c)]
            else -> 0
        }
    }

    /** Windows' code of a key, 0 if it has none. */
    fun virtualKey(keyCode: Int): Int {
        if (keyCode in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z) return 'A'.code + keyCode - KeyEvent.KEYCODE_A
        if (keyCode in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9) return '0'.code + keyCode - KeyEvent.KEYCODE_0
        if (keyCode in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12) return 0x70 + keyCode - KeyEvent.KEYCODE_F1
        if (keyCode in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9) return 0x60 + keyCode - KeyEvent.KEYCODE_NUMPAD_0
        MARKS.indexOf(keyCode).takeIf { it >= 0 }?.let { return MARK_KEYS[it] }
        return when (keyCode) {
            KeyEvent.KEYCODE_DEL -> VK_BACK
            KeyEvent.KEYCODE_TAB -> VK_TAB
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> VK_RETURN
            KeyEvent.KEYCODE_SHIFT_LEFT -> 0xA0
            KeyEvent.KEYCODE_SHIFT_RIGHT -> 0xA1
            KeyEvent.KEYCODE_CTRL_LEFT -> 0xA2
            KeyEvent.KEYCODE_CTRL_RIGHT -> 0xA3
            KeyEvent.KEYCODE_ALT_LEFT -> VK_MENU
            KeyEvent.KEYCODE_ALT_RIGHT -> 0xA5
            KeyEvent.KEYCODE_BREAK -> 0x13
            KeyEvent.KEYCODE_ESCAPE -> VK_ESCAPE
            KeyEvent.KEYCODE_SPACE -> 0x20
            KeyEvent.KEYCODE_PAGE_UP -> 0x21
            KeyEvent.KEYCODE_PAGE_DOWN -> 0x22
            KeyEvent.KEYCODE_MOVE_END -> 0x23
            KeyEvent.KEYCODE_MOVE_HOME -> 0x24
            KeyEvent.KEYCODE_DPAD_LEFT -> 0x25
            KeyEvent.KEYCODE_DPAD_UP -> 0x26
            KeyEvent.KEYCODE_DPAD_RIGHT -> 0x27
            KeyEvent.KEYCODE_DPAD_DOWN -> 0x28
            KeyEvent.KEYCODE_SYSRQ -> 0x2C
            KeyEvent.KEYCODE_INSERT -> 0x2D
            KeyEvent.KEYCODE_FORWARD_DEL -> VK_DELETE
            KeyEvent.KEYCODE_META_LEFT, KeyEvent.KEYCODE_META_RIGHT -> VK_LWIN
            KeyEvent.KEYCODE_MENU -> 0x5D
            KeyEvent.KEYCODE_CAPS_LOCK -> 0x14
            KeyEvent.KEYCODE_NUM_LOCK -> 0x90
            KeyEvent.KEYCODE_SCROLL_LOCK -> 0x91
            KeyEvent.KEYCODE_NUMPAD_MULTIPLY -> 0x6A
            KeyEvent.KEYCODE_NUMPAD_ADD -> 0x6B
            KeyEvent.KEYCODE_NUMPAD_SUBTRACT -> 0x6D
            KeyEvent.KEYCODE_NUMPAD_DOT -> 0x6E
            KeyEvent.KEYCODE_NUMPAD_DIVIDE -> 0x6F
            else -> 0
        }
    }
}
