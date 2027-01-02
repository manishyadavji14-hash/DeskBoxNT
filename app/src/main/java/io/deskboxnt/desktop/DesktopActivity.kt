package io.deskboxnt.desktop

import android.Manifest
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import io.deskboxnt.DeskBoxApplication
import io.deskboxnt.MainActivity
import io.deskboxnt.R
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Full-screen host for the Windows desktop, with PocketNT's way of reaching the app: the taskbar's ≡ button, or Android's Back,
 * opens a menu over the desktop, and nothing else of the app covers Windows. Leaving keeps Windows running; Shut down ends it.
 */
class DesktopActivity : ComponentActivity(), DesktopSessionViewer {
    private val session by lazy { (application as DeskBoxApplication).graph.desktop }
    private val prefs by lazy { getSharedPreferences(PREFS, MODE_PRIVATE) }
    private lateinit var root: FrameLayout
    private lateinit var desktop: DesktopView
    private lateinit var status: TextView
    private lateinit var menu: DesktopMenu
    private lateinit var handle: ImageView
    private lateinit var keyRow: DesktopKeyRow
    private var hint: View? = null
    private var hinted = false  // once for each time the desktop is opened
    private var shownEpoch = -1L
    private var imeHeight = 0
    private var keysWanted = false  // the row of PC keys without Android's keyboard
    private var drawing: DesktopGraphics? = null  // decided once the GPU has answered
    private var sleepRequested = false
    private var visible = false  // between onStart and onStop: Android lets the foreground service start then
    private var awakeTile: TextView? = null
    private var mouseTile: TextView? = null
    private var keysTile: TextView? = null
    private var graphicsItem: TextView? = null
    private var dark = false

