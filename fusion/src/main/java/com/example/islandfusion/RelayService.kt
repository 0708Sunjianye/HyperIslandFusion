package com.example.islandfusion

import android.app.Notification
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.app.job.JobService
import android.app.job.JobParameters
import android.content.ComponentName
import android.content.Context
import android.content.BroadcastReceiver
import android.content.Intent
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.LruCache
import android.os.Bundle
import org.json.JSONObject

internal object MessageTiming {
    val seconds = listOf(3, 5, 10, 30, 60, 0)
    fun read(prefs: SharedPreferences, pkg: String): Int =
        prefs.getInt("duration:$pkg", 5).takeIf { it in seconds } ?: 5
}

class RelayService : NotificationListenerService() {

    private data class Candidate(
        val key: String, val sourceKey: String, val pkg: String, val label: String,
        val text: String, val mode: String, val progress: Int?, val signature: Int,
        val click: PendingIntent?, val chip: String, val cardTitle: String,
        val originalIcon: Icon?, val duration: Int, val route: String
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
    private fun interval(c: Candidate): Long =
        if (c.mode == "progress") IntegrationPolicy.progressInterval(prefs, c.pkg) else 700L
    private val prefs get() = FusionState.prefs(this)
    private val nm get() = getSystemService(NotificationManager::class.java)
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == "enabled" || key == "allowed" || key == "details" ||
            key.startsWith("route:") || key.startsWith("mode:") || key.startsWith("duration:") ||
            key.startsWith("privacy:") || key.startsWith("rate:")) {
            main.post {
                if (!FusionState.connected) return@post
                if (key == null || !prefs.getBoolean("enabled", false) || key == "details") {
                    clearAll()
                } else {
                    for (k in records.keys + pending.keys) {
                        val c = pending[k] ?: records[k]?.candidate ?: continue
                        if (!allowed(c) || key == "privacy:${c.pkg}" ||
                            key == "rate:${c.pkg}") remove(k)
                    }
                }
                lastMessage.clear()
                restoreLinked()
            }
        }
    }

    private fun linked(pkg: String) = prefs.getBoolean("enabled", false) &&
        pkg in FusionState.allowed(this) && mode(pkg) == "message" && MessageTiming.read(prefs,pkg) == 0

    // Never replay timed messages; reconstruct active tasks and explicitly linked messages.
    private fun restoreLinked() {
        if (!prefs.getBoolean("enabled", false) || !FusionState.connected) return
        val targets = FusionState.allowed(this)
        val snapshot = runCatching { activeNotifications }.getOrNull() ?: return
        for (item in snapshot.sortedByDescending { it.postTime }) {
            if (item.packageName !in targets) continue
            val n = item.notification
            val progress = RelayPolicy.progress(n.extras.getInt(Notification.EXTRA_PROGRESS_MAX),
                n.extras.getInt(Notification.EXTRA_PROGRESS), n.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))
            val effective = effectiveMode(item.packageName, n, progress)
            val k = if (linked(item.packageName)) "message:${item.packageName}" else item.key
            if (effective == "message" && !linked(item.packageName)) continue
            if (effective != "message" && effective != "progress" && effective != "ongoing") continue
            if (k !in records && k !in pending) onNotificationPosted(item)
        }
    }

    override fun onCreate() {
        super.onCreate(); prefs.registerOnSharedPreferenceChangeListener(listener)
    }
    override fun onListenerConnected() {
        super.onListenerConnected()
        IslandLab.service = java.lang.ref.WeakReference(this)
        FusionState.connected = true
        ListenerHealth.mark(this, "连接")
        ListenerHealth.sync(this)
        nm.activeNotifications.filter { it.tag == tagName }.forEach { nm.cancel(tagName,it.id) }
        FusionState.status = "自动上岛已就绪"
        runCatching { activeNotifications?.forEach {
            if (RelayPolicy.validPackage(it.packageName,packageName)) FusionState.observe(it.packageName)
        } }
        restoreLinked()
    }
    override fun onListenerDisconnected() {
        if (IslandLab.service?.get() === this) IslandLab.service = null
        FusionState.connected = false
        clearAll()
        super.onListenerDisconnected()
        ListenerHealth.mark(this, "断开")
        ListenerHealth.recover(this)
    }
    override fun onDestroy() {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
        if (IslandLab.service?.get() === this) IslandLab.service = null
        FusionState.connected = false; clearAll(); main.removeCallbacksAndMessages(null)
        super.onDestroy()
        ListenerHealth.recover(applicationContext)
    }

    private fun mode(pkg: String) = prefs.getString("mode:$pkg", "progress") ?: "progress"
    private fun effectiveMode(pkg: String, n: Notification, progress: Int?): String? =
        IntegrationPolicy.effectiveMode(mode(pkg), progress,
            (n.flags and Notification.FLAG_ONGOING_EVENT) != 0, n.category)

    private fun allowed(c: Candidate) =
        prefs.getBoolean("enabled",false) && c.pkg in FusionState.allowed(this) &&
        (mode(c.pkg) == c.mode || (mode(c.pkg) == "auto" && c.mode in listOf("progress", "ongoing"))) &&
        (c.mode != "message" || (c.duration == MessageTiming.read(prefs,c.pkg) &&
            c.route == IslandLab.route(prefs,c.pkg)))


    private data class MessageFields(
        val sender: String, val body: String, val searchable: String,
        val signature: Int
    )

    @Suppress("DEPRECATION")
    private fun messageFields(n: Notification): MessageFields {
        val e = n.extras
        val title = e.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val body = e.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        val big = e.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
        val lines = e.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            ?.map { it.toString() }.orEmpty()
        val messages: List<Notification.MessagingStyle.Message> = runCatching {
            val bundles = e.getParcelableArray(Notification.EXTRA_MESSAGES)
            if (bundles.isNullOrEmpty()) emptyList<Notification.MessagingStyle.Message>()
            else Notification.MessagingStyle.Message.getMessagesFromBundleArray(bundles).toList()
        }.getOrElse { emptyList() }
        val latest = messages.lastOrNull()
        val sender = latest?.senderPerson?.name?.toString()
            .orEmpty().ifBlank { title }
        val actual = latest?.text?.toString().orEmpty()
            .ifBlank { big }
            .ifBlank { body }
            .ifBlank { lines.lastOrNull().orEmpty() }
        val messageTexts = messages.joinToString(" ") {
            "${it.senderPerson?.name?.toString().orEmpty()} ${it.text?.toString().orEmpty()}"
        }
        val searchable = "$title $body $big ${lines.joinToString(" ")} $sender $actual $messageTexts"
        val signature = listOf(title,body,big,lines,sender,actual,latest?.timestamp).hashCode()
        return MessageFields(sender,actual,searchable,signature)
    }

    private fun compact(value: String, max: Int): String {
        val clean = RelayPolicy.clean(value, 120)
        if (clean.codePointCount(0, clean.length) <= max) return clean
        return clean.substring(0, clean.offsetByCodePoints(0,max - 1)) + "…"
    }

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
            n.visibility == Notification.VISIBILITY_SECRET ||
            n.extras.containsKey("miui.focus.param")) {
            removeSource(sbn.key); return
        }
        val e = n.extras
        val fields = messageFields(n)
        if (RelayPolicy.sensitiveText(fields.searchable)) {
            removeSource(sbn.key); return
        }
        val progress = RelayPolicy.progress(e.getInt(Notification.EXTRA_PROGRESS_MAX),
            e.getInt(Notification.EXTRA_PROGRESS),e.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))
        val isOngoing = (n.flags and Notification.FLAG_ONGOING_EVENT) != 0
        val selectedMode = effectiveMode(pkg,n,progress) ?: run { removeSource(sbn.key); return }
        // Do not promote ads, alerts or arbitrary persistent background services by default.
        if (progress != null && progress >= 100) { removeSource(sbn.key); return }
        when(selectedMode) {
            "progress" -> if(progress == null) { removeSource(sbn.key); return }
            "ongoing" -> if(!isOngoing && progress == null) { removeSource(sbn.key); return }
            "message" -> if(isOngoing || progress != null || !sbn.isClearable ||
                (fields.sender.isBlank() && fields.body.isBlank())) { removeSource(sbn.key); return }
            else -> return
        }
        val label = RelayPolicy.clean(runCatching {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg,0)).toString()
        }.getOrElse {
            if(pkg == "com.android.providers.downloads") "系统下载管理器" else pkg.substringAfterLast('.')
        },40)
        val generic = when { progress != null -> "任务进行中"; selectedMode == "message" -> "新消息"; else -> "服务进行中" }
        val showDetails = IntegrationPolicy.showDetails(prefs,pkg)
        val detail = if(showDetails) {
            RelayPolicy.clean(fields.body.ifBlank { fields.sender },90).ifBlank { generic }
        } else generic
        val cardTitle = if (showDetails && selectedMode == "message" && fields.sender.isNotBlank()) {
            "$label · ${RelayPolicy.clean(fields.sender,32)}"
        } else label
        val chip = when {
            progress != null -> "$progress%"
            selectedMode == "message" && showDetails -> {
                val sender = RelayPolicy.clean(fields.sender,32)
                val body = RelayPolicy.clean(fields.body,90)
                val joined = if (sender.isNotBlank() && body.isNotBlank()) "$sender:$body" else detail
                // Short sender + short body when they fit; otherwise prioritize message text.
                compact(if (joined.codePointCount(0,joined.length)<=7) joined else body.ifBlank { sender }.ifBlank { generic },7)
            }
            selectedMode == "message" -> "新消息"
            else -> "进行中"
        }
        val route = if (selectedMode == "message") IslandLab.route(prefs,pkg) else "android"
        if (route == "source") { removeSource(sbn.key); return }
        val signature = listOf(fields.signature,progress,detail,chip,cardTitle,route).hashCode()
        if(selectedMode == "message") {
            if(lastMessage[sbn.key] == signature && !linked(pkg)) return
            lastMessage[sbn.key] = signature
            if(lastMessage.size > 256) lastMessage.remove(lastMessage.keys.first())
        }
        val key = if(selectedMode == "message") "message:$pkg" else sbn.key
        queue(Candidate(key,sbn.key,pkg,label,detail,selectedMode,progress,signature,n.contentIntent,
            chip,cardTitle,n.smallIcon,if (selectedMode == "message") MessageTiming.read(prefs,pkg) else 300,route))
    }

    private fun queue(c: Candidate) {
        if(!allowed(c)) return
        val old = records[c.key]
        if(c.key !in pending && old != null && old.candidate.signature == c.signature &&
            old.candidate.sourceKey == c.sourceKey) return
        if(old == null && c.key !in pending && (records.keys + pending.keys).toSet().size >= 4) return
        pending[c.key] = c
        val interval = interval(c)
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
            val mi = IslandLab.miOnly(c.route)
            if(!nm.areNotificationsEnabled() || (!mi && !nm.canPostPromotedNotifications())) {
                remove(key); FusionState.status = "实况通知权限不可用"; return
            }
            val old = records[key]
            val id = old?.id ?: nextId++
            val ttl = c.duration * 1000L
            val channelId = if (mi) IslandLab.CHANNEL else if (c.mode == "message") "fusion_messages_v4" else "fusion_live_relay"
            val channel = if (mi) IslandLab.channel() else if (c.mode == "message") {
                NotificationChannel(channelId, "消息岛（静音）", NotificationManager.IMPORTANCE_LOW).apply {
                    setSound(null, null)
                    enableVibration(false)
                    setShowBadge(false)
                }
            } else NotificationChannel(channelId, "Fusion 自动超级岛", NotificationManager.IMPORTANCE_HIGH)
            nm.createNotificationChannel(channel)
            val builder = Notification.Builder(this,channelId)
                .setSmallIcon(android.R.drawable.ic_popup_sync)
                .setContentTitle(c.cardTitle)
                .setContentText(c.text)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setOnlyAlertOnce(true)
                .setOngoing(true)
            if (ttl > 0L) builder.setTimeoutAfter(ttl)
            // Use source small icon when accessible. Some SystemUI versions still use Fusion's attribution.
            c.originalIcon?.let { icon ->
                if(runCatching { icon.loadDrawable(this) != null }.getOrDefault(false)) {
                    builder.setSmallIcon(icon)
                }
            }
            c.progress?.let { builder.setProgress(100,it,false) }
            appBitmap(c.pkg)?.let { builder.setLargeIcon(it) }
            c.click?.let { builder.setContentIntent(it) }
            val built = IslandLab.buildNative(this, builder, c.route, c.cardTitle, c.text,
                c.chip, c.duration, appBitmap(c.pkg), c.click)
            nm.notify(tagName,id,built)
            old?.expiry?.let { main.removeCallbacks(it) }
            val expiry = Runnable {
                if (key in pending) flush(key) else remove(key)
            }
            records[key] = Record(id,c,SystemClock.elapsedRealtime(),ttl,expiry)
            if (ttl > 0L) main.postDelayed(expiry,ttl)
            if (c.mode == "message") ListenerHealth.mark(this, "消息转发")
            FusionState.status = "已提交 " + IslandLab.label(c.route) + " · " + c.label + (c.progress?.let { " $it%" } ?: "")
        } catch(e: Exception) {
            FusionState.status = "自动上岛异常：${e.javaClass.simpleName}"
        }
    }

    override fun onNotificationRemoved(
        sbn: StatusBarNotification,
        rankingMap: NotificationListenerService.RankingMap,
        reason: Int
    ) {
        if (sbn.packageName == packageName) {
            if (sbn.tag == tagName) {
                val k = records.entries.firstOrNull { it.value.id == sbn.id }?.key ?: return
                val old = records.remove(k) ?: return
                main.removeCallbacks(old.expiry)
                // A user dismissal must not cancel the source or immediately repost the card.
            }
            return
        }
        lastMessage.remove(sbn.key)
        removeSource(sbn.key)
    }
    private fun removeSource(sourceKey: String) {
        val keys = (records.keys + pending.keys).toSet()
        for(k in keys) {
            // New message may have superseded an older one from the same app.
            val next = pending[k]
            if(next != null && next.sourceKey != sourceKey) continue
            if(next?.sourceKey == sourceKey || records[k]?.candidate?.sourceKey == sourceKey) {
                val old = next ?: records[k]?.candidate
                remove(k)
                if (old != null && old.duration == 0) {
                    main.post { restoreLinked() }
                }
            }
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

// Keep the UI, listener and scheduler in the same default application process.
internal object ListenerHealth {
    private const val JOB = 41027
    private var lastRequest = -60000L
    private fun log(ctx: Context) = ctx.getSharedPreferences("listener_health", Context.MODE_PRIVATE)
    fun mark(ctx: Context, event: String) {
        log(ctx).edit().putLong(event, System.currentTimeMillis()).apply()
    }
    fun granted(ctx: Context): Boolean = runCatching {
        val manager = ctx.getSystemService(NotificationManager::class.java) ?: return false
        manager.isNotificationListenerAccessGranted(ComponentName(ctx, RelayService::class.java))
    }.getOrDefault(false)

    private fun wanted(ctx: Context) = FusionState.prefs(ctx).getBoolean("enabled", false) && granted(ctx)

    fun recover(ctx: Context) {
        if (FusionState.connected || !wanted(ctx)) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastRequest < 30000L) return
        lastRequest = now
        runCatching {
            NotificationListenerService.requestRebind(ComponentName(ctx, RelayService::class.java))
            mark(ctx, "请求重连")
        }.onFailure { mark(ctx, "请求异常") }
    }

    fun sync(ctx: Context) {
        val jobs = ctx.getSystemService(JobScheduler::class.java) ?: return
        runCatching {
            if (!wanted(ctx)) {
                jobs.cancel(JOB)
            } else {
                if (jobs.getPendingJob(JOB) == null) {
                    val job = JobInfo.Builder(JOB, ComponentName(ctx, ListenerCheckJob::class.java))
                        .setPeriodic(15 * 60 * 1000L)
                        .build()
                    if (jobs.schedule(job) != JobScheduler.RESULT_SUCCESS) mark(ctx, "调度失败")
                }
            }
        }.onFailure { mark(ctx, "调度失败") }
        recover(ctx)
    }

    fun report(ctx: Context): String {
        val formatter = java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.CHINA)
        val history = log(ctx)
        val lines = listOf("连接","断开","请求重连","请求异常","定期检查","调度失败","消息转发").map { label ->
            val time = history.getLong(label, 0L)
            label + "  " + if (time > 0L) formatter.format(java.util.Date(time)) else "暂无"
        }
        val scheduled = runCatching {
            ctx.getSystemService(JobScheduler::class.java)?.getPendingJob(JOB) != null
        }.getOrDefault(false)
        val exit = runCatching {
            val am = ctx.getSystemService(android.app.ActivityManager::class.java)
            am?.getHistoricalProcessExitReasons(ctx.packageName, 0, 1)?.firstOrNull()?.let {
                val cause = when (it.reason) {
                    android.app.ApplicationExitInfo.REASON_USER_REQUESTED -> "用户操作或任务清理"
                    android.app.ApplicationExitInfo.REASON_LOW_MEMORY -> "内存不足"
                    android.app.ApplicationExitInfo.REASON_CRASH -> "应用崩溃"
                    android.app.ApplicationExitInfo.REASON_ANR -> "应用无响应"
                    else -> "系统原因码 ${it.reason}"
                }
                formatter.format(java.util.Date(it.timestamp)) + " " + cause
            }
        }.getOrNull()
        return "监听授权  " + (if (granted(ctx)) "已开启" else "未开启") +
            "\n定期检查  " + (if (scheduled) "已安排" else "未安排") +
            "\n" + lines.joinToString("\n") + "\n上次退出  " + (exit ?: "暂无")
    }
}

class ListenerCheckJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        ListenerHealth.mark(this, "定期检查")
        ListenerHealth.sync(this)
        return false
    }
    override fun onStopJob(params: JobParameters): Boolean = false
}

class FusionStartup : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            ListenerHealth.sync(context)
        }
    }
}


internal object IslandLab {
    const val CHANNEL = "fusion_xiaomi_v6"
    const val TEST = 9002
    var service: java.lang.ref.WeakReference<RelayService>? = null
    val routes = listOf("android", "dual", "dual_ui", "mi1", "mi", "source")
    val names = listOf("Android 实况", "混合 1 · 基础", "混合 2 · 首展与操作",
        "旧版小米 A · 属性 1", "旧版小米 B · 属性 2", "仅原通知（不上岛）")
    fun label(route: String) = names[routes.indexOf(route)]
    fun miOnly(route: String) = route == "mi1" || route == "mi"
    private const val OPEN = "miui.focus.action_fusion_open"

    // One Notification and one content intent. Never synthesize a cross-app launch.
    fun buildNative(ctx: Context, builder: Notification.Builder, route: String,
                    title: String, detail: String, chip: String, seconds: Int,
                    bitmap: Bitmap?, click: PendingIntent?): Notification {
        require(route in routes && route != "source")
        if (!miOnly(route)) builder.setRequestPromotedOngoing(true).setShortCriticalText(chip)
        if (route == "android") return builder.build()
        val rich = route == "dual_ui"
        val action = if (rich && click != null && click.isActivity) {
            val icon = Icon.createWithResource(ctx, android.R.drawable.ic_menu_view)
            Notification.Action.Builder(icon,"打开",click).build()
        } else null
        if (action != null) builder.addAction(action)
        val n = builder.build()
        val image = bitmap?.let { Icon.createWithBitmap(it) }
            ?: Icon.createWithResource(ctx, android.R.drawable.ic_dialog_info)
        val small = if (rich) n.smallIcon ?: image else image
        attach(n,title,detail,chip,seconds,image,if (route == "mi") 2 else 1,
            rich,small,action,miOnly(route))
        return n
    }
    fun route(prefs: SharedPreferences, pkg: String): String {
        val default = if (prefs.getBoolean("bar:$pkg", false)) "source" else "android"
        return prefs.getString("route:$pkg", default)?.takeIf { it in routes } ?: default
    }
    fun channel() = NotificationChannel(CHANNEL, "小米原生协议实验", NotificationManager.IMPORTANCE_DEFAULT).apply {
        setSound(null, null)
        enableVibration(false)
        setShowBadge(false)
    }

