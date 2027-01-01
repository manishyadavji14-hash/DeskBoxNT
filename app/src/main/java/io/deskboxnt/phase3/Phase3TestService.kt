package io.deskboxnt.phase3

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.AtomicFile
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import io.deskboxnt.DeskBoxApplication
import io.deskboxnt.MainActivity
import io.deskboxnt.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File

class Phase3TestService : Service() {
    private data class RunToken(
        val lease: Phase3RunFence.Lease,
        var latestStartId: Int,
        var timedOut: Boolean = false,
        var jobStarted: Boolean = false,
        var started: Boolean = false,
    )

    private data class RunOutcome(
        val state: Phase3TestState,
        val result: NtCoreResult? = null,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val graph by lazy { (application as DeskBoxApplication).graph }
    private val runLock = Any()
    private val startLock = Any()
    @Volatile private var latestDeliveredStartId = 0
    private var activeRun: RunToken? = null

    override fun onCreate() {
        super.onCreate()
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Phase 3 NT engine test",
            NotificationManager.IMPORTANCE_LOW,
        ).apply { setShowBadge(false) }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int =
        synchronized(startLock) start@{
            latestDeliveredStartId = maxOf(latestDeliveredStartId, startId)
            if (intent?.action != ACTION_RUN) {
                stopSelf(startId)
                return@start START_NOT_STICKY
            }
            promoteToForeground("Starting genuine Windows ARM64 test")

            val existing = synchronized(runLock) {
                activeRun?.also { it.latestStartId = maxOf(it.latestStartId, startId) }
            }
            if (existing != null) return@start START_NOT_STICKY

            val lease = Phase3RunFence.tryAcquire(applicationContext)
            if (lease == null) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
                return@start START_NOT_STICKY
            }
            val token = RunToken(lease, startId)
            synchronized(runLock) { activeRun = token }

            scope.launch {
                synchronized(runLock) {
                    if (activeRun === token) token.jobStarted = true
                }
                var outcome: RunOutcome? = null
                try {
                    val shouldRun = Phase3RunFence.publishIfCurrent(token.lease) {
                        synchronized(runLock) {
                            if (activeRun !== token || token.timedOut) {
                                false
                            } else {
                                token.started = true
                                graph.phase3.set(
                                    Phase3TestState(
                                        status = Phase3Status.RUNNING,
                                        message = "libntcore.so is loading the bundled ARM64 Windows console test.",
                                    ),
                                )
                                true
                            }
                        }
                    } == true
                    if (shouldRun) outcome = executeRun(token)
                } catch (error: Exception) {
                    outcome = RunOutcome(
                        Phase3TestState(
                            status = Phase3Status.FAILED,
                            message = "Could not start the Phase 3 test: ${error.message ?: error.javaClass.simpleName}",
                        ),
                    )
                } finally {
                    finishRun(token, outcome)
                }
            }
            START_NOT_STICKY
        }

    private fun executeRun(token: RunToken): RunOutcome = try {
        check(!graph.desktop.isActive()) { "Shut the Windows desktop down before running the console test." }
        val generation = graph.states.snapshot().activeGeneration
            ?: error("No active Windows generation is prepared.")
        val result = token.lease.runner.run(
            graph.storage.generation(generation),
            token.lease.id,
        )
        val state = when {
            result.timedOut -> Phase3TestState(
                status = Phase3Status.TIMED_OUT,
                message = "The native test exceeded 120 seconds.",
                output = result.output,
                exitCode = result.exitCode,
                durationMillis = result.durationMillis,
            )
            result.passed -> Phase3TestState(
                status = Phase3Status.PASSED,
                message = "A real Windows ARM64 console executable completed through the user-mode NT kernel.",
                output = result.output,
                exitCode = result.exitCode,
                durationMillis = result.durationMillis,
            )
            else -> Phase3TestState(
                status = Phase3Status.FAILED,
                message = "The Windows ARM64 test did not reach its pass marker. Captured host errors: ${result.hostStderrFile}",
                output = result.output,
                exitCode = result.exitCode,
                durationMillis = result.durationMillis,
            )
        }
        RunOutcome(state, result)
    } catch (error: Exception) {
        RunOutcome(
            Phase3TestState(
                status = Phase3Status.FAILED,
                message = error.message ?: error.javaClass.simpleName,
            ),
        )
    }

