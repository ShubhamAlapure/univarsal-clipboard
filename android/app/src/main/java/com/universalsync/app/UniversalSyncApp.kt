package com.universalsync.app

import android.app.Application
import com.universalsync.app.notifications.NotificationHelper
import com.universalsync.app.sync.ClipboardSyncManager

class UniversalSyncApp : Application() {
    lateinit var syncManager: ClipboardSyncManager
        private set

    override fun onCreate() {
        super.onCreate()
        NotificationHelper.createChannels(this)
        syncManager = ClipboardSyncManager(this)
        syncManager.bootstrap()
    }
}
