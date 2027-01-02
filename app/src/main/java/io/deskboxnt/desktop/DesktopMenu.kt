package io.deskboxnt.desktop

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.deskboxnt.R

/**
 * The app's menu over the desktop, as PocketNT's bar: a card whose first page has large tiles in colours of their own, three in a
 * row, and whose second page ("More") is a list. The taskbar's menu button opens it, and so does Android's Back.
 */
class DesktopMenu(private val context: Context, dark: Boolean, private val onShown: (Boolean) -> Unit) {
    private val density = context.resources.displayMetrics.density
    private val ink = if (dark) Color.WHITE else 0xFF1B1B1B.toInt()
    private val faint = if (dark) 0xFFB8B8B8.toInt() else 0xFF5D5D5D.toInt()
    private val paper = if (dark) 0xFF2B2B2B.toInt() else Color.WHITE
    private val line = if (dark) 0xFF3D3D3D.toInt() else 0xFFE0E0E0.toInt()
    private val pressedTint = if (dark) 0x33FFFFFF else 0x22000000

    private val pages = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(8), dp(8), dp(8), dp(8))
    }
    private val front = page()
    private val more = page()
    private val scroll = object : ScrollView(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val width = minOf(dp(340), MeasureSpec.getSize(widthMeasureSpec))
            super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), heightMeasureSpec)
        }
    }

    /** The card: to be added over the desktop. */
    val view = FrameLayout(context)

    val isShown: Boolean get() = view.visibility == View.VISIBLE

    init {
        scroll.addView(pages)
        scroll.isVerticalScrollBarEnabled = false
        view.addView(scroll, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        view.background = GradientDrawable().apply {
            setColor(paper)
            setStroke(dp(1), line)
            cornerRadius = dp(14).toFloat()
        }
        view.clipToOutline = true
        view.elevation = dp(8).toFloat()
        view.isClickable = true  // a touch on the card does not reach Windows
        val close = text("\u00D7", 23f, ink).apply {
            gravity = Gravity.CENTER
            includeFontPadding = false
            contentDescription = context.getString(R.string.menu_close)
            setOnClickListener { show(false) }
            val radius = dp(14).toFloat()
            background = InsetDrawable(
                GradientDrawable().apply {
                    setColor((ink and 0xFFFFFF) or 0x16000000)
                    cornerRadii = floatArrayOf(0f, 0f, radius, radius, 0f, 0f, radius, radius)
                },
                0, dp(1), dp(1), 0,
            )
        }
        view.addView(close, FrameLayout.LayoutParams(dp(34), dp(34), Gravity.TOP or Gravity.END))
        view.visibility = View.GONE
        val back = line(context.getString(R.string.menu_more), R.drawable.ic_menu_back) { showMore(false) }
        back.setTypeface(back.typeface, Typeface.BOLD)
        back.contentDescription = context.getString(R.string.menu_back)
        more.addView(back)
        more.addView(rule())
    }

    fun show(on: Boolean) {
        if (on) showMore(false)
        if (on == isShown) return
        view.visibility = if (on) View.VISIBLE else View.GONE
        onShown(on)
    }

    /** After the tiles: a line to the second page. */
    fun finishFront() {
        front.addView(rule())
        front.addView(line(context.getString(R.string.menu_more), R.drawable.ic_menu_more) { showMore(true) })
    }

    private fun showMore(on: Boolean) {
        front.visibility = if (on) View.GONE else View.VISIBLE
        more.visibility = if (on) View.VISIBLE else View.GONE
        scroll.scrollTo(0, 0)
    }

    /** On the first page: a large icon in a colour of its own, as on a phone's home screen. The menu closes first. */
    fun tile(label: String, icon: Int, color: Int, action: () -> Unit): TextView {
        val square = GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(12).toFloat()
        }
        val symbol = drawable(icon).apply { setTint(Color.WHITE) }
        val picture = LayerDrawable(arrayOf(square, symbol)).apply {
            setLayerInset(1, dp(11), dp(11), dp(11), dp(11))
            setBounds(0, 0, dp(48), dp(48))
        }
        val tile = pressed(text(label, 13f, ink)) {
            show(false)
            action()
        }
        tile.setCompoundDrawables(null, picture, null, null)
        tile.compoundDrawablePadding = dp(7)
        tile.setPadding(dp(4), dp(10), dp(4), dp(8))
        tile.gravity = Gravity.CENTER_HORIZONTAL
        tile.maxLines = 2
        val last = if (front.childCount == 0) null else front.getChildAt(front.childCount - 1) as? LinearLayout
        val row = if (last == null || last.childCount == 3 || last.tag != ROW) {
            LinearLayout(context).apply {
                tag = ROW
                weightSum = 3f
                isBaselineAligned = false
                front.addView(this, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            }
        } else {
            last
        }
        row.addView(tile, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        return tile
    }

    /** On the second page. The menu closes first. */
    fun item(label: String, icon: Int, action: () -> Unit): TextView {
        val item = line(label, icon) {
            show(false)
            action()
        }
        more.addView(item)
        return item
    }

    /** A line of small text under a heading on the second page. */
    fun note(text: String): TextView {
        val note = text(text, 12f, faint).apply { setPadding(dp(46), 0, dp(12), dp(6)) }
        more.addView(note)
        return note
    }

    fun twoLines(title: String, detail: String): CharSequence {
        val all = android.text.SpannableString("$title\n$detail")
        all.setSpan(android.text.style.RelativeSizeSpan(0.82f), title.length + 1, all.length, 0)
        all.setSpan(android.text.style.ForegroundColorSpan(faint), title.length + 1, all.length, 0)
        return all
    }

    private fun line(label: String, icon: Int, action: () -> Unit): TextView {
        val item = pressed(text(label, 14f, ink), action)
        val symbol = drawable(icon).apply {
            setTint(ink)
            setBounds(0, 0, dp(20), dp(20))
        }
        item.setCompoundDrawablesRelative(symbol, null, null, null)
        item.compoundDrawablePadding = dp(14)
        item.setPadding(dp(12), dp(6), dp(12), dp(6))
        item.gravity = Gravity.CENTER_VERTICAL
        item.minHeight = dp(46)
        item.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        return item
    }

    private fun page(): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        pages.addView(this, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    private fun rule(): View = View(context).apply {
        setBackgroundColor(line)
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply {
            setMargins(dp(4), dp(6), dp(4), dp(6))
        }
    }

    private fun pressed(view: TextView, action: () -> Unit): TextView {
        val shape = GradientDrawable().apply {
            setColor(Color.WHITE)
            cornerRadius = dp(8).toFloat()
        }
        view.background = RippleDrawable(ColorStateList.valueOf(pressedTint), null, shape)
        view.setOnClickListener { action() }
        view.isFocusable = false
        return view
    }

    private fun text(value: String, sp: Float, color: Int) = TextView(context).apply {
        text = value
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        setTextColor(color)
    }

    private fun drawable(id: Int): Drawable = requireNotNull(context.getDrawable(id)).mutate()

    private fun dp(value: Int): Int = (value * density).toInt()

    private companion object {
        const val ROW = "tiles"
    }
}
