package com.universalsync.app.sync

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.IBinder
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.universalsync.app.UniversalSyncApp
import com.universalsync.app.notifications.NotificationHelper

class ClipboardForegroundService : Service() {
    private var receiverRegistered = false

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val manager = (application as? UniversalSyncApp)?.syncManager ?: return
            when (intent?.action) {
                Intent.ACTION_SCREEN_ON -> manager.setScreenInteractive(true)
                Intent.ACTION_SCREEN_OFF -> manager.setScreenInteractive(false)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        NotificationHelper.createChannels(this)
        val notification = NotificationHelper.buildForegroundNotification(
            this,
            "Listening while screen is active",
        )
        startForeground(NotificationHelper.FOREGROUND_NOTIFICATION_ID, notification)

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        ContextCompat.registerReceiver(
            this,
            screenReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        receiverRegistered = true
        updateScreenStateFromPowerManager()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = (application as? UniversalSyncApp)?.syncManager
        if (manager == null || !manager.settings.value.autoSyncEnabled || !manager.settings.value.foregroundServiceEnabled) {
            stopSelf()
            return START_NOT_STICKY
        }
        updateScreenStateFromPowerManager()
        return START_STICKY
    }

    override fun onDestroy() {
        if (receiverRegistered) {
            runCatching { unregisterReceiver(screenReceiver) }
            receiverRegistered = false
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun updateScreenStateFromPowerManager() {
        val manager = (application as? UniversalSyncApp)?.syncManager ?: return
        val interactive = (getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive ?: true
        manager.setScreenInteractive(interactive)
    }
}
