package io.deskboxnt.provisioning.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import io.deskboxnt.DeskBoxApplication
import io.deskboxnt.MainActivity
import io.deskboxnt.R
import io.deskboxnt.provisioning.model.ProvisioningPhase
import io.deskboxnt.provisioning.model.ProvisioningState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class ProvisioningService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val graph by lazy { (application as DeskBoxApplication).graph }
    private var worker: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        acquireWakeLock()
        scope.launch {
            while (true) {
                delay(WAKELOCK_RENEW_INTERVAL_MS)
                if (worker?.isActive == true || graph.states.snapshot().desiredRunning) renewWakeLock()
            }
        }
        scope.launch {
            graph.states.state.collectLatest { state ->
                notificationManager().notify(NOTIFICATION_ID, buildNotification(state))
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        promoteToForeground()
        when (intent?.action) {
            ACTION_PAUSE -> {
                graph.coordinator.requestPause()
                if (worker?.isActive != true) stopAfterCommand()
            }
            ACTION_CANCEL -> {
                graph.coordinator.requestCancel()
                if (graph.states.snapshot().phase == ProvisioningPhase.CANCELLING &&
                    worker?.isActive != true
                ) {
                    scope.launch {
                        try {
                            graph.coordinator.finishCancellation()
                        } finally {
                            stopAfterCommand()
                        }
                    }
                }
            }
            ACTION_DISCARD -> scope.launch {
                try {
                    graph.coordinator.discardTemporaryData()
                } finally {
                    stopAfterCommand()
                }
            }
            ACTION_RESUME -> {
                graph.coordinator.requestResume()
                launchWorker()
            }
            ACTION_START -> {
                graph.control.reset()
                launchWorker()
            }
            else -> if (graph.states.snapshot().desiredRunning) {
                graph.control.reset()
                launchWorker()
            }
        }
        return if (graph.states.snapshot().desiredRunning) START_STICKY else START_NOT_STICKY
    }

    private fun stopAfterCommand() {
        notificationManager().notify(NOTIFICATION_ID, buildNotification(graph.states.snapshot()))
        stopForeground(STOP_FOREGROUND_DETACH)
        stopSelf()
    }

    private fun launchWorker() {
        if (worker?.isActive == true) return
        worker = scope.launch {
            graph.coordinator.run()
            worker = null
            if (graph.states.snapshot().phase == ProvisioningPhase.CANCELLING) {
                graph.coordinator.finishCancellation()
            }
            val finalState = graph.states.snapshot()
            notificationManager().notify(NOTIFICATION_ID, buildNotification(finalState))
            if (finalState.terminal || finalState.phase == ProvisioningPhase.PAUSED) {
                stopForeground(STOP_FOREGROUND_DETACH)
                stopSelf()
            }
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        graph.coordinator.requestTimeout()
        notificationManager().notify(NOTIFICATION_ID, buildNotification(graph.states.snapshot()))
        stopForeground(STOP_FOREGROUND_DETACH)
        stopSelf(startId)
    }

    override fun onDestroy() {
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
        val lock = wakeLock ?: return
        if (lock.isHeld) lock.release()
        lock.acquire(WAKELOCK_TIMEOUT_MS)
    }

    private fun releaseWakeLock() {
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
    }

    companion object {
        const val ACTION_START = "io.deskboxnt.action.START"
        const val ACTION_PAUSE = "io.deskboxnt.action.PAUSE"
        const val ACTION_RESUME = "io.deskboxnt.action.RESUME"
        const val ACTION_CANCEL = "io.deskboxnt.action.CANCEL"
        const val ACTION_DISCARD = "io.deskboxnt.action.DISCARD"

        private const val CHANNEL_ID = "deskboxnt-provisioning"
        private const val NOTIFICATION_ID = 4102
        private const val WAKELOCK_TIMEOUT_MS = 10L * 60L * 1000L
        private const val WAKELOCK_RENEW_INTERVAL_MS = 5L * 60L * 1000L
    }
}