    // Xiaomi client-side island schema. Use our own business name and original activity intent.
    private fun attach(n: Notification, title: String, detail: String, chip: String, seconds: Int,
                       icon: Icon, property: Int, rich: Boolean, small: Icon,
                       action: Notification.Action?, filter: Boolean) {
        require(property == 1 || property == 2)
        val imageKey = "miui.focus.pic_fusion"
        val pic = JSONObject().put("type",1).put("pic",imageKey)
        val left = JSONObject().put("type",1).put("picInfo",pic)
            .put("textInfo",JSONObject().put("title",chip).put("useHighLight",false))
        val smallKey = "miui.focus.pic_fusion_small"
        val smallPic = if (rich) JSONObject().put("type",1).put("pic",smallKey) else pic
        val big = JSONObject().put("imageTextInfoLeft",left)
        if (!rich) big.put("picInfo",pic)
        val island = JSONObject().put("islandProperty",property)
            .put("bigIslandArea",big)
            .put("smallIslandArea",JSONObject().put("picInfo",smallPic))
        if (seconds > 0) island.put("islandTimeout",seconds)
        val data = JSONObject().put("protocol",1).put("business","fusion_message")
            .put("updatable",true).put("reopen","reopen")
            .put("islandFirstFloat",rich).put("enableFloat",false)
            .put("filterWhenNoPermission",filter)
            .put("param_island",island)
            .put("baseInfo",JSONObject().put("type",2).put("title",title).put("content",detail))
        if (action != null) {
            n.extras.putBundle("miui.focus.actions",Bundle().apply { putParcelable(OPEN,action) })
            data.put("actions",org.json.JSONArray().put(JSONObject().put("action",OPEN)))
        }
        n.extras.putBundle("miui.focus.pics", Bundle().apply {
            putParcelable(imageKey,icon)
            if (rich) putParcelable(smallKey,small)
        })
        n.extras.putString("miui.focus.param",JSONObject().put("param_v2",data).toString())
    }

