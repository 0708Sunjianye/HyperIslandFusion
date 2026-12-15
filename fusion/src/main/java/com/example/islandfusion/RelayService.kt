package com.example.islandfusion

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.LruCache

class RelayService : NotificationListenerService() {

    private data class Candidate(
        val key: String, val sourceKey: String, val pkg: String, val label: String,
        val text: String, val mode: String, val progress: Int?, val signature: Int,
        val click: PendingIntent?
    )
    private data class Record(
        val id: Int, val candidate: Candidate, val sentAt: Long, val ttl: Long,
        val expiry: Runnable
    )
    private val main = Handler(Looper.getMainLooper())
    private val records = linkedMapOf<String, Record>()
    private val pending = mutableMapOf<String, Candidate>()
    private val scheduled = mutableMapOf<String, Runnable>()
    private val lastMessage = linkedMapOf<String, Int>()
    private val icons = LruCache<String, Bitmap>(32)
    private var nextId = 10000
    private val tagName = "fusion_auto_island"
    private val interval = 700L
    private val prefs get() = FusionState.prefs(this)
    private val nm get() = getSystemService(NotificationManager::class.java)
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "enabled" || key == "allowed" || key == "details" || key?.startsWith("mode:") == true) {
            main.post {
                if (!prefs.getBoolean("enabled", false) || key == "details") clearAll()
                else {
                    val keys = (records.keys + pending.keys).toSet()
                    for(k in keys) {
                        val c = pending[k] ?: records[k]?.candidate ?: continue
                        if(!allowed(c)) remove(k)
                    }
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate(); prefs.registerOnSharedPreferenceChangeListener(listener)
    }
    override fun onListenerConnected() {
        super.onListenerConnected()
        FusionState.connected = true
        nm.activeNotifications.filter { it.tag == tagName }.forEach { nm.cancel(tagName,it.id) }
        FusionState.status = "自动上岛已就绪"
        runCatching { activeNotifications?.forEach {
            if (RelayPolicy.validPackage(it.packageName,packageName)) FusionState.observe(it.packageName)
        } }
    }
    override fun onListenerDisconnected() {
        FusionState.connected = false; clearAll(); super.onListenerDisconnected()
    }
    override fun onDestroy() {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
        FusionState.connected = false; clearAll(); main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun mode(pkg: String) = prefs.getString("mode:$pkg", "progress") ?: "progress"
    private fun allowed(c: Candidate) =
        prefs.getBoolean("enabled",false) && c.pkg in FusionState.allowed(this) && mode(c.pkg) == c.mode

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (Build.VERSION.SDK_INT < 37 || !RelayPolicy.validPackage(sbn.packageName,packageName)) return
        val pkg = sbn.packageName
        FusionState.observe(pkg)
        if(!prefs.getBoolean("enabled",false) || pkg !in FusionState.allowed(this)) {
            removeSource(sbn.key); return
        }
        val n = sbn.notification
        if ((n.flags and Notification.FLAG_GROUP_SUMMARY) != 0 ||
            (n.flags and Notification.FLAG_PROMOTED_ONGOING) != 0 ||
            n.visibility == Notification.VISIBILITY_SECRET) {
            removeSource(sbn.key); return
        }
        val e = n.extras
        val title = e.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val body = e.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        val big = e.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
        val lines = e.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.joinToString(" ").orEmpty()
        // Only a heuristic; details default to hidden. No network, logs or persistent message storage.
        if (RelayPolicy.sensitiveText("$title $body $big $lines")) {
            removeSource(sbn.key); return
        }
        val progress = RelayPolicy.progress(e.getInt(Notification.EXTRA_PROGRESS_MAX),
            e.getInt(Notification.EXTRA_PROGRESS),e.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))
        val isOngoing = (n.flags and Notification.FLAG_ONGOING_EVENT) != 0
        val selectedMode = mode(pkg)
        // Do not promote ads, alerts or arbitrary persistent background services by default.
        if (progress != null && progress >= 100) { removeSource(sbn.key); return }
        when(selectedMode) {
            "progress" -> if(progress == null) { removeSource(sbn.key); return }
            "ongoing" -> if(!isOngoing && progress == null) { removeSource(sbn.key); return }
            "message" -> if(isOngoing || progress != null || !sbn.isClearable ||
                (title.isBlank() && body.isBlank())) { removeSource(sbn.key); return }
            else -> return
        }
        val label = RelayPolicy.clean(runCatching {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg,0)).toString()
        }.getOrElse {
            if(pkg == "com.android.providers.downloads") "系统下载管理器" else pkg.substringAfterLast('.')
        },40)
        val generic = when { progress != null -> "任务进行中"; selectedMode == "message" -> "新消息"; else -> "服务进行中" }
        val detail = if(prefs.getBoolean("details",false)) {
            RelayPolicy.clean(title.ifBlank { body },90).ifBlank { generic }
        } else generic
        // Hash only; not stored on disk. Prevent repeated callbacks from reappearing as new message.
        val signature = listOf(title,body,big,lines,progress,detail).hashCode()
        if(selectedMode == "message") {
            if(lastMessage[sbn.key] == signature) return
            lastMessage[sbn.key] = signature
            if(lastMessage.size > 256) lastMessage.remove(lastMessage.keys.first())
        }
        val key = if(selectedMode == "message") "message:$pkg" else sbn.key
        queue(Candidate(key,sbn.key,pkg,label,detail,selectedMode,progress,signature,n.contentIntent))
    }

    private fun queue(c: Candidate) {
        if(!allowed(c)) return
        val old = records[c.key]
        if(old != null && old.candidate.signature == c.signature &&
            old.candidate.sourceKey == c.sourceKey) return
        if(old == null && c.key !in pending && (records.keys + pending.keys).toSet().size >= 4) return
        pending[c.key] = c
        val delay = (interval - (SystemClock.elapsedRealtime() - (old?.sentAt ?: -interval))).coerceAtLeast(0)
        if(delay == 0L) {
            scheduled.remove(c.key)?.let { main.removeCallbacks(it) }
            flush(c.key)
        } else if(c.key !in scheduled) {
            val job = Runnable { scheduled.remove(c.key); flush(c.key) }
            scheduled[c.key] = job
            main.postDelayed(job,delay)
        }
    }

    private fun appBitmap(pkg: String): Bitmap? {
        icons.get(pkg)?.let { return it }
        return runCatching {
            val d = packageManager.getApplicationIcon(pkg)
            val size = (resources.displayMetrics.density * 48).toInt().coerceIn(48,144)
            Bitmap.createBitmap(size,size,Bitmap.Config.ARGB_8888).also {
                d.setBounds(0,0,size,size); d.draw(Canvas(it)); icons.put(pkg,it)
            }
        }.getOrNull()
    }

    private fun flush(key: String) {
        val c = pending.remove(key) ?: return
        if(!allowed(c) || !FusionState.connected) { remove(key); return }
        if(Build.VERSION.SDK_INT < 37) return
        try {
            if(!nm.areNotificationsEnabled() || !nm.canPostPromotedNotifications()) {
                remove(key); FusionState.status = "实况通知权限不可用"; return
            }
            val old = records[key]
            val id = old?.id ?: nextId++
            val ttl = if(c.mode == "message") 5000L else 300000L
            val channelId = "fusion_live_relay"
            nm.createNotificationChannel(NotificationChannel(channelId,"Fusion 自动超级岛",NotificationManager.IMPORTANCE_HIGH))
            val builder = Notification.Builder(this,channelId)
                .setSmallIcon(android.R.drawable.ic_popup_sync)
                .setContentTitle(c.label)
                .setContentText(c.text)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .setRequestPromotedOngoing(true)
                .setShortCriticalText(c.progress?.let { "$it%" } ?: if(c.mode=="message") "新消息" else "进行中")
                .setTimeoutAfter(ttl)
            c.progress?.let { builder.setProgress(100,it,false) }
            appBitmap(c.pkg)?.let { builder.setLargeIcon(it) }
            c.click?.let { builder.setContentIntent(it) }
            nm.notify(tagName,id,builder.build())
            old?.expiry?.let { main.removeCallbacks(it) }
            val expiry = Runnable { remove(key) }
            records[key] = Record(id,c,SystemClock.elapsedRealtime(),ttl,expiry)
            main.postDelayed(expiry,ttl)
            FusionState.status = "已发送：${c.label}" + (c.progress?.let { " $it%" } ?: "")
        } catch(e: Exception) {
            FusionState.status = "自动上岛异常：${e.javaClass.simpleName}"
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if(sbn.packageName == packageName) return
        lastMessage.remove(sbn.key)
        removeSource(sbn.key)
    }
    private fun removeSource(sourceKey: String) {
        val keys = (records.keys + pending.keys).toSet()
        for(k in keys) {
            // New message may have superseded an older one from the same app.
            val next = pending[k]
            if(next != null && next.sourceKey != sourceKey) continue
            if(next?.sourceKey == sourceKey || records[k]?.candidate?.sourceKey == sourceKey) remove(k)
        }
    }
    private fun remove(key: String) {
        scheduled.remove(key)?.let { main.removeCallbacks(it) }
        pending.remove(key)
        records.remove(key)?.let {
            main.removeCallbacks(it.expiry)
            runCatching { nm.cancel(tagName,it.id) }
        }
    }
    private fun clearAll() {
        (records.keys + pending.keys + scheduled.keys).toSet().forEach { remove(it) }
        lastMessage.clear()
    }
}
