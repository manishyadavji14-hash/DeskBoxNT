package io.deskboxnt.provisioning.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import io.deskboxnt.DeskBoxApplication
import io.deskboxnt.MainActivity
import io.deskboxnt.R
import io.deskboxnt.provisioning.ProvisioningRunAdmission
import io.deskboxnt.provisioning.model.FailureCode
import io.deskboxnt.provisioning.model.ProvisioningPhase
import io.deskboxnt.provisioning.model.ProvisioningState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class ProvisioningService : Service() {
    private sealed interface Command {
        val startId: Int
        data class ConfigureDirect(val allowMetered: Boolean, override val startId: Int) : Command
        data class ConfigureImport(val uri: Uri, override val startId: Int) : Command
        data class Start(override val startId: Int) : Command
        data class Pause(override val startId: Int) : Command
        data class Resume(override val startId: Int) : Command
        data class Cancel(override val startId: Int) : Command
        data class Discard(override val startId: Int) : Command
        data class WorkerFinished(val workerId: Long, override val startId: Int) : Command
    }

    private enum class PendingAction {
        NONE,
        RESUME,
        CANCEL,
        DISCARD,
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val graph by lazy { (application as DeskBoxApplication).graph }
    private val commands = Channel<Command>(Channel.UNLIMITED)
    private val runAdmission = ProvisioningRunAdmission()
    private val startLock = Any()
    @Volatile private var latestDeliveredStartId = 0
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        acquireWakeLock()
        scope.launch { actorLoop() }
        scope.launch {
            while (true) {
                delay(WAKELOCK_RENEW_INTERVAL_MS)
                if (graph.states.snapshot().desiredRunning) renewWakeLock()
            }
        }
        scope.launch {
            graph.states.state.collectLatest { state ->
                notificationManager().notify(NOTIFICATION_ID, buildNotification(state))
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int =
        synchronized(startLock) {
            latestDeliveredStartId = maxOf(latestDeliveredStartId, startId)
            promoteToForeground()
            val command = when (intent?.action) {
                ACTION_CONFIGURE_DIRECT -> Command.ConfigureDirect(
                    intent.getBooleanExtra(EXTRA_ALLOW_METERED, false),
                    startId,
                )
                ACTION_CONFIGURE_IMPORT -> intent.getStringExtra(EXTRA_SOURCE_URI)?.let {
                    Command.ConfigureImport(Uri.parse(it), startId)
                }
                ACTION_PAUSE -> Command.Pause(startId)
                ACTION_RESUME -> Command.Resume(startId)
                ACTION_CANCEL -> Command.Cancel(startId)
                ACTION_DISCARD -> Command.Discard(startId)
                ACTION_START -> Command.Start(startId)
                else -> if (graph.states.snapshot().desiredRunning) Command.Start(startId) else null
            }
            if (command == null || commands.trySend(command).isFailure) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
            }
            START_STICKY
        }

    private suspend fun actorLoop() {
        var worker: Job? = null
        var workerId = 0L
        var activeWorkerId = 0L
        var latestStartId = 0
        var pendingAction = PendingAction.NONE

        fun launchWorker(
            resumeBeforeRun: Boolean = false,
            allowTimeoutResume: Boolean = false,
        ) {
            check(worker == null) { "The previous provisioning worker still owns cleanup." }
            activeWorkerId = ++workerId
            val id = activeWorkerId
            val startId = latestStartId
            worker = scope.launch {
                try {
                    graph.coordinator.run(resumeBeforeRun, runAdmission, allowTimeoutResume)
                } catch (error: Throwable) {
                    // A full disk can make even the failure record unwritable; never let that crash-loop the app.
                    android.util.Log.e("DeskBoxNT", "provisioning worker", error)
                    runCatching { graph.coordinator.recordWorkerCrash(error) }
                } finally {
                    commands.trySend(Command.WorkerFinished(id, startId))
                }
            }
        }

        fun finishIdleService() = synchronized(startLock) {
            if (latestStartId != latestDeliveredStartId) return@synchronized
            val state = graph.states.snapshot()
            runCatching {
                notificationManager().notify(NOTIFICATION_ID, buildNotification(state))
            }
            runCatching { stopForeground(STOP_FOREGROUND_DETACH) }
            runCatching { stopSelfResult(latestStartId) }
        }

        fun releaseRejectedImport(uri: Uri) {
            if (graph.states.snapshot().sourceUri != uri.toString()) releaseImportGrant(uri)
        }

        reconcilePersistedImportGrants()

        for (command in commands) {
            latestStartId = maxOf(latestStartId, command.startId)
            try {
                when (command) {
                    is Command.ConfigureDirect -> {
                        if (worker != null) continue
                        val configured = graph.coordinator.configureDirect(
                            graph.catalog.defaultImage(),
                            command.allowMetered,
                            runAdmission,
                        )
                        if (configured == null) {
                            finishIdleService()
                        } else {
                            pendingAction = PendingAction.NONE
                            launchWorker()
                        }
                    }
                    is Command.ConfigureImport -> {
                        if (worker != null) {
                            releaseRejectedImport(command.uri)
                            continue
                        }
                        val previous = graph.states.snapshot()
                        var retained = false
                        val configured = try {
                            retainImportGrant(command.uri)
                            retained = true
                            graph.coordinator.configureImport(
                                graph.catalog.defaultImage(),
                                command.uri,
                                runAdmission,
                            )
                        } catch (error: Exception) {
                            if (retained) releaseRejectedImport(command.uri)
                            runCatching {
                                graph.states.replace(
                                    previous.copy(
                                        desiredRunning = false,
                                        failureCode = FailureCode.SAF_GRANT_LOST,
                                        failureDetail = (
                                            error.message ?: "Could not retain access to the selected ESD."
                                        ).take(400),
                                    ),
                                )
                            }
                            finishIdleService()
                            continue
                        }
                        if (configured == null) {
                            releaseRejectedImport(command.uri)
                            finishIdleService()
                        } else {
                            pendingAction = PendingAction.NONE
                            launchWorker()
                        }
                    }
                    is Command.Start -> {
                        if (worker == null) {
                            pendingAction = PendingAction.NONE
                            launchWorker(resumeBeforeRun = true)
                        }
                    }
                    is Command.Pause -> {
                        if (pendingAction !in TERMINAL_ACTIONS) {
                            pendingAction = PendingAction.NONE
                            graph.coordinator.requestPause()
                        }
                        if (worker == null) finishIdleService()
                    }
                    is Command.Resume -> {
                        if (pendingAction !in TERMINAL_ACTIONS) {
                            if (worker != null) {
                                val phase = graph.states.snapshot().phase
                                if (graph.control.current() == io.deskboxnt.provisioning.transfer.OperationControl.Request.PAUSE ||
                                    phase == ProvisioningPhase.PAUSED ||
                                    phase == ProvisioningPhase.FAILED
                                ) {
                                    pendingAction = PendingAction.RESUME
                                }
                            } else {
                                pendingAction = PendingAction.NONE
                                launchWorker(
                                    resumeBeforeRun = true,
                                    allowTimeoutResume = true,
                                )
                            }
                        }
                    }
                    is Command.Cancel -> {
                        if (pendingAction != PendingAction.DISCARD) {
                            pendingAction = PendingAction.CANCEL
                        }
                        graph.coordinator.requestCancel()
                        if (worker == null) {
                            if (graph.states.snapshot().phase == ProvisioningPhase.CANCELLING) {
                                graph.coordinator.finishCancellation()
                            }
                            pendingAction = PendingAction.NONE
                            finishIdleService()
                        }
                    }
                    is Command.Discard -> {
                        pendingAction = PendingAction.DISCARD
                        if (worker != null) {
                            graph.coordinator.requestCancel()
                        } else {
                            graph.coordinator.discardTemporaryData()
                            pendingAction = PendingAction.NONE
                            finishIdleService()
                        }
                    }
                    is Command.WorkerFinished -> {
                        if (command.workerId != activeWorkerId || worker == null) continue
                        val action = pendingAction
                        try {
                            when (action) {
                                PendingAction.DISCARD -> {
                                    if (graph.states.snapshot().phase == ProvisioningPhase.CANCELLING) {
                                        graph.coordinator.finishCancellation()
                                    }
                                    graph.coordinator.discardTemporaryData()
                                }
                                PendingAction.CANCEL -> {
                                    val phase = graph.states.snapshot().phase
                                    if (phase != ProvisioningPhase.COMPLETE) {
                                        if (phase != ProvisioningPhase.CANCELLING &&
                                            phase != ProvisioningPhase.CANCELLED
                                        ) {
                                            graph.coordinator.requestCancel()
                                        }
                                        if (graph.states.snapshot().phase == ProvisioningPhase.CANCELLING) {
                                            graph.coordinator.finishCancellation()
                                        }
                                    }
                                }
                                PendingAction.RESUME,
                                PendingAction.NONE -> {
                                    if (graph.states.snapshot().phase == ProvisioningPhase.CANCELLING) {
                                        graph.coordinator.finishCancellation()
                                    }
                                }
                            }
                        } catch (error: Exception) {
                            scope.launch {
                                delay(CLEANUP_RETRY_MILLIS)
                                commands.trySend(command)
                            }
                            throw error
                        }
                        worker = null
                        pendingAction = PendingAction.NONE
                        if (action == PendingAction.RESUME) {
                            launchWorker(
                                resumeBeforeRun = true,
                                allowTimeoutResume = true,
                            )
                        } else {
                            finishIdleService()
                        }
                    }
                }
            } catch (error: Exception) {
                val snapshot = graph.states.snapshot()
                val authoritative = snapshot.terminal ||
                    snapshot.phase == ProvisioningPhase.CANCELLING ||
                    snapshot.phase == ProvisioningPhase.COMMITTING ||
                    snapshot.failureCode == FailureCode.DATA_SYNC_TIME_LIMIT
                if (!authoritative) {
                    runCatching {
                        graph.states.update {
                            it.copy(
                                phase = ProvisioningPhase.FAILED,
                                desiredRunning = false,
                                failureCode = FailureCode.INTERNAL,
                                failureDetail = (error.message ?: error.javaClass.simpleName).take(400),
                            )
                        }
                    }
                }
                if (worker != null && !authoritative) {
                    pendingAction = PendingAction.CANCEL
                    graph.coordinator.requestCancel()
                } else if (worker == null) {
                    finishIdleService()
                }
            }
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        val timeoutSignaled = graph.coordinator.signalTimeout(runAdmission)
        if (timeoutSignaled) {
            Thread({
                graph.coordinator.requestTimeout(runAdmission)
            }, "DeskBoxNT-provisioning-timeout").apply {
                isDaemon = true
                start()
            }
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        graph.coordinator.pauseForServiceShutdown(runAdmission)
        commands.close()
        releaseWakeLock()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun promoteToForeground() {
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            buildNotification(graph.states.snapshot()),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
    }

    private fun buildNotification(state: ProvisioningState): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_deskbox)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(notificationText(state))
            .setContentIntent(openIntent)
            .setOngoing(!state.terminal && state.phase != ProvisioningPhase.PAUSED)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)

        if (state.progressTotal > 0 && !state.terminal) {
            val progress = ((state.progressDone.toDouble() / state.progressTotal) * 1000)
                .toInt().coerceIn(0, 1000)
            builder.setProgress(1000, progress, false)
        }

        when (state.phase) {
            ProvisioningPhase.TRANSFERRING,
            ProvisioningPhase.VERIFYING,
            ProvisioningPhase.INSPECTING,
            ProvisioningPhase.EXTRACTING,
            ProvisioningPhase.PREPARING -> builder.addAction(
                0,
                getString(R.string.action_pause),
                serviceAction(ACTION_PAUSE, 2),
            )
            ProvisioningPhase.PAUSED,
            ProvisioningPhase.FAILED -> builder.addAction(
                0,
                getString(R.string.action_resume),
                serviceAction(ACTION_RESUME, 3),
            )
            else -> Unit
        }
        if (!state.terminal &&
            state.phase != ProvisioningPhase.IDLE &&
            state.phase != ProvisioningPhase.CANCELLING &&
            state.phase != ProvisioningPhase.COMMITTING
        ) {
            builder.addAction(0, getString(R.string.action_cancel), serviceAction(ACTION_CANCEL, 4))
        }
        return builder.build()
    }

    private fun notificationText(state: ProvisioningState): String = when (state.phase) {
        ProvisioningPhase.IDLE,
        ProvisioningPhase.CONFIGURED -> getString(R.string.notification_preparing)
        ProvisioningPhase.PAUSED -> getString(R.string.notification_paused)
        ProvisioningPhase.COMPLETE -> getString(R.string.notification_complete)
        ProvisioningPhase.FAILED -> state.failureCode ?: getString(R.string.notification_failed)
        ProvisioningPhase.CANCELLED -> "Setup cancelled"
        ProvisioningPhase.CANCELLING -> "Stopping safely"
        else -> state.progressLabel.ifBlank { getString(R.string.notification_preparing) }
    }

    private fun serviceAction(action: String, requestCode: Int): PendingIntent = PendingIntent.getService(
        this,
        requestCode,
        Intent(this, ProvisioningService::class.java).setAction(action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun retainImportGrant(uri: Uri) {
        contentResolver.takePersistableUriPermission(
            uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION,
        )
    }

    private fun reconcilePersistedImportGrants() {
        val ownedUri = graph.states.snapshot().sourceUri
        contentResolver.persistedUriPermissions.forEach { permission ->
            if (permission.uri.toString() == ownedUri) return@forEach
            var flags = 0
            if (permission.isReadPermission) flags = flags or Intent.FLAG_GRANT_READ_URI_PERMISSION
            if (permission.isWritePermission) flags = flags or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            if (flags != 0) {
                runCatching {
                    contentResolver.releasePersistableUriPermission(permission.uri, flags)
                }
            }
        }
    }

    private fun releaseImportGrant(uri: Uri) {
        runCatching {
            contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private fun createChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.notification_channel_description)
            setShowBadge(false)
        }
        notificationManager().createNotificationChannel(channel)
    }

    private fun notificationManager(): NotificationManager =
        getSystemService(NotificationManager::class.java)

    private fun acquireWakeLock() {
        val manager = getSystemService(PowerManager::class.java)
        wakeLock = manager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DeskBoxNT:Provisioning").apply {
            setReferenceCounted(false)
            acquire(WAKELOCK_TIMEOUT_MS)
        }
    }

    private fun renewWakeLock() {
        wakeLock?.acquire(WAKELOCK_TIMEOUT_MS)
    }

    private fun releaseWakeLock() {
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
    }

    companion object {
        const val ACTION_CONFIGURE_DIRECT = "io.deskboxnt.action.CONFIGURE_DIRECT"
        const val ACTION_CONFIGURE_IMPORT = "io.deskboxnt.action.CONFIGURE_IMPORT"
        const val ACTION_START = "io.deskboxnt.action.START"
        const val ACTION_PAUSE = "io.deskboxnt.action.PAUSE"
        const val ACTION_RESUME = "io.deskboxnt.action.RESUME"
        const val ACTION_CANCEL = "io.deskboxnt.action.CANCEL"
        const val ACTION_DISCARD = "io.deskboxnt.action.DISCARD"
        const val EXTRA_ALLOW_METERED = "allow_metered"
        const val EXTRA_SOURCE_URI = "source_uri"

        private const val CHANNEL_ID = "deskboxnt-provisioning"
        private const val NOTIFICATION_ID = 4102
        private const val WAKELOCK_TIMEOUT_MS = 10L * 60L * 1000L
        private const val WAKELOCK_RENEW_INTERVAL_MS = 5L * 60L * 1000L
        private const val CLEANUP_RETRY_MILLIS = 1_000L
        private val TERMINAL_ACTIONS = setOf(
            PendingAction.CANCEL,
            PendingAction.DISCARD,
        )
    }
}
