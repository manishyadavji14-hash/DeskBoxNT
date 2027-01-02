package io.deskboxnt.desktop

import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import io.deskboxnt.DeskBoxApplication
import kotlinx.coroutines.launch

/** Full-screen host for the Windows desktop. Leaving it keeps Windows running; Shut down ends it. */
class DesktopActivity : ComponentActivity(), DesktopSessionViewer {
    private val session by lazy { (application as DeskBoxApplication).graph.desktop }
    private lateinit var desktop: DesktopView
    private lateinit var status: TextView
    private lateinit var bar: LinearLayout
    private var generation = 0
    private var shownEpoch = -1L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        desktop = DesktopView(this)
        status = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 16f
            gravity = Gravity.CENTER
            setPadding(48, 48, 48, 48)
        }
        bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(0xCC102A43.toInt())
            addView(barButton("Keyboard") { toggleKeyboard() })
            addView(barButton("Start") { desktop.press(WindowsKeys.VK_LWIN) })
            addView(barButton("Esc") { desktop.press(WindowsKeys.VK_ESCAPE) })
            addView(barButton("Tab") { desktop.press(WindowsKeys.VK_TAB) })
            addView(barButton("Alt+Tab") { desktop.press(WindowsKeys.VK_MENU, WindowsKeys.VK_TAB) })
            addView(barButton("Leave") { finish() })
            addView(barButton("Shut down") { session.stop() })
        }
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(desktop, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(status, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
            addView(bar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END))
        }
        setContentView(root)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                bar.visibility = if (bar.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            }
        })

        desktop.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) showDesktop()
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                session.state.collect { render(it) }
            }
        }
    }

    private fun barButton(label: String, action: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 12f
        minWidth = 0
        minimumWidth = 0
        setOnClickListener { action() }
    }

    override fun onStart() {
        super.onStart()
        session.attach(this)
        desktop.link = session.link
        if (desktop.width > 0) showDesktop()
    }

    override fun onStop() {
        session.detach(this)
        session.hide()
        super.onStop()
    }

    private fun showDesktop() {
        val width = desktop.width
        val height = desktop.height
        if (width <= 0 || height <= 0) return
        val metrics = resources.displayMetrics
        // The CPU draws everything until the GPU broker exists: fewer, larger pixels at 96 DPI, as PocketNT does then.
        val each = maxOf(1f, metrics.density / DENSITY_PER_WINDOWS_PIXEL)
        val configuration = DesktopDisplayPolicy.resolve(
            SurfaceMetrics(
                width = width,
                height = height,
                densityDpi = metrics.densityDpi,
                refreshRateHertz = display?.refreshRate ?: 60f,
                rotationDegrees = 0,
            ),
            RenderPreferences(renderScale = 1f / each, logicalDpiScale = WINDOWS_DPI / metrics.densityDpi.toFloat()),
            ++generation,
        )
        desktop.desktopWidth = configuration.width
        desktop.desktopHeight = configuration.height
        desktop.desktopDpi = configuration.dpi
        if (session.isActive()) session.resize(configuration) else session.start(configuration)
        desktop.link = session.link
        desktop.requestFocus()
    }

    private fun render(state: DesktopState) {
        desktop.link = session.link
        status.visibility = if (state.status == DesktopStatus.RUNNING && session.link?.frame != null) View.GONE else View.VISIBLE
        status.text = when (state.status) {
            DesktopStatus.IDLE -> "Starting…"
            DesktopStatus.RUNNING -> if (session.link?.frame == null) "Waiting for the desktop…" else ""
            else -> state.message
        }
        if (state.status in LIVE) shownEpoch = state.epoch
        // A stale ENDED from an earlier session must not close a desktop that is about to start a new one.
        if (state.status == DesktopStatus.ENDED && state.epoch == shownEpoch) finish()
    }

    override fun onFrame() {
        runOnUiThread {
            if (desktop.link !== session.link) desktop.link = session.link
            if (status.visibility == View.VISIBLE && session.state.value.status != DesktopStatus.FAILED) {
                status.visibility = View.GONE
            }
            desktop.onFrame()
        }
    }

    override fun onTouchKind(drags: Boolean, x: Int, y: Int) {
        desktop.post { desktop.setTouchKind(drags, x, y) }
    }

    override fun onHandOver(verb: String, what: String) {
        if (verb != "open" || !(what.startsWith("https://") || what.startsWith("http://"))) return
        runOnUiThread {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(what)))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(this, "No app can open $what", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun toggleKeyboard() {
        desktop.requestFocus()
        val controller = WindowInsetsControllerCompat(window, desktop)
        val shown = androidx.core.view.ViewCompat.getRootWindowInsets(desktop)
            ?.isVisible(WindowInsetsCompat.Type.ime()) == true
        if (shown) {
            controller.hide(WindowInsetsCompat.Type.ime())
        } else {
            getSystemService(InputMethodManager::class.java)?.showSoftInput(desktop, InputMethodManager.SHOW_IMPLICIT)
            controller.show(WindowInsetsCompat.Type.ime())
        }
    }

    companion object {
        private const val DENSITY_PER_WINDOWS_PIXEL = 1.4f
        private const val WINDOWS_DPI = 96f
        private val LIVE = setOf(DesktopStatus.PREPARING, DesktopStatus.STARTING, DesktopStatus.RUNNING, DesktopStatus.STOPPING)
    }
}