    private fun finishRun(token: RunToken, outcome: RunOutcome?) = synchronized(startLock) {
        try {
            if (!token.lease.runner.isQuiescent()) {
                try {
                    Phase3RunFence.updateWhileOwned(token.lease) {
                        val failed = Phase3TestState(
                            status = Phase3Status.FAILED,
                            message = "The native process tree did not terminate; additional runs are fenced while cleanup retries.",
                        )
                        graph.phase3.set(failed)
                        runCatching { notifyFinal(failed) }
                    }
                } finally {
                    Phase3RunFence.deferReleaseUntilQuiescent(token.lease) { termination ->
                        val final = if (termination == Phase3RunFence.Termination.TIMEOUT) {
                            Phase3TestState(
                                status = Phase3Status.TIMED_OUT,
                                message = "The native process tree stopped after the short-service timeout.",
                            )
                        } else {
                            Phase3TestState(
                                status = Phase3Status.FAILED,
                                message = "The native process tree was forced to stop after delayed cleanup.",
                            )
                        }
                        graph.phase3.set(final)
                        runCatching { notifyFinal(final) }
                    }
                }
            } else {
                Phase3RunFence.complete(token.lease) { publishable, termination ->
                    val final = when {
                        termination == Phase3RunFence.Termination.TIMEOUT -> Phase3TestState(
                            status = Phase3Status.TIMED_OUT,
                            message = "Android ended the short Phase 3 test service.",
                        )
                        termination == Phase3RunFence.Termination.INTERRUPTED -> Phase3TestState(
                            status = Phase3Status.FAILED,
                            message = "The Phase 3 service ended before the native test completed.",
                        )
                        publishable && outcome != null -> try {
                            outcome.result?.let(::persistResult)
                            outcome.state
                        } catch (error: Exception) {
                            Phase3TestState(
                                status = Phase3Status.FAILED,
                                message = "Could not persist the Phase 3 result: ${error.message ?: error.javaClass.simpleName}",
                            )
                        }
                        else -> null
                    }
                    if (final != null) {
                        graph.phase3.set(final)
                        runCatching { notifyFinal(final) }
                    }
                }
            }
        } finally {
            val startId = synchronized(runLock) {
                if (activeRun === token) {
                    activeRun = null
                    token.latestStartId
                } else {
                    null
                }
            }
            if (startId != null) {
                stopForeground(STOP_FOREGROUND_DETACH)
                stopSelfResult(startId)
            }
        }
    }

    override fun onTimeout(startId: Int) {
        handleTimeout(startId)
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        handleTimeout(startId)
    }

    private fun handleTimeout(startId: Int) {
        var releaseWithoutWorker = false
        val token = synchronized(runLock) {
            val current = activeRun ?: return
            current.latestStartId = maxOf(current.latestStartId, startId)
            current.timedOut = true
            if (!current.jobStarted) {
                activeRun = null
                releaseWithoutWorker = true
            }
            current
        }
        val timeoutAccepted = Phase3RunFence.invalidate(
            token.lease,
            Phase3RunFence.Termination.TIMEOUT,
        )
        if (!timeoutAccepted) {
            stopForeground(STOP_FOREGROUND_DETACH)
            stopSelfResult(token.latestStartId)
            return
        }
        val stopping = if (token.started) {
            Phase3TestState(
                status = Phase3Status.STOPPING,
                message = "Android ended the short-service allowance; waiting for the native child to stop.",
            )
        } else {
            Phase3TestState(
                status = Phase3Status.TIMED_OUT,
                message = "Android ended the short-service allowance before the native child started.",
            )
        }
        if (releaseWithoutWorker) {
            Thread({
                Phase3RunFence.complete(token.lease) { _, _ ->
                    graph.phase3.set(stopping)
                    runCatching { notifyFinal(stopping) }
                }
            }, "DeskBoxNT-phase3-timeout").apply {
                isDaemon = true
                start()
            }
        } else {
            scope.launch {
                Phase3RunFence.updateWhileOwned(token.lease) {
                    graph.phase3.set(stopping)
                    runCatching { notifyFinal(stopping) }
                }
            }
        }
        stopForeground(STOP_FOREGROUND_DETACH)
        stopSelfResult(token.latestStartId)
    }

