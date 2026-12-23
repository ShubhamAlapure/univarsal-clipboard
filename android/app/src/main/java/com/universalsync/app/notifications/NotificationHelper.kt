package com.universalsync.app.notifications

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.universalsync.app.MainActivity

object NotificationHelper {
    const val CHANNEL_SYNC_STATUS = "universalsync_status"
    const val CHANNEL_SYNC_EVENTS = "universalsync_events"
    const val FOREGROUND_NOTIFICATION_ID = 4101

    fun createChannels(context: Context) {
        val mgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val statusChannel = NotificationChannel(
            CHANNEL_SYNC_STATUS,
            "Background Sync Connection",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Keeps real-time clipboard synchronization connected when enabled."
            setShowBadge(false)
        }

        val eventChannel = NotificationChannel(
            CHANNEL_SYNC_EVENTS,
            "Sync & Pairing Alerts",
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = "Pairing, image transfer, and device revocation notifications."
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }

        mgr.createNotificationChannel(statusChannel)
        mgr.createNotificationChannel(eventChannel)
    }

    fun buildForegroundNotification(context: Context, statusText: String): Notification {
        val launchIntent = Intent(context, MainActivity::class.java)
        val pending = PendingIntent.getActivity(
            context,
            0,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(context, CHANNEL_SYNC_STATUS)
            .setSmallIcon(android.R.drawable.ic_menu_share)
            .setContentTitle("Universal Sync Active")
            .setContentText(statusText)
            .setOngoing(true)
            .setSilent(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(pending)
            .build()
    }

    /// Never includes clipboard plaintext in notifications.
    fun notifyEvent(context: Context, title: String, body: String, enabled: Boolean) {
        if (!enabled) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }

        val notification = NotificationCompat.Builder(context, CHANNEL_SYNC_EVENTS)
            .setSmallIcon(android.R.drawable.ic_menu_share)
            .setContentTitle(title)
            .setContentText(body)
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .build()

        NotificationManagerCompat.from(context)
            .notify((System.currentTimeMillis() and 0xFFFFFFL).toInt(), notification)
    }
}
