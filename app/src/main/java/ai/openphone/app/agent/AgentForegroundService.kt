package ai.openphone.app.agent

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import ai.openphone.app.MainActivity
import ai.openphone.app.R

/**
 * Foreground lifetime for active agent runs. The ongoing notification cannot be swiped away;
 * tapping it deep-links back to the running project/session. A partial wake lock keeps CPU
 * and network streaming alive with the screen off. The service stops itself after the last run.
 */
class AgentForegroundService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (AgentRunManager.activeCount() == 0) {
            stopRun()
            return START_NOT_STICKY
        }
        createChannel()
        val notification = buildNotification(
            intent?.getLongExtra(EXTRA_PROJECT_ID, -1L) ?: -1L,
            intent?.getLongExtra(EXTRA_SESSION_ID, -1L) ?: -1L,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        acquireWakeLock()
        return START_NOT_STICKY
    }

    private fun buildNotification(extraProjectId: Long, extraSessionId: Long): android.app.Notification {
        val target = AgentRunManager.notificationTarget()
            ?: (extraProjectId to extraSessionId).takeIf { it.first > 0 && it.second > 0 }
        val openIntent = Intent(this, MainActivity::class.java).apply {
            action = ACTION_OPEN_SESSION
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            target?.let { (projectId, sessionId) ->
                putExtra(EXTRA_PROJECT_ID, projectId)
                putExtra(EXTRA_SESSION_ID, sessionId)
            }
        }
        val pending = PendingIntent.getActivity(
            this,
            (target?.second ?: 0L).toInt(),
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val status = AgentRunManager.notificationText()
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("OpenPhone agent is running")
            .setContentText(status)
            .setStyle(NotificationCompat.BigTextStyle().bigText("$status\nTap to return to the session. Work continues in the background."))
            .setContentIntent(pending)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Agent running in background",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Keeps coding sessions running with the screen off or OpenPhone closed"
            setShowBadge(false)
            lockscreenVisibility = android.app.Notification.VISIBILITY_PRIVATE
        }
        manager.createNotificationChannel(channel)
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OpenPhone:AgentRun").apply {
            setReferenceCounted(false)
            acquire(12 * 60 * 60 * 1000L) // safety cap; released as soon as all runs finish
        }
    }

    private fun stopRun() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        super.onDestroy()
    }

    companion object {
        const val ACTION_REFRESH = "ai.openphone.app.agent.REFRESH"
        const val ACTION_OPEN_SESSION = "ai.openphone.app.OPEN_SESSION"
        const val EXTRA_PROJECT_ID = "projectId"
        const val EXTRA_SESSION_ID = "sessionId"
        private const val CHANNEL_ID = "openphone_agent_running"
        private const val NOTIFICATION_ID = 7001
    }
}
