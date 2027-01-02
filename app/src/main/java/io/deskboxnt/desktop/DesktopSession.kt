package io.deskboxnt.desktop

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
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

    // Guarded by lock.
    private var epoch = 0L
    private var configuration: DesktopDisplayConfiguration? = null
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

    /** Starts Windows with a desktop of this size, or gives the running session the new size. Call on the main thread. */
    fun start(display: DesktopDisplayConfiguration) {
        val token: Long
        synchronized(lock) {
            configuration = display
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

    fun stop() {
        val token: Long
        synchronized(lock) {
            if (state.value.status !in RUNNING_OR_STARTING) return
            token = epoch
            pendingStart = false
            set(token, DesktopStatus.STOPPING, "Shutting Windows down…")
        }
        scope.launch(serial) { finish(token, DesktopStatus.ENDED, "Windows was shut down.") }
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

            val display = synchronized(lock) {
                if (!isCurrent(token)) return
                set(token, DesktopStatus.STARTING, "Starting Windows…")
                configuration
            } ?: error("The desktop has no size.")
            val socket = process.start(
                SessionProcess.Launch(
                    root = root,
                    width = display.width,
                    height = display.height,
                    dpi = display.dpi,
                    refreshHertz = display.refreshMilliHertz / 1000,
                ),
            )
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

    /** Ends the session of this epoch, reports how, and starts the next one if one was asked for meanwhile. */
    private fun finish(token: Long, status: DesktopStatus, message: String) {
        if (synchronized(lock) { epoch != token || state.value.status !in ACTIVE }) return
        tearDown()
        val next = synchronized(lock) {
            if (epoch != token || state.value.status !in ACTIVE) return
            set(token, status, message)
            val again = pendingStart || (restartRequested && status == DesktopStatus.ENDED)
            pendingStart = false
            restartRequested = false
            configuration.takeIf { again }
        }
        if (next != null) ContextCompat.getMainExecutor(context).execute { start(next) }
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
        link?.close()
        link = null
        process.stop()
    }

    /** Call with [lock] held. */
    private fun set(token: Long, status: DesktopStatus, message: String, shellReady: Boolean = false) {
        mutableState.value = DesktopState(status, message, shellReady, token)
    }

    private inner class LinkListener(private val token: Long) : SessionLink.Listener {
        override fun onFrame(frame: Bitmap) {
            viewer?.onFrame()
        }

        override fun onTouchKind(drags: Boolean, x: Int, y: Int) {
            viewer?.onTouchKind(drags, x, y)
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

/** What shows the desktop: the activity, while it is there. */
interface DesktopSessionViewer {
    fun onFrame()
    fun onTouchKind(drags: Boolean, x: Int, y: Int) {}
    fun onHandOver(verb: String, what: String) {}
}
