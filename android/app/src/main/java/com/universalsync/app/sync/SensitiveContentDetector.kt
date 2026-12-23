package com.universalsync.app.sync

import android.content.ClipDescription
import android.os.Build

object SensitiveContentDetector {
    fun isClipMarkedSensitive(description: ClipDescription?): Boolean {
        if (description == null) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val isSensitive = description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) ?: false
            if (isSensitive) return true
        }
        return false
    }

    fun looksLikeSensitiveText(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        if (trimmed.contains("-----BEGIN ") && trimmed.contains("PRIVATE KEY-----")) {
            return true
        }
        val sensitivePrefixes = listOf(
            "sb_secret_",
            "sk_live_",
            "sk-proj-",
            "ghp_",
            "github_pat_",
            "AKIA",
            "xoxb-",
            "xoxp-",
        )
        for (prefix in sensitivePrefixes) {
            if (trimmed.startsWith(prefix) && !trimmed.contains(" ")) {
                return true
            }
        }
        return false
    }
}
