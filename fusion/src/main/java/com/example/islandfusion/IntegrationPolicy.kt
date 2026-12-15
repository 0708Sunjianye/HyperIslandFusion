package com.example.islandfusion

import android.content.SharedPreferences

/** Local, non-privileged policy. Never grants or claims any system permission. */
internal object IntegrationPolicy {
    val intervals = listOf(350L, 700L, 1500L)
    private val taskCategories = setOf("progress", "service", "navigation", "transport", "stopwatch", "workout")
    fun effectiveMode(selected: String, progress: Int?, ongoing: Boolean, category: String?): String? {
        if (selected == "source") return null
        if (selected != "auto") return selected.takeIf { it in setOf("progress", "ongoing", "message") }
        if (progress != null) return if (progress < 100) "progress" else null
        // Auto is intentionally not a generic chat/alert converter.
        if (ongoing && category != null && category in taskCategories) return "ongoing"
        return null
    }
    fun showDetails(prefs: SharedPreferences, pkg: String): Boolean =
        prefs.getBoolean("details", false) && !prefs.getBoolean("privacy:$pkg", false)
    fun progressInterval(prefs: SharedPreferences, pkg: String): Long =
        prefs.getInt("rate:$pkg", 700).toLong().takeIf { it in intervals } ?: 700L
}
