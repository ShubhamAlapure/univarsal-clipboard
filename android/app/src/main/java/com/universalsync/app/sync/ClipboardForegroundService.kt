package com.universalsync.app.sync

import android.app.Service
import android.content.Intent
import android.os.IBinder
import com.universalsync.app.UniversalSyncApp
import com.universalsync.app.notifications.NotificationHelper

class ClipboardForegroundService : Service() {
    override fun onCreate() {
        super.onCreate()
        NotificationHelper.createChannels(this)
        val notification = NotificationHelper.buildForegroundNotification(
            this,
            "Listening for paired device clipboard events",
        )
        startForeground(NotificationHelper.FOREGROUND_NOTIFICATION_ID, notification)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = (application as? UniversalSyncApp)?.syncManager
        if (manager == null || !manager.settings.value.autoSyncEnabled || !manager.settings.value.foregroundServiceEnabled) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
