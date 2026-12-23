package com.universalsync.app.data

import android.content.Context

class SettingsRepository(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(
        "universalsync_prefs",
        Context.MODE_PRIVATE,
    )

    fun hasCompletedOnboarding(): Boolean = prefs.getBoolean("onboarding_done", false)

    fun setOnboardingCompleted(done: Boolean) {
        prefs.edit().putBoolean("onboarding_done", done).apply()
    }

    fun hasConsentedClipboardSync(): Boolean = prefs.getBoolean("clipboard_consent", false)

    fun setClipboardConsent(consented: Boolean) {
        prefs.edit().putBoolean("clipboard_consent", consented).apply()
    }

    fun loadConfiguration(): AppConfiguration = AppConfiguration(
        backendBaseUrl = prefs.getString("backend_url", "https://universal-sync-backend.onrender.com")
            ?: "https://universal-sync-backend.onrender.com",
        supabaseUrl = prefs.getString("supabase_url", "https://gloldvljxvuvhqjvmlau.supabase.co")
            ?: "https://gloldvljxvuvhqjvmlau.supabase.co",
        supabasePublishableKey = prefs.getString(
            "supabase_pub_key",
            "sb_publishable_9w7FtuaGfsoRL93CDRZcpg_J04NRCjy",
        ) ?: "sb_publishable_9w7FtuaGfsoRL93CDRZcpg_J04NRCjy",
    )

    fun saveConfiguration(config: AppConfiguration) {
        prefs.edit()
            .putString("backend_url", config.backendBaseUrl.trim())
            .putString("supabase_url", config.supabaseUrl.trim())
            .putString("supabase_pub_key", config.supabasePublishableKey.trim())
            .apply()
    }

    fun loadLocalSettings(): UserSettings = UserSettings(
        autoSyncEnabled = prefs.getBoolean("auto_sync", true),
        textSyncEnabled = prefs.getBoolean("text_sync", true),
        imageSyncEnabled = prefs.getBoolean("image_sync", true),
        wifiOnlyImages = prefs.getBoolean("wifi_only_images", false),
        historyRetentionDays = prefs.getInt("retention_days", 7),
        notificationsEnabled = prefs.getBoolean("notifications", true),
        theme = ThemePreference.fromWire(prefs.getString("theme", "system")),
        sensitiveContentFilter = prefs.getBoolean("sensitive_filter", true),
        foregroundServiceEnabled = prefs.getBoolean("foreground_service", true),
        mobileDataAllowed = prefs.getBoolean("mobile_data_allowed", true),
        keyboardHeightScale = prefs.getFloat("keyboard_height_scale", 1.0f),
    )

    fun saveLocalSettings(s: UserSettings) {
        prefs.edit()
            .putBoolean("auto_sync", s.autoSyncEnabled)
            .putBoolean("text_sync", s.textSyncEnabled)
            .putBoolean("image_sync", s.imageSyncEnabled)
            .putBoolean("wifi_only_images", s.wifiOnlyImages)
            .putInt("retention_days", s.historyRetentionDays)
            .putBoolean("notifications", s.notificationsEnabled)
            .putString("theme", s.theme.wireValue)
            .putBoolean("sensitive_filter", s.sensitiveContentFilter)
            .putBoolean("foreground_service", s.foregroundServiceEnabled)
            .putBoolean("mobile_data_allowed", s.mobileDataAllowed)
            .putFloat("keyboard_height_scale", s.keyboardHeightScale)
            .apply()
    }
}
