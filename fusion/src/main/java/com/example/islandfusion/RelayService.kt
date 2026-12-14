package com.example.islandfusion

import android.Manifest
import android.app.Notification
import android.content.pm.PackageManager
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

class RelayService : NotificationListenerService() {
    private val gate = RelayGate()
    override fun onListenerConnected() { FusionState.connected = true }
    override fun onListenerDisconnected() { FusionState.connected = false }
    override fun onDestroy() { FusionState.connected = false; super.onDestroy() }
    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val pkg = sbn.packageName
        if (!RelayPolicy.validPackage(pkg, packageName)) return
        FusionState.observe(pkg)
        val prefs = FusionState.prefs(this)
        if (!prefs.getBoolean("enabled", false) || pkg !in FusionState.allowed(this) || FusionState.busy) return
        if (android.os.Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val n = sbn.notification
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0 || n.visibility == Notification.VISIBILITY_SECRET) return
        // Never relay OTP-looking notifications. This is a heuristic, not a complete privacy filter.
        val e = n.extras
        val title = e.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val body = e.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        val big = e.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
        val lines = e.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.joinToString(" ").orEmpty()
        if (RelayPolicy.sensitiveText("$title $body $big $lines")) return
        val label = runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
        val progress = RelayPolicy.progress(e.getInt(Notification.EXTRA_PROGRESS_MAX), e.getInt(Notification.EXTRA_PROGRESS), e.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))
        val detail = if (prefs.getBoolean("details", false)) RelayPolicy.clean(title.ifBlank { body }, 90) else ""
        val subtitle = detail.ifBlank { progress?.let { "$it%" } ?: "新通知" }
        // Avoid storing raw message content; only the transformed preview fingerprint in memory.
        val fingerprint = "${subtitle.hashCode()}:$progress"
        if (!gate.accept(sbn.key, fingerprint, SystemClock.elapsedRealtime())) return
        FusionState.submit(this, RelayPolicy.clean(label, 40), subtitle, RelayPolicy.clean(label, 40), progress, false)
    }
    override fun onNotificationRemoved(sbn: StatusBarNotification) { gate.remove(sbn.key) }
}