    override fun onDestroy() {
        var releaseWithoutWorker = false
        val token = synchronized(runLock) {
            activeRun?.also {
                if (!it.jobStarted) {
                    activeRun = null
                    releaseWithoutWorker = true
                }
            }
        }
        if (token != null) {
            Phase3RunFence.invalidate(
                token.lease,
                if (token.timedOut) {
                    Phase3RunFence.Termination.TIMEOUT
                } else {
                    Phase3RunFence.Termination.INTERRUPTED
                },
            )
            if (releaseWithoutWorker) {
                Thread({
                    Phase3RunFence.complete(token.lease) { _, termination ->
                        val final = if (termination == Phase3RunFence.Termination.TIMEOUT) {
                            Phase3TestState(
                                status = Phase3Status.TIMED_OUT,
                                message = "Android ended the short Phase 3 test service before launch.",
                            )
                        } else {
                            Phase3TestState(
                                status = Phase3Status.FAILED,
                                message = "The Phase 3 service ended before the native test started.",
                            )
                        }
                        graph.phase3.set(final)
                        runCatching { notifyFinal(final) }
                    }
                }, "DeskBoxNT-phase3-state").apply {
                    isDaemon = true
                    start()
                }
            }
        }
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun promoteToForeground(text: String) {
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification(text, ongoing = true),
            if (Build.VERSION.SDK_INT >= 34) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE
            } else {
                0
            },
        )
    }

    private fun notifyFinal(state: Phase3TestState) {
        getSystemService(NotificationManager::class.java).notify(
            NOTIFICATION_ID,
            notification(
                when (state.status) {
                    Phase3Status.PASSED -> "Phase 3 ARM64 test passed"
                    Phase3Status.TIMED_OUT,
                    Phase3Status.STOPPING -> "Phase 3 ARM64 test timed out"
                    else -> "Phase 3 ARM64 test failed"
                },
                ongoing = state.status == Phase3Status.STOPPING,
            ),
        )
    }

    private fun notification(text: String, ongoing: Boolean): Notification {
        val open = PendingIntent.getActivity(
            this,
            31,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_deskbox)
            .setContentTitle("DeskBoxNT Phase 3")
            .setContentText(text)
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setOngoing(ongoing)
            .build()
    }

    private fun persistResult(result: NtCoreResult) {
        val directory = File(filesDir, "diagnostics").apply { mkdirs() }
        val file = File(directory, "phase3-result.json")
        val json = JSONObject().apply {
            put("schema", 1)
            put("passed", result.passed)
            put("timedOut", result.timedOut)
            put("exitCode", result.exitCode)
            put("durationMillis", result.durationMillis)
            put("output", result.output)
            put("hostStderr", result.hostStderrFile)
        }
        val atomic = AtomicFile(file)
        val stream = atomic.startWrite()
        try {
            stream.write(json.toString(2).toByteArray(Charsets.UTF_8))
            stream.flush()
            atomic.finishWrite(stream)
        } catch (error: Exception) {
            atomic.failWrite(stream)
            throw error
        }
    }

    companion object {
        const val ACTION_RUN = "io.deskboxnt.action.RUN_PHASE3_TEST"
        private const val CHANNEL_ID = "deskboxnt-phase3-test"
        private const val NOTIFICATION_ID = 4303
    }
}
