package com.example.islandfusion

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.SharedPreferences
import android.os.Build
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

class RelayService : NotificationListenerService() {

    private data class IslandRecord(
        val id: Int,
        val sourcePackage: String,
        val progress: Int,
        val updatedAt: Long
    )

    private val islands =
        mutableMapOf<String, IslandRecord>()

    private var nextId = 10000

    private val channelId = "fusion_live_relay"
    private val relayTag = "fusion_auto_island"

    private val preferenceListener =
        SharedPreferences.OnSharedPreferenceChangeListener {
            _, _ ->

            val prefs = FusionState.prefs(this)

            if (!prefs.getBoolean("enabled", false)) {
                clearAllIslands()
            } else {
                val allowed = FusionState.allowed(this)

                islands.entries
                    .filter {
                        it.value.sourcePackage !in allowed
                    }
                    .map { it.key }
                    .forEach { removeIsland(it) }
            }
        }

    override fun onCreate() {
        super.onCreate()

        FusionState.prefs(this)
            .registerOnSharedPreferenceChangeListener(
                preferenceListener
            )
    }

    override fun onListenerConnected() {
        super.onListenerConnected()

        FusionState.connected = true

        val nm = getSystemService(
            NotificationManager::class.java
        )

        nm.activeNotifications
            .filter { it.tag == relayTag }
            .forEach {
                nm.cancel(relayTag, it.id)
            }

        FusionState.status = "Live Updates 自动转换已就绪"
    }

    override fun onListenerDisconnected() {
        FusionState.connected = false
        clearAllIslands()

        super.onListenerDisconnected()
    }

    override fun onDestroy() {

        FusionState.prefs(this)
            .unregisterOnSharedPreferenceChangeListener(
                preferenceListener
            )

        FusionState.connected = false

        clearAllIslands()

        super.onDestroy()
    }

    override fun onNotificationPosted(
        sbn: StatusBarNotification
    ) {

        if (Build.VERSION.SDK_INT < 37) return

        val pkg = sbn.packageName

        // 防止自身通知产生无限循环

        if (!RelayPolicy.validPackage(
                pkg, packageName
            )
        ) return

        FusionState.observe(pkg)

        val prefs = FusionState.prefs(this)

        if (!prefs.getBoolean("enabled", false)) {
            removeIsland(sbn.key)
            return
        }

        // 只转换白名单应用

        if (pkg !in FusionState.allowed(this)) {
            removeIsland(sbn.key)
            return
        }

        val n = sbn.notification

        // 排除分组摘要与私密通知

        if (
            (n.flags and Notification.FLAG_GROUP_SUMMARY) != 0 ||
            n.visibility == Notification.VISIBILITY_SECRET
        ) {
            removeIsland(sbn.key)
            return
        }

        val extras = n.extras

        val title = extras.getCharSequence(
            Notification.EXTRA_TITLE
        )?.toString().orEmpty()

        val body = extras.getCharSequence(
            Notification.EXTRA_TEXT
        )?.toString().orEmpty()

        val bigText = extras.getCharSequence(
            Notification.EXTRA_BIG_TEXT
        )?.toString().orEmpty()

        val lines = extras.getCharSequenceArray(
            Notification.EXTRA_TEXT_LINES
        )?.joinToString(" ").orEmpty()

        // 基础敏感通知过滤

        if (RelayPolicy.sensitiveText(
                "$title $body $bigText $lines"
            )
        ) {
            removeIsland(sbn.key)
            return
        }

        val max = extras.getInt(
            Notification.EXTRA_PROGRESS_MAX, 0
        )

        val current = extras.getInt(
            Notification.EXTRA_PROGRESS, 0
        )

        val indeterminate = extras.getBoolean(
            Notification.EXTRA_PROGRESS_INDETERMINATE,
            false
        )

        val progress = RelayPolicy.progress(
            max, current, indeterminate
        )

        // 第一阶段只测试有明确进度的任务

        if (progress == null || progress >= 100) {
            removeIsland(sbn.key)
            return
        }

        val nm = getSystemService(
            NotificationManager::class.java
        )

        if (!nm.areNotificationsEnabled() ||
            !nm.canPostPromotedNotifications()
        ) {
            removeIsland(sbn.key)
            FusionState.status = "实况通知权限不可用"
            return
        }

        val previous = islands[sbn.key]

        val now = SystemClock.elapsedRealtime()

        // 过滤相同进度，防止频繁刷新

        if (previous != null &&
            previous.progress == progress
        ) {
            return
        }

        if (previous != null &&
            now - previous.updatedAt < 1000L
        ) {
            return
        }

        // 暂时限制最多四个自动岛

        if (previous == null && islands.size >= 4) {
            return
        }

        val label = runCatching {
            packageManager.getApplicationLabel(
                packageManager.getApplicationInfo(pkg, 0)
            ).toString()
        }.getOrDefault(pkg)

        val displayTitle = RelayPolicy.clean(label, 40)

        val showDetails = prefs.getBoolean(
            "details", false
        )

        val displayText = if (showDetails) {
            RelayPolicy.clean(
                title.ifBlank { body },
                90
            ).ifBlank {
                "任务进行中"
            }
        } else {
            "任务进行中"
        }

        val id = previous?.id ?: nextId++

        try {

            val channel = NotificationChannel(
                channelId,
                "Fusion 自动超级岛",
                NotificationManager.IMPORTANCE_HIGH
            )

            nm.createNotificationChannel(channel)

            val builder = Notification.Builder(
                this, channelId
            )
                .setSmallIcon(
                    android.R.drawable.ic_popup_sync
                )
                .setContentTitle(displayTitle)
                .setContentText(displayText)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setRequestPromotedOngoing(true)
                .setShortCriticalText("$progress%")
                .setProgress(100, progress, false)
                .setTimeoutAfter(300000L)

            // 尝试保留原通知的点击操作

            n.contentIntent?.let {
                builder.setContentIntent(it)
            }

            val notification = builder.build()

            nm.notify(
                relayTag,
                id,
                notification
            )

            islands[sbn.key] = IslandRecord(
                id,
                pkg,
                progress,
                now
            )

            FusionState.status =
                "Live Updates: $displayTitle $progress%"

        } catch (e: Exception) {

            FusionState.status =
                "自动上岛失败: ${e.javaClass.simpleName}"
        }
    }

    override fun onNotificationRemoved(
        sbn: StatusBarNotification
    ) {
        if (sbn.packageName != packageName) {
            removeIsland(sbn.key)
        }
    }

    private fun removeIsland(key: String) {

        val record = islands.remove(key) ?: return

        val nm = getSystemService(
            NotificationManager::class.java
        )

        nm.cancel(relayTag, record.id)

        FusionState.status = "任务已结束，通知已取消"
    }

    private fun clearAllIslands() {

        val nm = getSystemService(
            NotificationManager::class.java
        )

        islands.values.forEach {
            nm.cancel(relayTag, it.id)
        }

        islands.clear()
    }
}
