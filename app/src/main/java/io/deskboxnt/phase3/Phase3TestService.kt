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
import java.io.FileOutputStream

class Phase3TestService : Service() {
    private data class RunToken(
        val id: Long,
        var latestStartId: Int,
        var timedOut: Boolean = false,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val graph by lazy { (application as DeskBoxApplication).graph }
    private val runner by lazy { NtCoreRunner(this) }
    private val runLock = Any()
    private var nextRunId = 0L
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

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action != ACTION_RUN) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        promoteToForeground("Starting genuine Windows ARM64 test")

        val token = synchronized(runLock) {
            val current = activeRun
            if (current != null) {
                current.latestStartId = maxOf(current.latestStartId, startId)
                null
            } else {
                RunToken(++nextRunId, startId).also { created ->
                    activeRun = created
                    graph.phase3.set(
                        Phase3TestState(
                            status = Phase3Status.RUNNING,
                            message = "libntcore.so is loading the bundled ARM64 Windows console test.",
                        ),
                    )
                }
            }
        }
        if (token == null) return START_NOT_STICKY

        scope.launch {
            val resultState = executeRun()
            finishRun(token, resultState)
        }
        return START_NOT_STICKY
    }

    private fun executeRun(): Phase3TestState = try {
        val generation = graph.states.snapshot().activeGeneration
            ?: error("No active Windows generation is prepared.")
        val result = runner.run(graph.storage.generation(generation))
        persistResult(result)
        when {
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
    } catch (error: Throwable) {
        Phase3TestState(
            status = Phase3Status.FAILED,
            message = error.message ?: error.javaClass.simpleName,
        )
    }

    private fun finishRun(token: RunToken, computed: Phase3TestState) {
        synchronized(runLock) {
            if (activeRun !== token) return
            val final = if (token.timedOut) {
                Phase3TestState(
                    status = Phase3Status.TIMED_OUT,
                    message = "Android ended the short Phase 3 test service.",
                )
            } else {
                computed
            }
            graph.phase3.set(final)
            notifyFinal(final)
            activeRun = null
            stopForeground(STOP_FOREGROUND_DETACH)
            stopSelfResult(token.latestStartId)
        }
    }

    override fun onTimeout(startId: Int) {
        handleTimeout(startId)
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        handleTimeout(startId)
    }

    private fun handleTimeout(startId: Int) {
        val token = synchronized(runLock) {
            val current = activeRun ?: return
            current.latestStartId = maxOf(current.latestStartId, startId)
            if (!current.timedOut) {
                current.timedOut = true
                graph.phase3.set(
                    Phase3TestState(
                        status = Phase3Status.STOPPING,
                        message = "Android ended the short-service allowance; waiting for the native child to stop.",
                    ),
                )
            }
            current
        }
        runner.cancel()
        notifyFinal(graph.phase3.state.value)
        stopForeground(STOP_FOREGROUND_DETACH)
        stopSelfResult(token.latestStartId)
    }

    override fun onDestroy() {
        runner.cancel()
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
        FileOutputStream(file).use { output ->
            output.write(json.toString(2).toByteArray(Charsets.UTF_8))
            output.fd.sync()
        }
    }

    companion object {
        const val ACTION_RUN = "io.deskboxnt.action.RUN_PHASE3_TEST"
        private const val CHANNEL_ID = "deskboxnt-phase3-test"
        private const val NOTIFICATION_ID = 4303
    }
}
