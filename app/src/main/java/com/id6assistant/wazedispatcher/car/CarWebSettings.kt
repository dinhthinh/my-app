package com.id6assistant.wazedispatcher.car

import android.content.Context

object CarWebSettings {
    private const val PREFS_NAME = "roadcast_id6_prefs"
    private const val KEY_CAR_WEB_URL = "car_web_url"

    const val DEFAULT_WEB_URL = "https://www.google.com"

    val PRESETS: List<Pair<String, String>> = listOf(
        "Live Web Viewer" to "http://10.0.2.2:8080",
        "Google" to "https://www.google.com",
        "OpenStreetMap" to "https://www.openstreetmap.org",
    )

    fun normalizeUrl(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return DEFAULT_WEB_URL
        if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return trimmed
        }
        return "https://$trimmed"
    }

    fun loadUrl(context: Context): String {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return normalizeUrl(prefs.getString(KEY_CAR_WEB_URL, DEFAULT_WEB_URL))
    }

    fun saveUrl(context: Context, rawUrl: String): String {
        val normalized = normalizeUrl(rawUrl)
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_CAR_WEB_URL, normalized).apply()
        return normalized
    }
}
