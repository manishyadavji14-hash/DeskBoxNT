package io.deskboxnt.desktop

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
import io.deskboxnt.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Keeps the app, and so the NT core's Windows processes, running while the user is elsewhere. Without a foreground service
 * Android freezes a cached app and its children. The session itself lives in [DesktopSession]; this only holds the process up.
 */
class DesktopService : Service() {
    private val session by lazy { (application as DeskBoxApplication).graph.desktop }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var watching = false

    override fun onCreate() {
        super.onCreate()
        val channel = NotificationChannel(CHANNEL_ID, "Windows desktop", NotificationManager.IMPORTANCE_LOW)
            .apply { setShowBadge(false) }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_SHUT_DOWN) {
            session.stop()
            return START_NOT_STICKY
        }
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification(),
            if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0,
        )
        // Stopped only after startForeground, however quickly the session fails.
        if (!watching) {
            watching = true
            scope.launch {
                session.state.first { !session.isActive() }
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Closing the desktop from recent apps shuts Windows down instead of leaving it running unseen; the setup task does not.
        if (rootIntent?.component?.className == DesktopActivity::class.java.name) session.stop()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(
            this,
            51,
            Intent(this, DesktopActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val shutDown = PendingIntent.getService(
            this,
            52,
            Intent(this, DesktopService::class.java).setAction(ACTION_SHUT_DOWN),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_deskbox)
            .setContentTitle("Windows is running")
            .setContentText("Tap to return to the desktop")
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, "Shut down", shutDown)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "deskboxnt-desktop"
        private const val NOTIFICATION_ID = 5105
        const val ACTION_SHUT_DOWN = "io.deskboxnt.action.SHUT_DOWN_WINDOWS"
    }
}