    private val pickProgram = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(::copyProgram) }
    private val askMicrophone = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) Toast.makeText(this, R.string.microphone_denied, Toast.LENGTH_LONG).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        volumeControlStream = AudioManager.STREAM_MUSIC
        requestedOrientation = orientationFor(prefs.getString(KEY_ORIENTATION, ORIENTATION_LANDSCAPE))
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.attributes = window.attributes.apply {
            // Beside the camera too; Android would leave a black bar there in landscape.
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            preferredDisplayModeId = fastestMode()?.modeId ?: 0
        }
        hideBars()

        desktop = DesktopView(this)
        desktop.setMouseMode(prefs.getBoolean(KEY_MOUSE, false))
        status = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 16f
            gravity = Gravity.CENTER
            setPadding(dp(32), dp(32), dp(32), dp(32))
        }
        keyRow = DesktopKeyRow(this, desktop, dark).apply { visibility = View.GONE }
        desktop.onLatched = { keyRow.showLatched() }
        desktop.onTouched = {
            if (menu.isShown) {
                menu.show(false)
                true
            } else {
                hideHint()
                false
            }
        }
        menu = DesktopMenu(this, dark) { shown -> onMenuShown(shown) }
        fillMenu()
        handle = ImageView(this).apply {
            setImageResource(R.drawable.ic_menu_handle)
            setColorFilter(if (dark) Color.WHITE else 0xFF1B1B1B.toInt())
            contentDescription = getString(R.string.menu_handle)
            setPadding(dp(4), dp(14), dp(8), dp(14))
            background = GradientDrawable().apply {
                setColor(if (dark) 0xE62B2B2B.toInt() else 0xE6FFFFFF.toInt())
                val r = dp(10).toFloat()
                cornerRadii = floatArrayOf(0f, 0f, r, r, r, r, 0f, 0f)
            }
            setOnClickListener { menu.show(!menu.isShown) }
            visibility = View.GONE
        }
        root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(desktop, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(status, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
            addView(keyRow, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(KEY_ROW_DP), Gravity.BOTTOM))
            addView(handle, FrameLayout.LayoutParams(dp(30), dp(56), Gravity.START or Gravity.CENTER_VERTICAL))
            addView(
                menu.view,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.START or Gravity.CENTER_VERTICAL)
                    .apply { setMargins(dp(24), dp(8), dp(8), dp(8)) },
            )
        }
        setContentView(root)
        // Drawing the handle out from the edge is not Android's gesture to go back.
        handle.addOnLayoutChangeListener { v, l, t, r, b, _, _, _, _ ->
            v.systemGestureExclusionRects = listOf(Rect(0, 0, r - l, b - t))
        }

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            if (ime == 0 && imeHeight > 0) desktop.keyboardGone()
            imeHeight = ime
            placeKeyRow()
            val cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            menu.view.translationX = cutout.left.toFloat()
            handle.translationX = cutout.left.toFloat()
            insets
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    menu.isShown -> menu.show(false)
                    desktop.keyboardWanted -> desktop.showKeyboard(false)
                    else -> menu.show(true)
                }
            }
        })

        desktop.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            // A new size is for the running session; after a failure only the user starts Windows again.
            if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) {
                showDesktop(start = session.state.value.status != DesktopStatus.FAILED)
            }
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                session.state.collect { render(it) }
            }
        }

        // The GPU decides the DPI, so Windows starts once it has answered. A running session keeps what it started with.
        val running = session.graphics
        if (running != null && session.isActive()) {
            drawing = running
        } else {
            status.setText(R.string.graphics_checking)
            GpuProbe.ask(this) { answer ->
                drawing = graphicsFor(answer)
                showDesktop()
            }
        }
    }

    private fun graphicsFor(answer: GpuProbe.Answer): DesktopGraphics {
        val wanted = GpuProbe.wanted(this)
        return when {
            answer.fits && wanted -> DesktopGraphics(gpu = true, old = answer.old, description = answer.name ?: "GPU")
            answer.fits -> DesktopGraphics(gpu = false, description = getString(R.string.graphics_off_by_user))
            else -> DesktopGraphics(gpu = false, description = answer.problem ?: "?")
        }
    }

    override fun onStart() {
        super.onStart()
        visible = true
        session.attach(this)
        session.backOnDesktop()
        desktop.link = session.link
        if (desktop.width > 0) showDesktop()
        matchAwake()
        matchHandle()
    }

    override fun onStop() {
        visible = false
        session.detach(this)
        session.hide()
        if (sleepRequested) {
            sleepRequested = false
            session.sleepNow()
        } else {
            session.leftDesktop(prefs.getInt(KEY_SLEEP_SECONDS, 0) * 1000L)
        }
        super.onStop()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        hideBars()  // Android may have shown them again meanwhile
        session.link?.focus()
    }

    private fun hideBars() {
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private fun showDesktop(start: Boolean = true) {
        val graphics = session.graphics?.takeIf { session.isActive() } ?: drawing ?: return
        val width = desktop.width
        val height = desktop.height
        if (width <= 0 || height <= 0) return
        val configuration = DesktopDisplayPolicy.resolve(
            viewWidth = width,
            viewHeight = height,
            density = resources.displayMetrics.density,
            gpu = graphics.gpu,
            choices = choices(),
            refreshHertz = fastestMode()?.refreshRate?.let { kotlin.math.round(it).toInt() } ?: 60,
            desk = resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_DESK,
        )
        desktop.desktopWidth = configuration.width
        desktop.desktopHeight = configuration.height
        desktop.desktopDpi = configuration.dpi
        when {
            session.isActive() -> session.resize(configuration)
            // Android lets the foreground service start only while the desktop is in front.
            start && visible -> session.start(configuration, graphics)
            else -> return
        }
        desktop.link = session.link
        desktop.requestFocus()
    }

    private fun choices() = DisplayChoices(
        resolutionPercent = prefs.getInt(KEY_RESOLUTION, 100),
        textPercent = prefs.getInt(KEY_TEXT, 0),
    )

    private fun fastestMode(): android.view.Display.Mode? {
        val screen = display ?: return null
        val now = screen.mode
        return screen.supportedModes
            .filter { it.physicalWidth == now.physicalWidth && it.physicalHeight == now.physicalHeight }
            .maxByOrNull { it.refreshRate }
    }

    private fun render(state: DesktopState) {
        desktop.link = session.link
        val showing = state.status == DesktopStatus.RUNNING && session.link?.frame != null
        setStatusShown(!showing || state.asleep)
        status.text = when {
            state.asleep -> getString(R.string.sleeping)
            state.status == DesktopStatus.IDLE -> if (drawing == null) getString(R.string.graphics_checking) else getString(R.string.status_starting)
            state.status == DesktopStatus.RUNNING -> if (session.link?.frame == null) getString(R.string.status_waiting) else ""
            else -> state.message
        }
        // A new launch while the desktop is seen (a restart) gets the size and DPI of what it will draw with.
        if (state.status == DesktopStatus.PREPARING && state.epoch != shownEpoch && shownEpoch >= 0) showDesktop(start = false)
        if (state.status in LIVE) shownEpoch = state.epoch
        if (state.shellReady) showHint()
        matchHandle()
        // A stale ENDED from an earlier session must not close a desktop that is about to start a new one.
        if (state.status == DesktopStatus.ENDED && state.epoch == shownEpoch) finish()
    }

    // ---- What the session says, on the link's thread ----

    override fun onFrame() {
        desktop.onFrame()  // from any thread; the main thread only when the status line has to go
        if (!statusShown) return
        runOnUiThread {
            if (desktop.link !== session.link) desktop.link = session.link
            if (session.state.value.status == DesktopStatus.RUNNING && !session.state.value.asleep) setStatusShown(false)
        }
    }

    @Volatile private var statusShown = true

    private fun setStatusShown(shown: Boolean) {
        statusShown = shown
        status.visibility = if (shown) View.VISIBLE else View.GONE
    }

    override fun onTouchKind(drags: Boolean, x: Int, y: Int) {
        desktop.post { desktop.setTouchKind(drags, x, y) }
    }

    override fun onCursor(x: Int, y: Int, buttons: Int) {
        desktop.post { desktop.setCursor(x, y) }
    }

    override fun onCaret(caret: Rect, window: Rect) {
        desktop.post { desktop.setCaret(caret, window) }
    }

    override fun onRecording() {
        runOnUiThread {
            if (!isDestroyed && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                askMicrophone.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }

    override fun onStayAwake(on: Boolean) {
        runOnUiThread { matchAwake() }
    }

    override fun onHandOver(verb: String, what: String) {
        runOnUiThread {
            if (isDestroyed) return@runOnUiThread
            when (verb) {
                "menu" -> menu.show(!menu.isShown)
                "taskbar" -> {
                    matchHandle()
                    if (session.state.value.shellReady) showHint()
                }
                "x86" -> message(R.string.x86_title, getString(R.string.x86_about, what.substringAfterLast('\\')))
                "missing" -> {
                    val tab = what.indexOf('\t')
                    if (tab > 0) message(R.string.missing_title, getString(R.string.missing_about, what.substring(tab + 1), what.substring(0, tab)))
                }
                "open", "share" -> open(verb, what)
                else -> Unit
            }
        }
    }

    private fun open(verb: String, what: String) {
        if (!(what.startsWith("https://") || what.startsWith("http://") || what.startsWith("mailto:"))) {
            Toast.makeText(this, R.string.open_files_unsupported, Toast.LENGTH_LONG).show()
            return
        }
        try {
            val intent = if (verb == "share") {
                Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, what), null)
            } else {
                Intent(Intent.ACTION_VIEW, Uri.parse(what))
            }
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, getString(R.string.open_failed, what), Toast.LENGTH_LONG).show()
        }
    }

    // ---- The menu ----

    private fun fillMenu() {
        menu.tile(getString(R.string.menu_keyboard), R.drawable.ic_menu_keyboard, 0xFF0067C0.toInt()) { desktop.toggleKeyboard() }
        keysTile = menu.tile(getString(R.string.menu_pc_keys), R.drawable.ic_menu_keys, 0xFF186D63.toInt()) {
            keysWanted = !keysWanted
            placeKeyRow()
            matchTiles()
        }
        mouseTile = menu.tile(getString(R.string.menu_mouse), R.drawable.ic_menu_mouse, 0xFF7A4FD0.toInt()) { toggleMouse() }
        menu.tile(getString(R.string.menu_display), R.drawable.ic_menu_display, 0xFFC2410C.toInt()) { showDisplaySettings() }
        menu.tile(getString(R.string.menu_screenshot), R.drawable.ic_menu_screenshot, 0xFFB0306A.toInt()) { takeScreenshot() }
        awakeTile = menu.tile(getString(R.string.menu_awake), R.drawable.ic_menu_awake, 0xFFB7791F.toInt()) {
            val on = !prefs.getBoolean(KEY_AWAKE, true)
            prefs.edit().putBoolean(KEY_AWAKE, on).apply()
            matchAwake()
            Toast.makeText(this, if (on) R.string.awake_on else R.string.awake_off, Toast.LENGTH_LONG).show()
        }
        menu.tile(getString(R.string.menu_programs), R.drawable.ic_menu_programs, 0xFF0F7B4F.toInt()) { showPrograms() }
        menu.tile(getString(R.string.menu_help), R.drawable.ic_menu_help, 0xFF0E7490.toInt()) { message(R.string.help_title, getString(R.string.help_text)) }
        menu.tile(getString(R.string.menu_sleep), R.drawable.ic_menu_sleep, 0xFF4656A1.toInt()) { showSleep() }
        menu.finishFront()

        graphicsItem = menu.item(getString(R.string.menu_graphics), R.drawable.ic_menu_chip) { showGraphics() }
        menu.item(getString(R.string.menu_sound), R.drawable.ic_menu_sound) { showSound() }
        menu.item(getString(R.string.menu_log), R.drawable.ic_menu_log) { showLog() }
        menu.item(getString(R.string.menu_restart), R.drawable.ic_menu_restart) { confirmEnd(restart = true) }
        menu.item(getString(R.string.menu_shut_down), R.drawable.ic_menu_power) { confirmEnd(restart = false) }
        menu.item(getString(R.string.menu_leave), R.drawable.ic_menu_leave) { leave() }
        menu.item(getString(R.string.menu_about), R.drawable.ic_menu_about) {
            message(R.string.about_title, getString(R.string.about_text, versionName()))
        }
        matchTiles()
    }

    private fun onMenuShown(shown: Boolean) {
        if (shown) {
            hideHint()
            prefs.edit().putBoolean(KEY_KNOWS_MENU, true).apply()
            matchTiles()
            desktop.showKeyboard(false)
        }
        matchHandle()
        placeKeyRow()
    }

    private fun matchTiles() {
        mouseTile?.text = checked(R.string.menu_mouse, desktop.mouseMode)
        keysTile?.text = checked(R.string.menu_pc_keys, keysWanted)
        awakeTile?.text = checked(R.string.menu_awake, prefs.getBoolean(KEY_AWAKE, true))
        val graphics = session.graphics ?: drawing
        graphicsItem?.text = menu.twoLines(
            getString(R.string.menu_graphics),
            when {
                graphics == null -> getString(R.string.graphics_checking)
                graphics.gpu -> "GPU: ${graphics.description}"
                else -> "CPU (WARP)"
            },
        )
    }

    private fun checked(label: Int, on: Boolean): String = if (on) getString(R.string.menu_checked, getString(label)) else getString(label)

    /** The handle at the edge opens the menu while the taskbar's button cannot be reached. */
    private fun matchHandle() {
        val reachable = session.menuButton > 0 && session.state.value.status == DesktopStatus.RUNNING
        handle.visibility = if (!reachable && !menu.isShown) View.VISIBLE else View.GONE
        handle.alpha = if (prefs.getBoolean(KEY_KNOWS_MENU, false)) 0.45f else 1f
    }

    /** Says where the menu is, until the user has opened it once. */
    private fun showHint() {
        if (hinted || prefs.getBoolean(KEY_KNOWS_MENU, false) || session.menuButton <= 0) return
        hinted = true
        val bubble = TextView(this).apply {
            text = getString(R.string.menu_hint)
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = GradientDrawable().apply {
                setColor(0xF01565C0.toInt())
                cornerRadius = dp(10).toFloat()
            }
            maxWidth = dp(300)
            setOnClickListener { menu.show(true) }
        }
        val at = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.START or Gravity.BOTTOM)
        at.leftMargin = maxOf(dp(8), desktop.width * session.menuButton / 1000 - dp(24))
        at.bottomMargin = dp(60)
        root.addView(bubble, at)
        hint = bubble
        bubble.postDelayed({ hideHint() }, HINT_MILLIS)
    }

    private fun hideHint() {
        hint?.let { root.removeView(it) }
        hint = null
    }

    // ---- Keyboard ----

    /** Above Android's keyboard while it is there, and at the bottom when the user wants the keys alone. */
    private fun placeKeyRow() {
        val show = !menu.isShown && (imeHeight > 0 || keysWanted)
        val row = dp(KEY_ROW_DP)
        keyRow.visibility = if (show) View.VISIBLE else View.GONE
        keyRow.translationY = -imeHeight.toFloat()
        // Wanted for itself, the row has its own place below the desktop, which Windows then fits above it.
        val margin = if (keysWanted) row else 0
        val at = desktop.layoutParams as FrameLayout.LayoutParams
        if (at.bottomMargin != margin) {
            at.bottomMargin = margin
            desktop.layoutParams = at
        }
        desktop.covered = if (imeHeight > 0) maxOf(0, imeHeight + (if (show) row else 0) - margin) else 0
    }

    private fun toggleMouse() {
        val on = !desktop.mouseMode
        desktop.setMouseMode(on)
        prefs.edit().putBoolean(KEY_MOUSE, on).apply()
        matchTiles()
        Toast.makeText(this, if (on) R.string.mouse_on else R.string.mouse_off, Toast.LENGTH_LONG).show()
    }

    // ---- Keep the screen on: while the desktop is in front, as the user or a program wants ----

    private fun matchAwake() {
        if (prefs.getBoolean(KEY_AWAKE, true) || session.programWantsAwake) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        matchTiles()
    }

    // ---- Display ----

    private fun showDisplaySettings() {
        val body = column()
        body.addView(heading(R.string.display_resolution))
        val resolutions = radioGroup(
            listOf(R.string.display_sharp, R.string.display_balanced, R.string.display_fast),
            DisplayChoices.RESOLUTIONS.indexOf(prefs.getInt(KEY_RESOLUTION, 100)).coerceAtLeast(0),
        )
        body.addView(resolutions)
        body.addView(heading(R.string.display_text))
        val sizes = DisplayChoices.TEXT_SIZES
        val texts = radioGroup(
            sizes.map { if (it == 0) getString(R.string.display_text_auto) else getString(R.string.display_text_percent, it) },
            sizes.indexOf(prefs.getInt(KEY_TEXT, 0)).coerceAtLeast(0),
        )
        body.addView(texts)
        body.addView(heading(R.string.display_screen))
        val orientations = listOf(ORIENTATION_LANDSCAPE, ORIENTATION_PORTRAIT, ORIENTATION_ROTATE)
        val screens = radioGroup(
            listOf(R.string.display_landscape, R.string.display_portrait, R.string.display_rotate),
            orientations.indexOf(prefs.getString(KEY_ORIENTATION, ORIENTATION_LANDSCAPE)).coerceAtLeast(0),
        )
        body.addView(screens)
        if ((session.graphics ?: drawing)?.gpu == false) body.addView(small(getString(R.string.display_software)))
        dialog(R.string.display_title, body)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.ok) { _, _ ->
                val orientation = orientations[selected(screens)]
                prefs.edit()
                    .putInt(KEY_RESOLUTION, DisplayChoices.RESOLUTIONS[selected(resolutions)])
                    .putInt(KEY_TEXT, sizes[selected(texts)])
                    .putString(KEY_ORIENTATION, orientation)
                    .apply()
                requestedOrientation = orientationFor(orientation)
                showDesktop()
            }
            .show()
    }

    private fun orientationFor(name: String?): Int = when (name) {
        ORIENTATION_PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        ORIENTATION_ROTATE -> ActivityInfo.SCREEN_ORIENTATION_FULL_USER
        else -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }

    // ---- Screenshot: the Windows screen, into the phone's pictures ----

    private fun takeScreenshot() {
        val link = session.link
        Thread({
            val result = runCatching {
                val picture = link?.snapshot() ?: return@runCatching null
                save(picture)
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                result.fold(
                    onSuccess = { uri ->
                        if (uri == null) {
                            Toast.makeText(this, R.string.screenshot_nothing, Toast.LENGTH_LONG).show()
                        } else {
                            AlertDialog.Builder(this).setMessage(R.string.screenshot_saved)
                                .setPositiveButton(R.string.ok, null)
                                .setNeutralButton(R.string.share) { _, _ -> share(uri, "image/png") }
                                .show()
                        }
                    },
                    onFailure = { error ->
                        Toast.makeText(this, getString(R.string.screenshot_failed, error.message ?: error.javaClass.simpleName), Toast.LENGTH_LONG).show()
                    },
                )
            }
        }, "deskboxnt-screenshot").start()
    }

    private fun save(picture: Bitmap): Uri {
        val name = "Windows-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date()) + ".png"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/DeskBoxNT")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("the gallery refused a new picture")
        try {
            contentResolver.openOutputStream(uri).use { out ->
                requireNotNull(out) { "the gallery gave no file" }
                check(picture.compress(Bitmap.CompressFormat.PNG, 100, out)) { "the picture could not be written" }
            }
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            contentResolver.update(uri, values, null, null)
        } catch (error: Exception) {
            contentResolver.delete(uri, null, null)
            throw error
        }
        return uri
    }

    private fun share(uri: Uri, type: String) {
        val send = Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { startActivity(Intent.createChooser(send, null)) }
    }

    // ---- Get programs: an installer from the phone, into D:\Downloads, opened in Windows ----

    private fun showPrograms() {
        AlertDialog.Builder(this).setTitle(R.string.programs_title).setMessage(R.string.programs_about)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.programs_choose) { _, _ ->
                runCatching { pickProgram.launch(arrayOf("*/*")) }
            }
            .show()
    }

    private fun copyProgram(uri: Uri) {
        val link = session.link
        if (link == null || session.state.value.status != DesktopStatus.RUNNING) {
            Toast.makeText(this, R.string.programs_not_running, Toast.LENGTH_LONG).show()
            return
        }
        val name = ProgramFiles.safeName(displayName(uri))
        val folder = File(filesDir, "shared/Downloads")
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { isIndeterminate = true }
        val box = column().apply { addView(bar) }
        val shown = dialog(0, box).setMessage(getString(R.string.programs_copying, name)).setCancelable(false).show()
        Thread({
            val result = runCatching {
                ProgramFiles.copy(contentResolver, uri, folder, name) { done, all ->
                    runOnUiThread {
                        if (all > 0) {
                            bar.isIndeterminate = false
                            bar.max = 1000
                            bar.progress = (done * 1000 / all).toInt()
                        }
                    }
                }
            }
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                runCatching { shown.dismiss() }
                result.fold(
                    onSuccess = { copied ->
                        Toast.makeText(this, getString(R.string.programs_copied, copied.name), Toast.LENGTH_LONG).show()
                        link.start(ProgramFiles.command("D:\\Downloads\\" + copied.name))
                    },
                    onFailure = { error ->
                        message(R.string.programs_title, getString(R.string.programs_failed, error.message ?: error.javaClass.simpleName))
                    },
                )
            }
        }, "deskboxnt-program-copy").start()
    }

    private fun displayName(uri: Uri): String = runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "program.exe"

    // ---- Sleep ----

    private fun showSleep() {
        val body = column()
        val choices = SLEEP_SECONDS.map { seconds ->
            when {
                seconds == 0 -> getString(R.string.sleep_never)
                seconds < 60 -> resources.getQuantityString(R.plurals.sleep_seconds, seconds, seconds)
                else -> resources.getQuantityString(R.plurals.sleep_minutes, seconds / 60, seconds / 60)
            }
        }
        val group = radioGroup(choices, SLEEP_SECONDS.indexOf(prefs.getInt(KEY_SLEEP_SECONDS, 0)).coerceAtLeast(0))
        body.addView(group)
        body.addView(small(getString(R.string.sleep_about)))
        val apply = { prefs.edit().putInt(KEY_SLEEP_SECONDS, SLEEP_SECONDS[selected(group)]).apply() }
        dialog(R.string.sleep_title, body)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.ok) { _, _ -> apply() }
            .setNeutralButton(R.string.sleep_now) { _, _ ->
                apply()
                if (session.state.value.status == DesktopStatus.RUNNING) {
                    sleepRequested = true
                    moveTaskToBack(true)
                }
            }
            .show()
    }

    // ---- Graphics, sound, log ----

    private fun showGraphics() {
        val graphics = session.graphics ?: drawing
        val body = column()
        val said = when {
            graphics == null -> getString(R.string.graphics_checking)
            graphics.gpu -> getString(R.string.graphics_gpu, graphics.description)
            else -> getString(R.string.graphics_cpu) + "\n" + getString(R.string.graphics_cpu_why, graphics.description)
        }
        body.addView(small(said).apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f) })
        val use = CheckBox(this).apply {
            setText(R.string.graphics_use_gpu)
            isChecked = GpuProbe.wanted(this@DesktopActivity)
        }
        body.addView(use)
        body.addView(small(getString(R.string.graphics_apply)))
        dialog(R.string.graphics_title, body)
            .setNegativeButton(R.string.graphics_later) { _, _ -> chooseGraphics(use.isChecked) }
            .setNeutralButton(R.string.graphics_check_again) { _, _ ->
                GpuProbe.want(this, use.isChecked)
                GpuProbe.reset(this)
                GpuProbe.ask(this) { answer ->
                    if (isDestroyed || isFinishing) return@ask
                    drawing = graphicsFor(answer).also(session::nextGraphics)
                    matchTiles()
                    showGraphics()
                }
            }
            .setPositiveButton(R.string.graphics_restart_now) { _, _ ->
                chooseGraphics(use.isChecked)
                if (session.isActive()) session.restart(force = false) else showDesktop()
            }
            .show()
    }

    /** What the next start of Windows draws with, from the user's choice and the GPU's last answer. */
    private fun chooseGraphics(useGpu: Boolean) {
        GpuProbe.want(this, useGpu)
        val answer = GpuProbe.known() ?: return
        drawing = graphicsFor(answer).also(session::nextGraphics)
        matchTiles()
    }

    private fun showSound() {
        val builder = AlertDialog.Builder(this).setTitle(R.string.menu_sound).setMessage(R.string.sound_about)
            .setPositiveButton(R.string.ok, null)
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            builder.setNeutralButton(R.string.sound_microphone) { _, _ -> askMicrophone.launch(Manifest.permission.RECORD_AUDIO) }
        }
        builder.show()
    }

    private fun showLog() {
        val file = File(filesDir, "diagnostics/session.log")
        val text = runCatching {
            file.inputStream().use { input ->
                val skip = maxOf(0L, file.length() - LOG_TAIL_BYTES)
                input.skip(skip)
                input.readBytes().toString(Charsets.UTF_8)
            }
        }.getOrNull().orEmpty().ifEmpty { getString(R.string.log_empty) }
        val view = TextView(this).apply {
            this.text = text
            typeface = Typeface.MONOSPACE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            setTextIsSelectable(true)
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        val scroll = ScrollView(this).apply { addView(view) }
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        AlertDialog.Builder(this).setTitle(R.string.log_title).setView(scroll)
            .setPositiveButton(R.string.close, null)
            .setNeutralButton(R.string.copy) { _, _ ->
                getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("DeskBoxNT log", text))
            }
            .setNegativeButton(R.string.share) { _, _ ->
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                runCatching { startActivity(Intent.createChooser(send, null)) }
            }
            .show()
    }

    // ---- Restart, shut down, leave ----

    private fun confirmEnd(restart: Boolean) {
        if (!session.isActive()) {
            // Nothing runs, as after a failed start: Restart starts Windows anew, Shut down leaves.
            if (restart) showDesktop() else finish()
            return
        }
        AlertDialog.Builder(this)
            .setMessage(if (restart) R.string.restart_question else R.string.shut_down_question)
            .setNegativeButton(R.string.cancel, null)
            .setNeutralButton(R.string.force_stop) { _, _ -> if (restart) session.restart(force = true) else session.stop() }
            .setPositiveButton(if (restart) R.string.restart else R.string.shut_down) { _, _ ->
                if (restart) session.restart(force = false) else session.shutDown()
            }
            .show()
    }

    /** Windows keeps running; the app's own screen comes to the front. */
    private fun leave() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        moveTaskToBack(true)
    }

    // ---- Small helpers ----

    private fun message(title: Int, text: String) {
        val view = small(text).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextIsSelectable(true)
            setPadding(dp(24), dp(12), dp(24), dp(8))
        }
        AlertDialog.Builder(this).setTitle(title).setView(ScrollView(this).apply { addView(view) })
            .setPositiveButton(R.string.close, null).show()
    }

    private fun dialog(title: Int, body: View): AlertDialog.Builder {
        val builder = AlertDialog.Builder(this).setView(ScrollView(this).apply { addView(body) })
        if (title != 0) builder.setTitle(title)
        return builder
    }

    private fun column() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(24), dp(8), dp(24), dp(8))
    }

    private fun heading(text: Int) = TextView(this).apply {
        setText(text)
        setTypeface(typeface, Typeface.BOLD)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        setPadding(0, dp(12), 0, dp(4))
    }

    private fun small(text: String) = TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setPadding(0, dp(8), 0, dp(4))
    }

    private fun radioGroup(labels: List<Any>, checked: Int): RadioGroup = RadioGroup(this).apply {
        labels.forEachIndexed { index, label ->
            addView(RadioButton(this@DesktopActivity).apply {
                id = View.generateViewId()
                tag = index
                text = if (label is Int) getString(label) else label.toString()
                isChecked = index == checked
            })
        }
    }

    private fun selected(group: RadioGroup): Int =
        (group.findViewById<View>(group.checkedRadioButtonId)?.tag as? Int) ?: 0

    private fun versionName(): String = runCatching {
        packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()
    }.getOrDefault("")

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val PREFS = "desktop"
        private const val KEY_MOUSE = "mouse mode"
        private const val KEY_AWAKE = "keep the screen on"
        private const val KEY_RESOLUTION = "resolution percent"
        private const val KEY_TEXT = "text percent"
        private const val KEY_ORIENTATION = "orientation"
        private const val KEY_SLEEP_SECONDS = "sleep after seconds"
        private const val KEY_KNOWS_MENU = "knows the menu"
        private const val ORIENTATION_LANDSCAPE = "landscape"
        private const val ORIENTATION_PORTRAIT = "portrait"
        private const val ORIENTATION_ROTATE = "rotate"
        private const val KEY_ROW_DP = 40
        private const val HINT_MILLIS = 15_000L
        private const val LOG_TAIL_BYTES = 24 * 1024L
        private val SLEEP_SECONDS = listOf(0, 30, 60, 300, 600, 1800)
        private val LIVE = setOf(DesktopStatus.PREPARING, DesktopStatus.STARTING, DesktopStatus.RUNNING, DesktopStatus.STOPPING)
    }
}