    // Retain only the latest structural result per test, never titles, body or intents.
    fun sample(ctx: Context, token: Long, route: String) {
        val prefs = ctx.getSharedPreferences("probe", Context.MODE_PRIVATE)
        if (prefs.getLong("token",0L) != token) return
        val flags = runCatching {
            val manager = ctx.getSystemService(NotificationManager::class.java)
            val n = manager.activeNotifications.firstOrNull { it.id == TEST && it.tag == null }?.notification
            if (n == null) "未见自测通知" else {
                val promoted = (n.flags and Notification.FLAG_PROMOTED_ONGOING) != 0
                val hasMi = n.extras.containsKey("miui.focus.param")
                "实况提升 $promoted · 小米字段 $hasMi · 操作 ${n.actions?.size ?: 0}"
            }
        }.getOrDefault("读取失败")
        prefs.edit().putString("sample:$route",flags).apply()
    }
    fun summary(ctx: Context): String {
        val prefs = ctx.getSharedPreferences("probe", Context.MODE_PRIVATE)
        return routes.take(3).joinToString("\n") { route ->
            label(route) + "\n" + prefs.getString("sample:$route","未测")
        }
    }

    // User-initiated inspection. Only report structural flags, no notification text or intents.
    fun snapshot(): String {
        val listener = service?.get() ?: return "监听未连接，请检查通知使用权"
        val items = runCatching { listener.activeNotifications }.getOrNull() ?: return "暂时读不到活动通知"
        val rows = items.filter { it.packageName == listener.packageName ||
            it.packageName == "com.android.deskclock" || it.packageName == "com.miui.clock" ||
            it.packageName == "com.miui.deskclock" }
            .take(8).map { item ->
                val n = item.notification
                val label = when {
                    item.packageName != listener.packageName -> "系统时钟"
                    item.id == TEST -> "Fusion 自测"
                    else -> "Fusion 转发"
                }
                val mi = runCatching {
                    val raw = n.extras.getString("miui.focus.param")
                    if (raw == null) "无" else {
                        val data = JSONObject(raw).optJSONObject("param_v2")
                        val island = data?.optJSONObject("param_island")
                        if (data == null || island == null) "有参数，未见岛字段"
                        else {
                            fun flag(obj: JSONObject, key: String): String = when {
                                !obj.has(key) -> "未填"
                                obj.optBoolean(key) -> "是"
                                else -> "否"
                            }
                            val big = island.optJSONObject("bigIslandArea")
                            val small = island.optJSONObject("smallIslandArea")
                            val base = data.optJSONObject("baseInfo")
                            val layout = listOf("imageTextInfoLeft","imageTextInfoRight","picInfo","textInfo")
                                .filter { big?.has(it) == true }.joinToString("+").ifEmpty { "其他" }
                            val pics = n.extras.getBundle("miui.focus.pics")?.size() ?: 0
                            "属性 ${island.optInt("islandProperty",-1)} · 协议 ${data.optInt("protocol",-1)}" +
                                "\n首展 ${flag(data,"islandFirstFloat")} · 持续 ${flag(data,"updatable")}" +
                                "\n大岛 $layout\n小岛 ${small != null} · 图 ${pics} · 基础类型 ${base?.optInt("type",-1) ?: -1}" +
                                "\n操作数 ${n.actions?.size ?: 0} · 小米操作 ${data.optJSONArray("actions")?.length() ?: 0} · 持续标志 ${item.isOngoing}"
                        }
                    }
                }.getOrDefault("格式未知")
                val live = (n.flags and Notification.FLAG_PROMOTED_ONGOING) != 0
                val pi = n.contentIntent
                val target = when {
                    pi == null -> "无入口"
                    !pi.isActivity -> "非页面入口"
                    pi.creatorPackage == item.packageName -> "同应用入口"
                    else -> "跨应用入口"
                }
                "$label · $target\n小米 $mi\nAndroid 实况提升 $live"
            }
        return rows.joinToString("\n\n").ifEmpty { "当前未检测到时钟或 Fusion 通知" }
    }
}
