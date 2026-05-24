package com.crisislens

import android.content.Context
import android.content.SharedPreferences

class AppSettings(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("crisislens_prefs", Context.MODE_PRIVATE)

    var modelPath: String
        get() = prefs.getString("model_path", "") ?: ""
        set(value) = prefs.edit().putString("model_path", value).apply()

    var hasSeenOnboarding: Boolean
        get() = prefs.getBoolean("has_seen_onboarding", false)
        set(value) = prefs.edit().putBoolean("has_seen_onboarding", value).apply()

    // History of past scans stored as JSON array
    var scanHistoryJson: String
        get() = prefs.getString("scan_history", "[]") ?: "[]"
        set(value) = prefs.edit().putString("scan_history", value).apply()
}
