package io.deskboxnt.desktop

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.system.OsConstants
import android.util.Log
import androidx.core.content.ContextCompat
import io.deskboxnt.phase3.Phase3RunFence
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

enum class DesktopStatus { IDLE, PREPARING, STARTING, RUNNING, STOPPING, ENDED, FAILED }

data class DesktopState(
    val status: DesktopStatus = DesktopStatus.IDLE,
    val message: String = "",
    val shellReady: Boolean = false,
    /** Which launch this state belongs to; a new launch has a larger one. */
    val epoch: Long = 0,
    /** Windows' processes are paused (Sleep). */
    val asleep: Boolean = false,
)

/** How the session draws Direct3D: with the phone's GPU, or on the CPU (WARP). */
data class DesktopGraphics(
    val gpu: Boolean,
    val old: Boolean = false,
    /** The GPU's name, or why it is not used. */
    val description: String = "",
)

/**
 * The one Windows session of the app. It outlives the activity that shows it, while DesktopService keeps the app in the
 * foreground so Android does not freeze the NT core's processes.
 *
 * Every launch has an epoch. Launch and teardown run one at a time on [serial], and each step re-checks the epoch, so a shut
 * down during preparation, a start during a shut down, or a late callback from an old session cannot act on a newer one.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DesktopSession(
    private val context: Context,
    private val activeRoot: () -> File?,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val serial = Dispatchers.IO.limitedParallelism(1)
    private val lock = Any()
    private val process = SessionProcess(context)
    private val mutableState = MutableStateFlow(DesktopState())
    val state: StateFlow<DesktopState> = mutableState.asStateFlow()

    @Volatile var link: SessionLink? = null
        private set

    @Volatile private var viewer: DesktopSessionViewer? = null

    /** A program needs the screen to stay on, as for a video ("y" lines). */
    @Volatile var programWantsAwake = false
        private set

    /** Where the taskbar's button for the menu is, in thousandths of the desktop's width; 0 while it cannot be reached. */
    @Volatile var menuButton = 0
        private set

    // Guarded by lock.
    private var epoch = 0L
    private var configuration: DesktopDisplayConfiguration? = null
    private var graphicsWanted = DesktopGraphics(gpu = false)
    private var pendingStart = false
    private var endedByWindows = false
    private var restartRequested = false

    /** Whether a session owns the generation: the Phase 3 test and a second launch must wait. */
    fun isActive(): Boolean = state.value.status in ACTIVE

    fun attach(viewer: DesktopSessionViewer) {
        this.viewer = viewer
    }

    fun detach(viewer: DesktopSessionViewer) {
        if (this.viewer === viewer) this.viewer = null
    }

    /** What the running session draws with; null while none runs. */
    @Volatile var graphics: DesktopGraphics? = null
        private set

    /** Starts Windows with a desktop of this size, or gives the running session the new size. Call on the main thread. */
    fun start(display: DesktopDisplayConfiguration, drawing: DesktopGraphics = graphicsWanted) {
        val token: Long
        synchronized(lock) {
            configuration = display
            graphicsWanted = drawing
            when (state.value.status) {
                DesktopStatus.PREPARING, DesktopStatus.STARTING, DesktopStatus.RUNNING -> {
                    link?.size(display.width, display.height, display.dpi)
                    return
                }
                DesktopStatus.STOPPING -> {
                    pendingStart = true
                    return
                }
                else -> Unit
            }
            token = ++epoch
            endedByWindows = false
            restartRequested = false
            menuButton = 0
            programWantsAwake = false
            cancelSleep()
            set(token, DesktopStatus.PREPARING, "Preparing Windows for the desktop…")
        }
        // From the user's tap, while the app is in the foreground: Android allows the foreground service now, not later.
        ContextCompat.startForegroundService(context, Intent(context, DesktopService::class.java))
        scope.launch(serial) { launch(token) }
    }

    fun resize(display: DesktopDisplayConfiguration) {
        synchronized(lock) { configuration = display }
        link?.size(display.width, display.height, display.dpi)
    }

    /** Nobody sees the desktop: the host stops composing it. */
    fun hide() {
        link?.size(0, 0, 0)
    }

    /** Ends Windows' processes at once: unsaved work is lost. The notification's Shut down, and Force stop; [restart] starts it again. */
    fun stop(restart: Boolean = false) {
        val token: Long
        synchronized(lock) {
            if (state.value.status !in RUNNING_OR_STARTING) return
            token = epoch
            pendingStart = false
            restartRequested = restart
            set(token, DesktopStatus.STOPPING, if (restart) "Restarting Windows…" else "Shutting Windows down…")
        }
        cancelSleep()
        scope.launch(serial) { finish(token, DesktopStatus.ENDED, "Windows was shut down.") }
    }

    /** What the next start of Windows draws with; the running session keeps what it has. */
    fun nextGraphics(drawing: DesktopGraphics) {
        synchronized(lock) { graphicsWanted = drawing }
    }

    /**
     * Shuts Windows down as Start's Shut down does: programs are asked first, and one with unsaved work may say no and ask its
     * user. Without a shell to ask, Windows is ended at once.
     */
    fun shutDown() {
        val shell = synchronized(lock) { link.takeIf { state.value.status == DesktopStatus.RUNNING && state.value.shellReady } }
        cancelSleep()
        if (shell == null) stop() else shell.start("pntshell.exe\tend")
    }

    /**
     * Ends Windows and starts it again, asking programs first unless [force]. Windows says "x 1" once it agreed (onEnded): a
     * program that keeps it from ending leaves nothing behind that would make a later stop a restart.
     */
    fun restart(force: Boolean) {
        val shell = synchronized(lock) {
            if (state.value.status !in RUNNING_OR_STARTING) return
            link.takeIf { !force && state.value.status == DesktopStatus.RUNNING && state.value.shellReady }
        }
        cancelSleep()
        if (shell == null) stop(restart = true) else shell.start("pntshell.exe\trestart")
    }

    private fun isCurrent(token: Long): Boolean = synchronized(lock) {
        epoch == token && state.value.status in RUNNING_OR_STARTING
    }

    private fun launch(token: Long) {
        try {
            check(!Phase3RunFence.isBusy()) { "The Phase 3 console test is still running." }
            val root = activeRoot() ?: error("No prepared Windows generation is active.")
            // What an app process that Android killed left running is ended before the root is touched.
            process.killStrays()
            val report = SessionRootPreparer(context).prepare(root) { !isCurrent(token) }
            Log.i(TAG, "session root: $report")

            val (display, drawing) = synchronized(lock) {
                if (!isCurrent(token)) return
                set(token, DesktopStatus.STARTING, "Starting Windows…")
                (configuration ?: error("The desktop has no size.")) to graphicsWanted
            }
            val socket = process.start(
                SessionProcess.Launch(
                    root = root,
                    width = display.width,
                    height = display.height,
                    dpi = display.dpi,
                    refreshHertz = display.refreshHertz,
                    gpu = drawing.gpu,
                    gpuOld = drawing.old,
                    version = versionName(),
                ),
            )
            graphics = drawing
            val opened = synchronized(lock) {
                if (!isCurrent(token)) return@synchronized null
                val size = configuration ?: display
                SessionLink(socket, size.width, size.height, size.dpi, LinkListener(token)).also { link = it }
            }
            if (opened == null) {
                tearDown()
                return
            }
            // The host runs no program of its own: the desktop, Start and the taskbar are pntshell.exe.
            opened.start(SHELL)
            scope.launch { watch(token) }
        } catch (error: Exception) {
            Log.w(TAG, "session start", error)
            tearDown()
            synchronized(lock) {
                if (epoch == token && state.value.status != DesktopStatus.STOPPING) {
                    set(token, DesktopStatus.FAILED, error.message ?: error.javaClass.simpleName)
                }
            }
        }
    }

    /** Waits for the host to end, on its own thread: the serial one must stay free for a shut down. */
    private fun watch(token: Long) {
        while (true) {
            if (synchronized(lock) { epoch != token }) return
            val code = process.awaitExit(WATCH_MILLIS) ?: continue
            val (status, message) = synchronized(lock) {
                when {
                    state.value.status == DesktopStatus.STOPPING || endedByWindows || code == 0 ->
                        DesktopStatus.ENDED to "Windows was shut down."
                    else -> DesktopStatus.FAILED to why(code)
                }
            }
            scope.launch(serial) { finish(token, status, message) }
            return
        }
    }

    /**
     * Ends the session of this epoch and reports how, or starts the next one at once if one was asked for meanwhile (a restart,
     * or a start during the shut down). Then the state stays active, so the foreground service and the desktop stay.
     */
    private fun finish(token: Long, status: DesktopStatus, message: String) {
        if (synchronized(lock) { epoch != token || state.value.status !in ACTIVE }) return
        tearDown()
        val next = synchronized(lock) {
            if (epoch != token || state.value.status !in ACTIVE) return
            val again = (pendingStart || (restartRequested && status == DesktopStatus.ENDED)) && configuration != null
            pendingStart = false
            restartRequested = false
            if (!again) {
                set(token, status, message)
                return@synchronized null
            }
            val next = ++epoch
            endedByWindows = false
            menuButton = 0
            programWantsAwake = false
            set(next, DesktopStatus.PREPARING, "Starting Windows again…")
            next
        }
        if (next != null) launch(next)  // already on the serial dispatcher
    }

    private fun why(code: Int): String = when (code) {
        128 + OsConstants.SIGKILL ->
            "Android stopped the Windows processes. This happens when memory runs low, or when Windows starts more " +
                "background processes than Android allows an app (the phantom-process limit)."
        128 + OsConstants.SIGSYS -> "Windows tried an operation Android forbids to apps (exit $code)."
        in 129..192 -> "The NT core crashed with signal ${code - 128}. See diagnostics/session.log."
        else -> "The NT core ended with exit code $code. See diagnostics/session.log."
    }

    private fun tearDown() {
        cancelSleep()
        link?.close()
        link = null
        process.stop()
        graphics = null
    }

    private fun versionName(): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
    }.getOrDefault("")

    // ---- Sleep: Windows' processes pause while nobody looks, as PocketNT's SessionSleep does ----

    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val sleepLater = Runnable { setAsleep(true) }

    /** Nobody sees the desktop any more: pauses Windows after [delayMillis], 0 for never. Main thread. */
    fun leftDesktop(delayMillis: Long) {
        main.removeCallbacks(sleepLater)
        if (delayMillis > 0 && state.value.status == DesktopStatus.RUNNING) main.postDelayed(sleepLater, delayMillis)
    }

    /** The desktop is seen again: Windows goes on where it was. Main thread. */
    fun backOnDesktop() {
        cancelSleep()
    }

    /** Pauses Windows at once; the desktop is to be left first. Main thread. */
    fun sleepNow() {
        main.removeCallbacks(sleepLater)
        setAsleep(true)
    }

    private fun cancelSleep() {
        main.removeCallbacks(sleepLater)
        if (state.value.asleep) setAsleep(false)
    }

    private fun setAsleep(on: Boolean) {
        synchronized(lock) {
            val now = state.value
            if (now.asleep == on) return
            if (on && now.status != DesktopStatus.RUNNING) return
            if (!process.setFrozen(on) && on) return
            mutableState.value = now.copy(asleep = on)
        }
        Log.i(TAG, if (on) "Windows sleeping" else "Windows resumed")
    }

    /** Call with [lock] held. */
    private fun set(token: Long, status: DesktopStatus, message: String, shellReady: Boolean = false) {
        mutableState.value = DesktopState(status, message, shellReady, token, asleep = false)
    }

    private inner class LinkListener(private val token: Long) : SessionLink.Listener {
        override fun onFrame(frame: Bitmap) {
            viewer?.onFrame()
        }

        override fun onTouchKind(drags: Boolean, x: Int, y: Int) {
            viewer?.onTouchKind(drags, x, y)
        }

        override fun onCursor(x: Int, y: Int, buttons: Int) {
            viewer?.onCursor(x, y, buttons)
        }

        override fun onCaret(caret: Rect, window: Rect) {
            viewer?.onCaret(caret, window)
        }

        override fun onRecording() {
            viewer?.onRecording()
        }

        override fun onStayAwake(on: Boolean) {
            programWantsAwake = on
            viewer?.onStayAwake(on)
        }

        override fun onShellReady() {
            synchronized(lock) {
                if (isCurrent(token)) set(token, DesktopStatus.RUNNING, "Windows is running.", shellReady = true)
            }
        }

        override fun onEnded(restart: Boolean) {
            // The host exits next; watch() reports it as a shut down, not a failure.
            synchronized(lock) {
                if (epoch != token) return
                endedByWindows = true
                restartRequested = restart
            }
        }

        override fun onLost() {
            scope.launch {
                val code = process.awaitExit(LOST_WAIT_MILLIS)
                val (status, message) = synchronized(lock) {
                    when {
                        state.value.status == DesktopStatus.STOPPING || endedByWindows -> DesktopStatus.ENDED to "Windows was shut down."
                        code != null -> DesktopStatus.FAILED to why(code)
                        else -> DesktopStatus.FAILED to "The connection to the Windows session was lost."
                    }
                }
                scope.launch(serial) { finish(token, status, message) }
            }
        }

        override fun onHandOver(verb: String, what: String) {
            if (verb == "taskbar") menuButton = what.trim().toIntOrNull()?.coerceIn(0, 1000) ?: 0
            viewer?.onHandOver(verb, what)
        }
    }

    companion object {
        private const val TAG = "DeskBoxNT"
        private const val WATCH_MILLIS = 1_000L
        private const val LOST_WAIT_MILLIS = 1_000L
        private const val SHELL = "pntshell.exe\tedge\t0\tdark"
        private val RUNNING_OR_STARTING = setOf(DesktopStatus.PREPARING, DesktopStatus.STARTING, DesktopStatus.RUNNING)
        private val ACTIVE = RUNNING_OR_STARTING + DesktopStatus.STOPPING
    }
}

/** What shows the desktop: the activity, while it is there. Called on the link's thread. */
interface DesktopSessionViewer {
    fun onFrame()
    fun onTouchKind(drags: Boolean, x: Int, y: Int) {}
    fun onCursor(x: Int, y: Int, buttons: Int) {}
    fun onCaret(caret: Rect, window: Rect) {}
    fun onRecording() {}
    fun onStayAwake(on: Boolean) {}
    fun onHandOver(verb: String, what: String) {}
}
