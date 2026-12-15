package com.kareso.jarvis.gateway

import android.content.Context

internal object GatewaySettings {
    private const val PREFERENCES = "jarvis_gateway"
    private const val MOCK_MODE = "mock_mode"
    private const val GEMINI_ENABLED = "gemini_enabled"
    private const val QUOTA_PAUSED = "quota_paused"
    private const val WEB_SEARCH = "web_search"

    /** Lets Gemini use Google Search for current facts. On by default; free tier has its own daily limit. */
    fun isWebSearchEnabled(context: Context): Boolean =
        preferences(context).getBoolean(WEB_SEARCH, true)

    fun setWebSearchEnabled(context: Context, enabled: Boolean) {
        preferences(context).edit().putBoolean(WEB_SEARCH, enabled).apply()
    }

    fun isMockModeEnabled(context: Context): Boolean =
        preferences(context).getBoolean(MOCK_MODE, false)

    fun setMockModeEnabled(context: Context, enabled: Boolean) {
        preferences(context).edit().putBoolean(MOCK_MODE, enabled).apply()
    }

    fun isGeminiEnabled(context: Context): Boolean =
        preferences(context).getBoolean(GEMINI_ENABLED, false)

    fun setGeminiEnabled(context: Context, enabled: Boolean) {
        preferences(context).edit().putBoolean(GEMINI_ENABLED, enabled).apply()
    }

    fun isQuotaPaused(context: Context): Boolean =
        preferences(context).getBoolean(QUOTA_PAUSED, false)

    fun pauseForQuota(context: Context) {
        preferences(context).edit().putBoolean(QUOTA_PAUSED, true).apply()
    }

    fun resumeAfterUserChoice(context: Context) {
        preferences(context).edit().putBoolean(QUOTA_PAUSED, false).apply()
    }

    private fun preferences(context: Context) =
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
}
